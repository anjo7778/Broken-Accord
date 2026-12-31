package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.client.ui.BattleUi;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.Sampling;
import org.brokenaccord.smoke.gunplay.PacingTrigger;
import static org.brokenaccord.PacingTrace.Mark.*;

/** Opt-in only. The client walks and presses the vanilla Respawn button. The server only observes. */
public final class HostedPlayerPacing {
    private final Minecraft client;
    private final MinecraftServer server;
    private final UUID owner;
    private final Role role;
    private final Side side;
    private final long origin = System.nanoTime();
    private final PacingTrace trace = new PacingTrace();
    private final Probe probe = new Probe();
    private final String scenario = System.getenv("BA_PACING_CASE");
    private final boolean covered = "COVER".equals(scenario);
    private final PacingTrigger trigger;
    private record Aim(int id, UUID uuid) {}
    private volatile Aim aim;
    private volatile Vec3 center, right;
    private volatile String rejection;
    private volatile boolean decisionAccepted;
    private int initialRounds, projectiles;
    private int replyTicks, strafeTicks, exitTicks, waitTicks;
    private boolean strafing, approaching, strafeInput;
    private record Start(int life, Vec3 base, Vec3 forward, double distance) {
        double progress(Vec3 point) { return point.subtract(base).dot(forward); }
    }
    private record Impulse(int life, double blocks, Vec3 point) {}
    private volatile Start start;
    private volatile Impulse moved;
    private volatile RuntimeException failure;
    private volatile boolean ended, closed;

    // Client thread
    private long began;
    private Object initial, clicked;
    private int walking, finished, walkTicks;
    private double previous;
    private String frame, reason;
    private boolean initialFrame, deathFrame, controlFrame;
    private Object replacementClient;
    private UUID beforeRespawn;
    private BattleMenu.View guidanceRender;
    private long guidanceRenderTime;
    private boolean guidanceFrame;

    // Server thread
    private Battle battle;
    private ServerPlayer body, replacement;
    private int deaths;
    private boolean fullRoster, firingAtPlayer;
    private int shots;
    private volatile boolean checked;
    private boolean clean, summaryMatches;

    public HostedPlayerPacing(Minecraft mc, Role role) throws IOException {
        client = mc;
        server = mc.getSingleplayerServer();
        this.role = role;
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require((role == Role.NATO || role == Role.EDC) && role.name().equals(System.getenv("BA_PLAYER_PACING"))
                && Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && server != null && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo"))
                && mc.player != null && mc.isPaused() && !mc.options.keyUp.isDown(), "isolation");
        side = Side.valueOf(role.name());
        require(scenario == null || covered || "OPEN".equals(scenario), "unknown replacement case");
        require(scenario == null || !mc.options.keyLeft.isDown() && !mc.options.keyRight.isDown(), "held strafe");
        trigger = scenario == null ? null : new PacingTrigger(mc);
        owner = mc.player.getUUID();
        initial = mc.player;
        NeoForge.EVENT_BUS.register(this);
    }

    private static void require(boolean ok, String why) {
        if (!ok) throw new IllegalStateException("Player pacing " + why);
    }

    private void event(PacingTrace.Mark mark, long nanos, int tick, String detail) {
        if (trace.mark(mark, nanos))
            BrokenAccord.LOG.info("BA_CLIENT PACING EVENT role={} match=1 mark={} us={} tick={} {}",
                    role, mark, (nanos - origin) / 1000, tick, detail);
    }

    private boolean rifle(ItemStack stack, Side team) {
        try {
            var api = Class.forName("com.tacz.guns.api.item.IGun");
            Object gun = api.getMethod("getIGunOrNull", ItemStack.class).invoke(null, stack);
            return gun != null && (team == Side.NATO ? "tacz:m4a1" : "tacz:ak47")
                    .equals(api.getMethod("getGunId", ItemStack.class).invoke(gun, stack).toString());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Player pacing rifle", ex);
        }
    }

    private void attach(Battle live, ServerPlayer player) {
        var level = server.overworld();
        var rules = level.getGameRules();
        var reply = BattleMenu.handle(server, owner, null, BattleMenu.Action.READ, null);
        var view = reply.view();
        var counts = live.profileCounters();
        require(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && server.isSingleplayerOwner(player.getGameProfile()) && live.level == level
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && level.getChunkSource().getGenerator() instanceof FlatLevelSource
                && !rules.getBoolean(GameRules.RULE_DO_IMMEDIATE_RESPAWN) && !rules.getBoolean(GameRules.RULE_KEEPINVENTORY)
                && reply.accepted() && view.stage() == BattleMenu.Stage.ACTIVE && view.role() == role
                && view.settings().equals(new BattleMenu.Settings(8, 30, 120)) && view.route().size() == 2
                && view.ragdoll() && live.weapons.available() && live.weapons.ragdoll
                && counts.get("matchId") == 1 && counts.get("botsPerSide") == 8 && counts.get("battleTick") == 0
                && live.shotProbe == null && live.lanes == null && live.squads == null, "setup");
        battle = live;
        battle.shotProbe = probe;
        BrokenAccord.LOG.info("BA_CLIENT PACING START role={} match=1 bots=8 tickets=30 seconds=120 sectors=2 survival=true tacz=true activeragdoll=true immediate=false keep=false seed={}",
                role, level.getSeed());
    }

    private void reject(String why) {
        if (rejection != null) return;
        rejection = why;
        BrokenAccord.LOG.info("BA_CLIENT PACING REJECT role={} scenario={} reason={} us={}",
                role, scenario, why, (System.nanoTime() - origin) / 1000);
    }

    private void decision(ServerPlayer p, Battle.PacingDeployment deployment, int visible, boolean clear) {
        var choice = battle.lastReplacement();
        if (choice == null || choice.first() == null || choice.selected() == null || choice.choices().isEmpty()) {
            reject("NO_DECISION");
            return;
        }
        var first = choice.first();
        var picked = choice.selected();
        var options = choice.choices();
        // Recompute in camp order from the actual decision-time scores. Never rescore moving enemies here.
        var rank = Comparator.comparingInt(ReplacementSearch.Sight::risk)
                .thenComparingInt(ReplacementSearch.Sight::unknown)
                .thenComparing(Comparator.comparingDouble(ReplacementSearch.Sight::nearestSquared).reversed());
        var best = options.stream().min(rank).orElseThrow();
        long hidden = options.stream().filter(s -> s.risk() == 0).count();
        boolean verified = options.size() == choice.inspected() && choice.inspected() <= 81
                && choice.rays() > 0 && choice.rays() <= 2048 && first.equals(options.getFirst())
                && picked.equals(best) && picked.position().equals(deployment.position())
                && options.stream().allMatch(s -> s.unknown() == 0 && s.visible() + s.occluded() <= 8)
                && choice.rays() == options.stream().mapToInt(s -> s.visible() + s.occluded()).sum();
        var direction = battle.front().forward();
        if (side == Side.EDC) direction = direction.getOpposite();
        var axis = direction.getClockWise();
        right = new Vec3(axis.getStepX(), 0, axis.getStepZ());
        center = Vec3.atBottomCenterOf(battle.front().center());
        initialRounds = trigger.rounds(p.getMainHandItem());
        BrokenAccord.LOG.info("BA_CLIENT PACING CHOICE role={} scenario={} tick={} reason={} inspected={} rays={} capped={} exhausted={} first={} selected={} hidden={} visibleAtSample={} rankAndPosition={} rounds={} firstVisible={} selectedVisible={} selectedRisk={} selectedOccluded={}",
                role, scenario, deployment.serverTick(), choice.reason(), choice.inspected(), choice.rays(), choice.capped(),
                choice.exhausted(), first, picked, hidden, visible, verified, initialRounds,
                first.visible(), picked.visible(), picked.risk(), picked.occluded());
        if (!verified || !clear || initialRounds <= 0) reject("INVALID_SELECTION");
        else if (covered) {
            if (!"CLEAR_ALTERNATIVE".equals(choice.reason()) || first.visible() == 0
                    || picked.visible() != 0 || picked.occluded() == 0 || hidden != 1
                    || !picked.equals(options.getLast()) || Math.abs(lateral(p.position())) < 1)
                reject("NO_COVERED_ALTERNATIVE");
            else if (visible != 0) reject("EXPOSED_NEXT_TICK");
        } else if (!"EXPOSED_FALLBACK".equals(choice.reason()) || !choice.exhausted()
                || choice.capped() || hidden != 0 || picked.visible() == 0) reject("NO_ALL_EXPOSED_FALLBACK");
        if (covered && !behindWall(p)) reject("NO_WALL_OCCLUSION");
        decisionAccepted = rejection == null;
    }

    private double lateral(Vec3 point) { return point.subtract(center).dot(right); }

    private boolean behindWall(ServerPlayer p) {
        var front = battle.front();
        var forward = front.forward();
        var flank = forward.getClockWise();
        int sign = side == Side.NATO ? -1 : 1;
        var base = front.center().relative(forward, sign * front.radius());
        var offset = p.position().subtract(center);
        double lane = offset.x * flank.getStepX() + offset.z * flank.getStepZ();
        double depth = sign * (offset.x * forward.getStepX() + offset.z * forward.getStepZ());
        if (lane < 1 || lane > 7 || depth < front.radius() + 3 || Math.abs(offset.y) > 0.01) return false;
        int blocked = 0;
        for (var actor : battle.level.getAllEntities()) {
            if (!(actor instanceof Soldier s) || s.battle != battle || !s.isAlive() || s.side == side
                    || s.distanceToSqr(p) > 900) continue;
            var hit = battle.level.clip(new net.minecraft.world.level.ClipContext(s.getEyePosition(),
                    p.getEyePosition(), net.minecraft.world.level.ClipContext.Block.COLLIDER,
                    net.minecraft.world.level.ClipContext.Fluid.NONE, s));
            if (hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) continue;
            var pos = hit.getBlockPos();
            int along = (pos.getX() - base.getX()) * flank.getStepX() + (pos.getZ() - base.getZ()) * flank.getStepZ();
            int height = pos.getY() - base.getY();
            if (along >= 1 && along <= 7 && height >= 0 && height <= 4
                    && pos.equals(base.relative(flank, along).above(height))
                    && battle.level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.STONE)) blocked++;
        }
        BrokenAccord.LOG.info("BA_CLIENT PACING WALL role={} sampleTick={} lane={} depth={} stoneRays={}",
                role, server.getTickCount(), lane, depth, blocked);
        return blocked > 0;
    }

    private int visibleEnemies(ServerPlayer p) {
        int visible = 0;
        for (var actor : battle.level.getAllEntities())
            if (actor instanceof Soldier s && s.battle == battle && s.isAlive() && s.side != side
                    && s.distanceToSqr(p) <= 30 * 30 && s.hasLineOfSight(p)) visible++;
        return visible;
    }

    private void placement(ServerPlayer p, Battle.PacingDeployment d) {
        int life = d.generation();
        require(d.owner().equals(owner) && life == deaths + 1 && life <= 2
                && (life == 1 ? body == null : replacement == p && body != p)
                && p.isAlive() && p.connection.player == p && !battle.rifleman.arriving(owner)
                && !battle.rifleman.pending(owner) && rifle(p.getMainHandItem(), side)
                && p.position().distanceToSqr(d.position()) < 0.01, "placement identity or kit");
        body = p;
        var center = Vec3.atBottomCenterOf(battle.front().center());
        var delta = center.subtract(d.position()).multiply(1, 0, 1);
        boolean clear = !p.isInWall() && battle.level.noCollision(p.getBoundingBox())
                && battle.level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                        p.getBoundingBox(), other -> other != p && other.isAlive()).isEmpty();
        int visible = visibleEnemies(p);
        if (life == 2) trace.placementClear(clear);
        event(life == 1 ? DEPLOY : PLACEMENT, d.nanos(), d.serverTick(), "life=" + life
                + " sector=" + (battle.round.index() + 1) + " clear=" + clear + " visibleAtSample=" + visible
                + " sampleTick=" + server.getTickCount() + " gun=true distanceMm=" + Math.round(delta.length() * 1000));
        if (scenario != null && life == 2) decision(p, d, visible, clear);
        start = new Start(life, d.position(), delta.normalize(), delta.length());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beforeOrders(ServerTickEvent.Post e) {
        if (e.getServer() != server || failure != null || closed || ended) return;
        try {
            var live = BrokenAccord.battle;
            if (live == null) {
                if (battle != null) ended = true;
                return;
            }
            var p = server.getPlayerList().getPlayer(owner);
            require(p != null && p.level() == live.level && live.team(p) == side
                    && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && !server.isPublished(), "owner");
            if (battle == null) attach(live, p);
            require(live == battle && live.shotProbe == probe && !live.closed, "match changed");
            if (deaths >= 2) return;
            var d = live.lastPacingDeployment;
            if (scenario != null && replacement != null && live.lastReplacement() != null
                    && live.lastReplacement().selected() == null) {
                reject("BLOCKED_PLACEMENT");
                return;
            }
            if (d != null && (start == null || d.generation() != start.life())) placement(p, d);
            if (start == null || p != body || !p.isAlive() || start.life() != deaths + 1) return;
            if (scenario != null && start.life() == 2 && decisionAccepted) observeReplacement(p);
            var input = moved;
            var mark = deaths == 0 ? INITIAL_CONTROL : CONTROL;
            if (input == null || input.life() != start.life() || trace.seen(mark)) return;
            double travel = start.progress(p.position());
            if (travel <= 0.02 || travel > start.distance() || p.isPassenger()
                    || input.point().distanceToSqr(p.position()) > 0.25) return;
            require(rifle(p.getMainHandItem(), side), "lost rifle");
            if (covered && mark == CONTROL) {
                int seen = visibleEnemies(p);
                BrokenAccord.LOG.info("BA_CLIENT PACING SHELTER role={} tick={} visible={} forwardMm={}",
                        role, server.getTickCount(), seen, Math.round(travel * 1000));
                if (seen != 0) reject("EXPOSED_AT_CONTROL");
            }
            event(mark, System.nanoTime(), server.getTickCount(), "life=" + start.life()
                    + " clientMm=" + Math.round(input.blocks() * 1000) + " serverMm=" + Math.round(travel * 1000));
        } catch (RuntimeException ex) { failure = ex; }
    }

    private void observeReplacement(ServerPlayer p) {
        if (p != replacement || battle.round.index() != 0 || !rifle(p.getMainHandItem(), side)) {
            reject("REPLACEMENT_CHANGED");
            return;
        }
        int rounds = trigger.rounds(p.getMainHandItem());
        if (!trace.seen(TRIGGER) && rounds != initialRounds) reject("UNPROMPTED_AMMO_CHANGE");
        if (trace.seen(PLAYER_SHOT) && rounds == initialRounds - 1 && !trace.seen(ROUND_SPENT))
            event(ROUND_SPENT, System.nanoTime(), server.getTickCount(), "life=2 rounds=" + rounds);
        if (covered && !trace.seen(STRAFE) && visibleEnemies(p) != 0)
            reject("EXPOSED_BEHIND_WALL");
        if (covered && trace.seen(STRAFE) && !trace.seen(EXIT_COVER)
                && lateral(p.position()) * Math.signum(lateral(start.base())) <= 0.15) {
            event(EXIT_COVER, System.nanoTime(), server.getTickCount(), "life=2 lateralMm="
                    + Math.round(lateral(p.position()) * 1000) + " visible=" + visibleEnemies(p));
        }
        if (!trace.seen(REENGAGED) || trace.seen(TRIGGER)) return;
        Aim candidate = null;
        double nearest = 900;
        for (var actor : battle.level.getAllEntities()) {
            if (!(actor instanceof Soldier s) || s.battle != battle || !s.isAlive() || s.side == side
                    || s.distanceToSqr(p) > nearest || !p.hasLineOfSight(s)) continue;
            var span = new net.minecraft.world.phys.AABB(p.getEyePosition(), s.getEyePosition()).inflate(0.2);
            if (!battle.level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, span,
                    a -> a != p && a != s && a.isAlive() && a.getBoundingBox().inflate(0.1)
                            .clip(p.getEyePosition(), s.getEyePosition()).isPresent()).isEmpty()) continue;
            nearest = s.distanceToSqr(p);
            candidate = new Aim(s.getId(), s.getUUID());
        }
        aim = candidate;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void playerShot(EntityJoinLevelEvent e) {
        if (trigger == null || closed || ended || !server.isSameThread() || battle == null
                || e.getLevel() != battle.level || e.loadedFromDisk() || !(e.getEntity() instanceof Projectile shot)
                || !(shot.getOwner() instanceof ServerPlayer shooter) || !owner.equals(shooter.getUUID())) return;
        if (++projectiles != 1 || !trace.seen(TRIGGER) || shooter != replacement || shooter != body
                || !shooter.isAlive() || deaths != 1 || shot.tickCount != 0
                || !shot.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")) {
            reject("UNEXPECTED_PROJECTILE");
            return;
        }
        event(PLAYER_SHOT, System.nanoTime(), server.getTickCount(), "life=2 projectile=" + shot.getId());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterOrders(ServerTickEvent.Post e) {
        if (e.getServer() != server || battle == null || closed || checked) return;
        try {
            if (battle.closed) {
                ended = true;
                cleanup();
                checked = true;
                return;
            }
            if (failure != null) return;
            if (!fullRoster && battle.natoDeployed == 8 && battle.edcDeployed == 8) {
                int nato = 0, edc = 0;
                for (var a : battle.level.getAllEntities()) {
                    if (!(a instanceof Soldier s) || s.battle != battle || !s.isAlive()) continue;
                    require(s.rifle && rifle(s.getMainHandItem(), s.side) && !s.isNoAi(), "bot loadout");
                    if (s.side == Side.NATO) nato++; else edc++;
                }
                require(nato == 8 && edc == 8, "roster");
                fullRoster = true;
                BrokenAccord.LOG.info("BA_CLIENT PACING ROSTER role={} nato=8 edc=8 tick={}", role, server.getTickCount());
            }
        } catch (RuntimeException ex) { failure = ex; }
    }

    /** The same synchronous call must target this body and increase the TaCZ FIRED count. */
    private final class Probe implements Battle.ShotProbe {
        @Override public void spawned(Soldier s, int slot, boolean replacement) {}
        @Override public void sampled(Soldier s, Sampling sample, LaneDecision decision, long nanos) {}
        @Override public void friendlyContact() {}

        @Override public void before(Soldier s) {
            shots = battle.weapons.shots;
            firingAtPlayer = !closed && body != null && body.isAlive() && start != null
                    && start.life() == deaths + 1 && s.battle == battle && s.rifle && s.side != side
                    && s.getTarget() == body;
        }

        @Override public void after(Soldier s) {
            if (!firingAtPlayer || battle.weapons.shots != shots + 1) return;
            long now = System.nanoTime();
            String info = "life=" + start.life() + " enemy=" + s.getId() + " shot=" + (shots + 1)
                    + " sector=" + (battle.round.index() + 1);
            event(deaths == 0 ? THREAT : RETURN_FIRE, now, server.getTickCount(), info);
            if (deaths == 1 && trace.seen(CONTROL)) event(REENGAGED, now, server.getTickCount(), info);
            if (deaths == 1 && scenario != null && !trace.seen(CONTROL)) reject("FIRE_BEFORE_CONTROL");
            if (deaths == 1 && covered && !trace.seen(STRAFE)) reject("FIRE_BEFORE_STRAFE");
        }
    }

    private boolean enemyBullet(DamageSource source) {
        if (!(source.getEntity() instanceof Soldier s) || s.battle != battle || s.side == side
                || !(source.getDirectEntity() instanceof Projectile bullet) || bullet.getOwner() != s
                || !bullet.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")) return false;
        String type = source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("");
        return type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor");
    }

    private String sourceInfo(DamageSource source) {
        return "type=" + source.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("unknown")
                + " actor=" + (source.getEntity() == null ? -1 : source.getEntity().getId())
                + " direct=" + (source.getDirectEntity() == null ? -1 : source.getDirectEntity().getId());
    }

    private boolean observing(Object target) {
        return server.isSameThread() && !closed && battle != null && !battle.closed
                && target instanceof ServerPlayer p && owner.equals(p.getUUID()) && p.level() == battle.level;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void damage(LivingDamageEvent.Post e) {
        if (!observing(e.getEntity()) || !(e.getNewDamage() > 0)) return;
        long now = System.nanoTime();
        boolean second = e.getEntity() == replacement;
        if (second && !trace.seen(CONTROL)) {
            trace.earlyDamage();
            if (scenario != null) reject("DAMAGE_BEFORE_CONTROL");
        }
        if (second && covered && !trace.seen(STRAFE)) reject("DAMAGE_BEFORE_STRAFE");
        if (!enemyBullet(e.getSource()) || !second && e.getEntity() != body) {
            BrokenAccord.LOG.info("BA_CLIENT PACING OTHER_DAMAGE role={} us={} tick={} {}",
                    role, (now - origin) / 1000, server.getTickCount(), sourceInfo(e.getSource()));
            return;
        }
        event(second ? RETURN_DAMAGE : DAMAGE, now, server.getTickCount(), sourceInfo(e.getSource())
                + " amount=" + e.getNewDamage() + " health=" + e.getEntity().getHealth());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void death(LivingDeathEvent e) {
        if (!observing(e.getEntity())) return;
        long now = System.nanoTime();
        boolean credited = enemyBullet(e.getSource());
        deaths++;
        if (deaths == 1 && credited && e.getEntity() == body) trace.creditedDeath();
        event(deaths == 1 ? DEATH : SECOND_DEATH, now, server.getTickCount(),
                sourceInfo(e.getSource()) + " credited=" + credited + " life=" + deaths);
        if (!credited || e.getEntity() != body || deaths > 2)
            failure = new IllegalStateException("Unmatched final death");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void respawn(PlayerEvent.PlayerRespawnEvent e) {
        if (!observing(e.getEntity()) || !(e.getEntity() instanceof ServerPlayer p)) return;
        if (deaths != 1 || e.isEndConquered() || replacement != null || p == body || battle.team(p) != side) {
            failure = new IllegalStateException("Unmatched respawn");
            return;
        }
        replacement = p;
        event(RESPAWN, System.nanoTime(), server.getTickCount(), "sameOwner=true changedBody=true");
    }

    private Object renderedDeath;
    private int renderedLife;

    // BattleFeed handles the character change at NORMAL priority. Do not issue a read or
    // let a cached view from the old body stand in for the replacement's objective.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterClientTick(ClientTickEvent.Post e) {
        if (closed || ended || reason != null || clicked == null || !trace.seen(RESPAWN)
                || client.player == null || client.player == initial) return;
        if (replacementClient == null) replacementClient = client.player;
        observeView();
    }

    private boolean matchesReplacement(BattleMenu.View view) {
        return client.player != null && client.player == replacementClient && owner.equals(client.player.getUUID())
                && ready(client) && !client.getDebugOverlay().showDebugScreen() && client.level != null
                && client.player.level() == client.level && client.getSingleplayerServer() == server
                && !trace.seen(SECOND_DEATH) && view.ready() && view.stage() == BattleMenu.Stage.ACTIVE
                && view.role() == role && !view.spectatorCamera() && view.objective() != null
                && view.allows(BattleMenu.Action.REDEPLOY) && view.revision() != null
                && !view.revision().equals(beforeRespawn)
                && client.level.dimension().location().toString().equals(view.dimension());
    }

    private void observeView() {
        if (trace.seen(FRESH_VIEW) || trace.guidanceExpired(System.nanoTime())) return;
        var view = BattleUi.shownView();
        if (matchesReplacement(view)) {
            event(FRESH_VIEW, System.nanoTime(), -1, "life=2 sector=" + view.objective().sector()
                    + " cached=true replacement=true");
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void render(net.neoforged.neoforge.client.event.RenderFrameEvent.Post e) {
        renderedLife = 0;
        renderedDeath = null;
        guidanceRender = null;
        if (closed || ended || reason != null || client.getOverlay() != null) return;
        if (client.screen instanceof DeathScreen) renderedDeath = client.screen;
        var s = start;
        if (s != null && ready(client) && (s.life() == 1 ? client.player == initial && trace.seen(INITIAL_CONTROL) :
                client.player != initial && trace.seen(CONTROL))) renderedLife = s.life();
        if (replacementClient == null || guidanceFrame) return;
        // Require a render strictly after the first matching sample and after CONTROL.
        // Keep only the latest completed render, the one Main can actually capture.
        if (!trace.seen(FRESH_VIEW)) {
            observeView();
            return;
        }
        if (controlFrame && renderedLife == 2) {
            var view = BattleUi.shownView();
            if (matchesReplacement(view)) {
                guidanceRenderTime = System.nanoTime();
                guidanceRender = view;
            }
        }
    }

    private boolean ready(Minecraft mc) {
        return mc.screen == null && mc.getOverlay() == null && !mc.isPaused() && mc.isWindowActive()
                && mc.mouseHandler.isMouseGrabbed() && mc.player != null && mc.player.isAlive()
                && mc.getCameraEntity() == mc.player && mc.options.getCameraType().isFirstPerson()
                && !mc.options.hideGui && !mc.player.isPassenger() && !mc.player.isSpectator() && !mc.player.isCreative();
    }

    private void release() {
        if (walking != 0 || approaching) client.options.keyUp.setDown(false);
        if (strafing) {
            client.options.keyLeft.setDown(false);
            client.options.keyRight.setDown(false);
        }
        strafing = approaching = false;
        walking = 0;
        if (trigger != null) trigger.release(client);
    }

    private void respawnButton(Minecraft mc, DeathScreen screen) {
        release();
        if (mc.player == null || mc.player != initial || clicked != null || mc.getOverlay() != null) return;
        event(SCREEN, System.nanoTime(), -1, "client=true");
        if (!mc.player.isDeadOrDying()) return;
        String label = Component.translatable("deathScreen.respawn").getString();
        for (var child : screen.children()) {
            if (child instanceof AbstractButton b && b.active && b.visible && label.equals(b.getMessage().getString())) {
                clicked = mc.player;
                beforeRespawn = BattleUi.shownView().revision();
                event(CLICK, System.nanoTime(), -1, "enabled=true");
                require(screen.mouseClicked(b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0, 0),
                        "respawn button");
                return;
            }
        }
        if (!deathFrame && renderedDeath == screen) {
            frame = "DEATH";
            deathFrame = true;
        }
    }

    private void advance(Minecraft mc, Start s) {
        var player = mc.player;
        if (!ready(mc) || s == null || (s.life() == 1 ? player != initial || trace.seen(DEATH)
                : player == initial || clicked == null || trace.seen(SECOND_DEATH)
                        || replacementClient != null && player != replacementClient)) {
            release();
            return;
        }
        int life = s.life();
        if (walking != life && finished != life) {
            if (player.position().distanceToSqr(s.base()) > 0.25 || !player.onGround()
                    || player.getLookAngle().dot(s.forward()) < 0.98 || !rifle(player.getMainHandItem(), side)) return;
            walking = life;
            previous = s.progress(player.position());
            walkTicks = 0;
            event(life == 1 ? INITIAL_INPUT : INPUT, System.nanoTime(), -1, "life=" + life + " forward=true");
            mc.options.keyUp.setDown(true);
        } else if (walking == life) {
            double delta = s.progress(player.position());
            if (mc.options.keyUp.isDown() && player.input.forwardImpulse > 0 && delta > 0.02
                    && delta - previous > 0.02 && delta - previous < 1)
                moved = new Impulse(life, delta, player.position());
            previous = delta;
            if (++walkTicks >= 100 || delta >= s.distance() - 1 || player.getLookAngle().dot(s.forward()) < 0.95
                    || covered && life == 2 && moved != null && moved.life() == 2) {
                finished = life;
                release();
            }
        }
        if (renderedLife == 1 && life == 1 && !initialFrame && trace.seen(INITIAL_CONTROL)) {
            frame = "INITIAL";
            initialFrame = true;
        }
        if (renderedLife == 2 && life == 2 && !controlFrame && trace.seen(CONTROL)) {
            frame = "CONTROL";
            controlFrame = true;
        }
    }

    private void captureGuidance() {
        if (guidanceFrame || frame != null || guidanceRender == null
                || trace.guidanceExpired(guidanceRenderTime) || !matchesReplacement(guidanceRender)) return;
        var current = BattleUi.shownView();
        if (!matchesReplacement(current) || !current.revision().equals(guidanceRender.revision())
                || current.objective().sector() != guidanceRender.objective().sector()) return;
        event(GUIDANCE, guidanceRenderTime, -1, "life=2 sector=" + guidanceRender.objective().sector()
                + " sameBody=true visualReview=pending");
        frame = "GUIDANCE";
        guidanceFrame = true;
    }

    private void leaveCover(Minecraft mc) {
        if (!trace.seen(STRAFE)) {
            release();
            var forward = new Vec3(right.z, 0, -right.x);
            mc.player.setYRot((float)Math.toDegrees(Math.atan2(-forward.x, forward.z)));
            mc.player.setXRot(0);
            boolean left = lateral(start.base()) > 0;
            event(STRAFE, System.nanoTime(), -1, "life=2 left=" + left);
            strafing = true;
            (left ? mc.options.keyLeft : mc.options.keyRight).setDown(true);
        }
        if (strafing && mc.player.input.leftImpulse * Math.signum(lateral(start.base())) > 0) strafeInput = true;
        if (!trace.seen(EXIT_COVER) && ++strafeTicks > 60) {
            reject("STRAFE_STALLED");
            return;
        }
        double lane = lateral(mc.player.position()) * Math.signum(lateral(start.base()));
        if (lane <= 0.15 && strafing) release();
        if (!trace.seen(EXIT_COVER)) return;
        if (strafing) release();
        if (trace.seen(REENGAGED)) return;
        if (++exitTicks > 100 || mc.player.position().subtract(center).horizontalDistanceSqr() <= 1) {
            exitTicks = 101;
            release();
            return;
        }
        approaching = true;
        mc.options.keyUp.setDown(true);
    }

    private void attemptReply(Minecraft mc) {
        if (!ready(mc) || mc.player != replacementClient || !rifle(mc.player.getMainHandItem(), side)) {
            reject("LOST_REPLY_CONTROL");
            return;
        }
        if (covered && (!trace.seen(EXIT_COVER) || !trace.seen(REENGAGED))) {
            leaveCover(mc);
            return;
        }
        if (!trace.seen(REENGAGED)) return;
        if (covered && !strafeInput) {
            reject("NO_STRAFE_INPUT");
            return;
        }
        if (!trace.seen(TRIGGER)) {
            release();
            if (++waitTicks > 60) {
                reject("NO_CLEAR_REPLY");
                return;
            }
            var target = aim;
            if (target == null) return;
            var actor = mc.level.getEntity(target.id());
            if (actor == null || !actor.isAlive() || !target.uuid().equals(actor.getUUID())
                    || !mc.player.hasLineOfSight(actor)) return;
            var delta = actor.getEyePosition().subtract(mc.player.getEyePosition());
            mc.player.setYRot((float)Math.toDegrees(Math.atan2(-delta.x, delta.z)));
            mc.player.setXRot((float)-Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())));
            event(TRIGGER, System.nanoTime(), -1, "life=2 enemy=" + target.id());
            trigger.press(mc);
        } else if (++replyTicks >= 2) {
            trigger.release(mc);
            if (replyTicks > 40 && !trace.seen(ROUND_SPENT)) reject("NO_CONFIRMED_REPLY");
        }
    }

    public boolean tick(Minecraft mc) {
        long now = System.nanoTime();
        if (began == 0) began = now;
        require(mc == client && mc.getSingleplayerServer() == server
                && (mc.player == null || owner.equals(mc.player.getUUID())), "client changed");
        if (failure != null) reason = "ERROR";
        else if (ended) reason = "ROUND_END";
        else if (trace.seen(SECOND_DEATH)) reason = "SECOND_DEATH";
        else if (now - began >= 145_000_000_000L) reason = "TIMEOUT";
        else if (rejection != null) reason = rejection;
        else {
            if (mc.screen instanceof DeathScreen screen) respawnButton(mc, screen);
            else if (!controlFrame || !trace.seen(REENGAGED) && !(covered && guidanceFrame)) advance(mc, start);
            captureGuidance();
            if (trigger != null && controlFrame && guidanceFrame) {
                if (frame != null) {
                    if (trace.seen(REENGAGED)) release();
                    return true;
                }
                attemptReply(mc);
                if (rejection != null) reason = rejection;
                else if (!trace.seen(ROUND_SPENT) || replyTicks < 2) return true;
                else reason = trace.replyReady(covered) ? "CONTACT" : "INVALID_REPLY";
            } else {
                if (covered && !guidanceFrame && trace.guidanceExpired(now)) reason = "GUIDANCE_TIMEOUT";
                else {
                    if (!trace.seen(REENGAGED) || !controlFrame) return true;
                    // Preserve the original movement cutoff even if incoming fire beats the HUD.
                    release();
                    if (!guidanceFrame && !trace.guidanceExpired(now)) return true;
                    reason = guidanceFrame ? "CONTACT" : "GUIDANCE_TIMEOUT";
                }
            }
        }
        release();
        long stop = System.nanoTime();
        if (trigger != null) BrokenAccord.LOG.info("BA_CLIENT PACING REPLY role={} scenario={} ready={} strafeInput={} {}",
                role, scenario, trace.replyReady(covered), strafeInput, trace.replyIntervals());
        BrokenAccord.LOG.info("BA_CLIENT PACING RESULT role={} reason={} endUs={} {} {}",
                role, reason, (stop - origin) / 1000, trace.elapsed(stop), trace.intervals());
        return false;
    }

    public String takeFrame() {
        String next = frame;
        frame = null;
        return next;
    }

    private void cleanup() {
        if (battle == null) return;
        boolean released = battle.shotProbe == null;
        if (battle.shotProbe == probe) battle.shotProbe = null;
        if (!battle.closed || BrokenAccord.battle != null) return;
        var row = BrokenAccord.lastRound(server.overworld()).orElseThrow();
        BrokenAccord.LOG.info("BA_CLIENT PACING SUMMARY role={} {}", role, row);
        clean = released && row.matchId() == 1 && row.remainingSoldiers() == 0 && row.remainingArrows() == 0
                && battle.arrows.isEmpty() && BrokenAccord.profileCounters(server.overworld()).isEmpty();
        summaryMatches = row.natoDeployed() == 8 && row.edcDeployed() == 8
                && row.playerDeaths() == deaths && row.playerCombatDeaths() == deaths && deaths >= 1
                && row.soldierFallbacks() == 0 && row.targetingFailures() == 0 && row.arrowsFired() == 0
                && row.rifleShots() > 0 && row.watcherSeconds() == 0 && row.spectatorSeconds() == 0
                && (side == Side.NATO ? row.edcPlayerSeconds() : row.natoPlayerSeconds()) == 0
                && battle.providerTargets == 0;
    }

    public void close() {
        if (closed) return;
        closed = true;
        try {
            release();
        } finally {
            NeoForge.EVENT_BUS.unregister(this);
        }
        // Main waits for the post-stop server tick. Only an abort should still own a probe here.
        if (!checked && server.isRunning()) server.execute(() -> {
            if (battle != null && battle.shotProbe == probe) battle.shotProbe = null;
        });
    }

    public void verifyClosed() {
        boolean complete = closed && checked && failure == null && clean && summaryMatches && fullRoster
                && initialFrame && deathFrame && controlFrame && guidanceFrame && trace.guidanceReady()
                && (trigger == null || decisionAccepted && rejection == null && projectiles == 1
                    && trace.replyReady(covered) && trigger.released(client)
                    && !client.options.keyLeft.isDown() && !client.options.keyRight.isDown())
                && "CONTACT".equals(reason) && trace.status().equals("OBSERVED") && !client.options.keyUp.isDown();
        BrokenAccord.LOG.info("BA_CLIENT PACING END role={} complete={} cleaned={} summaryMatches={} {}",
                role, complete, checked && clean, summaryMatches, trace.intervals());
        if (failure != null) throw failure;
        require(complete, "incomplete observation " + reason + " " + trace.status());
    }
}
