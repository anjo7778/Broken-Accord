package org.brokenaccord;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.model.geom.ModelPart;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import org.brokenaccord.client.RiflemanRenderer;
import org.brokenaccord.locomotion.client.PillagerLocomotion.Outcome;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.client.ui.BattleUi;
import static org.brokenaccord.HostedDeployment.check;

/** Hosted ordinary camera. Only the two bots are staged. No render overrides or artificial damage. */
public final class HostedGaitPlayer {
    private static final int WATCH_TICKS = 640;
    private record Actor(UUID uuid, int id, Vec3 pos) {
        Actor(Soldier s) { this(s.getUUID(), s.getId(), s.position()); }
        Pillager client(Minecraft mc) {
            return mc.level.getEntity(id) instanceof Pillager p && uuid.equals(p.getUUID()) ? p : null;
        }
    }
    private record Sample(int tick, long battleTick, long match, int dead, int shots, int tickets,
                          Actor subject, Actor ally, Actor replacement) {}

    private final Minecraft mc;
    private final LocalPlayer local;
    private final MinecraftServer server;
    private final UUID owner;
    private final Side side, victimSide;
    private final Method gun, gunId;
    private final Path directory;
    private final org.brokenaccord.smoke.trauma.HostedTrauma trauma;
    private volatile Sample latest;
    private volatile boolean armed, observedEnd, done;
    private volatile Throwable failure;

    // Server-owned references. The renderer receives only immutable samples.
    private ServerPlayer player;
    private Battle battle;
    private Soldier subject, ally, replacement;
    private long match, due;
    private int elapsed, deathTick = -1, events, shotsAtCredit;
    private boolean fired, returning, owned;
    private Vec3 deployed;

    // Render thread only.
    private final ArrayDeque<CompletableFuture<Void>> writes = new ArrayDeque<>();
    private Sample frame;
    private int renders, count, first, armedFrames, liveFrames, absentFrames, replacementFrames;
    private boolean detached;
    private final boolean inspect = "observe".equals(System.getenv("BA_FIELD_GEAR"));
    private final Appearance appearance = new Appearance();

    private static String head(Pillager actor) {
        ItemStack stack = actor.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD);
        return stack.isEmpty() ? "none" : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private final class Appearance implements RiflemanRenderer.Probe {
        int pre, post, canceled, vanilla, setup, posed, restored, hands;
        String renderer;
        float headY, torsoY, headPitch, torsoPitch;

        void reset() {
            pre = post = canceled = vanilla = setup = posed = restored = hands = 0;
            renderer = "none";
            headY = torsoY = headPitch = torsoPitch = Float.NaN;
        }

        boolean tracked(net.minecraft.world.entity.Entity actor) {
            return inspect && frame != null && actor.getId() == frame.subject.id
                    && actor.getUUID().equals(frame.subject.uuid) && actor.level() == mc.level;
        }

        @Override public void sample(Pillager actor, ModelPart root, RiflemanRenderer.Stage stage,
                                     Outcome gait, boolean reduced) {
            if (!tracked(actor)) return;
            if (stage == RiflemanRenderer.Stage.VANILLA) vanilla++;
            if (stage == RiflemanRenderer.Stage.RESTORED) restored++;
            if (stage != RiflemanRenderer.Stage.AFTER && stage != RiflemanRenderer.Stage.VANILLA) return;
            if (stage == RiflemanRenderer.Stage.AFTER) setup++;
            if (!root.hasChild("head") || !root.hasChild("body")) return;
            var head = root.getChild("head");
            var body = root.getChild("body");
            headY = head.y;
            torsoY = body.y;
            headPitch = head.xRot;
            torsoPitch = body.xRot;
        }

        @Override public void weapon(Pillager actor, ModelPart root, RiflemanRenderer.WeaponStage stage, boolean applied) {
            if (tracked(actor) && applied && stage == RiflemanRenderer.WeaponStage.DRAW) posed++;
        }

        @Override public void hand(Pillager actor, ModelPart root, org.joml.Matrix4fc transform) {
            if (tracked(actor)) hands++;
        }

        void record(Sample sample, String file, Pillager victim) throws ReflectiveOperationException {
            if (sample.dead > 35) return;
            BrokenAccord.LOG.info("BA_CLIENT GEAR FRAME file={} tick={} match={} uuid={} id={} present={} live={} deathTime={} head={} weapon={} renderer={} pre={} canceled={} post={} vanilla={} setup={} posed={} restored={} hands={} headY={} torsoY={} headPitch={} torsoPitch={}",
                    file, sample.tick, sample.match, sample.subject.uuid, sample.subject.id, victim != null,
                    victim != null && victim.isAlive(), victim == null ? -1 : victim.deathTime,
                    victim == null ? "absent" : head(victim), victim == null ? "absent" : item(victim.getMainHandItem()),
                    renderer, pre, canceled, post, vanilla, setup, posed, restored, hands, headY, torsoY, headPitch, torsoPitch);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void pre(RenderLivingEvent.Pre<?, ?> event) {
        if (!appearance.tracked(event.getEntity())) return;
        appearance.pre++;
        if (event.isCanceled()) appearance.canceled++;
        appearance.renderer = event.getRenderer().getClass().getName();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(RenderLivingEvent.Post<?, ?> event) {
        if (appearance.tracked(event.getEntity())) appearance.post++;
    }

    HostedGaitPlayer(Minecraft mc, MinecraftServer server, Side victimSide) throws ReflectiveOperationException {
        this.mc = mc;
        this.server = server;
        this.victimSide = victimSide;
        side = victimSide == Side.NATO ? Side.EDC : Side.NATO;
        check(side.name().equals(System.getenv("BA_PROVIDER_VIEWER"))
                && "true".equals(System.getenv("BA_RAGDOLLIFIED")), "provider viewer");
        local = mc.player;
        owner = local.getUUID();
        directory = Path.of(System.getenv("BA_CLIENT_HOME"), "frames");
        Class<?> api = Class.forName("com.tacz.guns.api.item.IGun");
        gun = api.getMethod("getIGunOrNull", ItemStack.class);
        gunId = api.getMethod("getGunId", ItemStack.class);
        trauma = HostedGait.traumaField() ? new org.brokenaccord.smoke.trauma.HostedTrauma(server) : null;
        try {
            NeoForge.EVENT_BUS.register(this);
            if (inspect) RiflemanRenderer.observe(appearance);
        } catch (RuntimeException | Error error) {
            if (trauma != null) trauma.close();
            throw error;
        }
    }

    private static String rifle(Side faction) {
        return faction == Side.NATO ? "tacz:m4a1" : "tacz:ak47";
    }

    private String item(ItemStack stack) throws ReflectiveOperationException {
        Object equipped = gun.invoke(null, stack);
        return equipped == null ? "none" : gunId.invoke(equipped, stack).toString();
    }

    private void command(String text) throws Exception {
        check(server.getCommands().getDispatcher().execute(text, player.createCommandSourceStack()
                .withSuppressedOutput()) == 1, "provider command");
    }

    private void start() throws Exception {
        player = server.getPlayerList().getPlayer(owner);
        check(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && player != null && player.level() == server.overworld()
                && server.isSingleplayerOwner(player.getGameProfile()) && BrokenAccord.battle == null
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName()), "provider demo");
        command("ba sector 3");
        command("ba start 1 30 120");
        battle = BrokenAccord.battle;
        check(battle != null && battle.squads == null && battle.lanes == null
                && battle.weapons.available() && !battle.weapons.ragdoll, "provider battle");
        command("ba play " + side.name().toLowerCase(Locale.ROOT));
        deployed = player.position();
        match = battle.profileCounters().get("matchId");
        check(match > 0 && battle.round.tickets() == 30 && battle.team(player) == side
                && rifle(side).equals(item(player.getMainHandItem())), "provider deployment");
        BrokenAccord.LOG.info("BA_CLIENT FIELD START viewer={} victim={} match={} owner={} kit={} tickets=30 x={} y={} z={} tacz=true ragdollified=true gore=false trauma={} performance=false",
                side, victimSide, match, owner, rifle(side), deployed.x, deployed.y, deployed.z, trauma != null);
    }

    private Soldier find(Side team) {
        var candidates = battle.level.getEntitiesOfClass(Soldier.class, new AABB(battle.front().center()).inflate(42),
                s -> s.battle == battle && s.side == team && s.isAlive());
        check(candidates.size() == 1, "one soldier per side");
        var actor = candidates.getFirst();
        check(actor.rifle && !actor.isNoAi() && battle.level.getEntity(actor.getUUID()) == actor,
                "provider live identity");
        return actor;
    }

    private void stage(Soldier bot, Vec3 at, Vec3 face) {
        check(battle.level.noCollision(bot, bot.getBoundingBox().move(at.subtract(bot.position()))),
                "provider lane obstructed");
        bot.getNavigation().stop();
        bot.cooldown = Integer.MAX_VALUE;
        bot.setDeltaMovement(Vec3.ZERO);
        bot.moveTo(at.x, at.y, at.z, (float) Math.toDegrees(Math.atan2(-face.x, face.z)), 0);
        bot.setYHeadRot(bot.getYRot());
    }

    private void stage() throws Exception {
        subject = find(victimSide);
        ally = find(side);
        check(rifle(side).equals(item(ally.getMainHandItem()))
                && rifle(victimSide).equals(item(subject.getMainHandItem())), "provider bot weapons");
        // Keep the original 15-block lane perpendicular to the real deployment sightline.
        // The victim is closer to the allied bot than to the player and clear of the replacement lane.
        var facing = battle.front().forward();
        var direction = side == Side.NATO ? facing : facing.getOpposite();
        Vec3 ahead = new Vec3(direction.getStepX(), 0, direction.getStepZ());
        Vec3 across = new Vec3(facing.getClockWise().getStepX(), 0, facing.getClockWise().getStepZ());
        Vec3 line = deployed.add(ahead.scale(16));
        stage(subject, line.add(across.scale(2)), across.scale(-1));
        stage(ally, line.add(across.scale(-13)), across);
        check(subject.distanceToSqr(ally) == 225 && subject.distanceToSqr(player) > 225
                && player.hasLineOfSight(subject) && ally.hasLineOfSight(subject), "provider lane");
        if (trauma != null) trauma.lane(match, subject, ally);
        BrokenAccord.LOG.info("BA_CLIENT FIELD LANE victim={} id={} item={} ally={} allyId={} allyItem={} distance=15 tick={}",
                subject.getUUID(), subject.getId(), rifle(victimSide), ally.getUUID(), ally.getId(),
                rifle(side), server.getTickCount());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void death(LivingDeathEvent event) {
        if (!server.isSameThread() || subject == null || event.getEntity() != subject) return;
        var src = event.getSource();
        var direct = src.getDirectEntity();
        String kind = direct == null ? "none" : direct.getClass().getSimpleName();
        boolean ownerMatch = direct instanceof Projectile projectile && projectile.getOwner() == ally;
        owned = ownerMatch && src.getEntity() == ally && "EntityKineticBullet".equals(kind)
                && !event.isCanceled();
        deathTick = server.getTickCount();
        if (inspect) {
            try {
                BrokenAccord.LOG.info("BA_CLIENT GEAR DEATH match={} tick={} uuid={} id={} head={} weapon={}",
                        match, deathTick, subject.getUUID(), subject.getId(), head(subject), item(subject.getMainHandItem()));
            } catch (ReflectiveOperationException ex) {
                failure = ex;
            }
        }
        BrokenAccord.LOG.info("BA_CLIENT FIELD DEATH match={} tick={} victim={} attacker={} direct={} id={} ownerMatch={} canceled={} owned={} events={}",
                match, deathTick, subject.getUUID(), src.getEntity() == ally ? ally.getUUID() : "other",
                kind, direct == null ? -1 : direct.getId(), ownerMatch, event.isCanceled(), owned, ++events);
    }

    private void account(long tick, long pending, long next) throws ReflectiveOperationException {
        int kills = side == Side.NATO ? battle.natoKills : battle.edcKills;
        int other = side == Side.NATO ? battle.edcKills : battle.natoKills;
        check(owned && events == 1 && returning && !subject.isAlive()
                && kills == 1 && other == 0 && battle.hits > 0, "provider credit");
        ally.cooldown = Integer.MAX_VALUE;
        if (battle.deaths == 0) {
            check(due == 0 && server.getTickCount() - deathTick <= Battle.STEP, "missing casualty poll");
            return;
        }
        check(battle.deaths == 1 && battle.round.tickets() == (victimSide == Side.NATO ? 29 : 30),
                "provider ticket debit");
        if (due == 0) {
            due = tick + (victimSide == Side.NATO ? 80 : 140);
            shotsAtCredit = battle.weapons.shots;
            BrokenAccord.LOG.info("BA_CLIENT FIELD CREDIT match={} tick={} battle={} due={} kills={} otherKills={} deaths={} hits={} tickets={} shots={}",
                    match, server.getTickCount(), tick, due, kills, other, battle.deaths, battle.hits,
                    battle.round.tickets(), shotsAtCredit);
        }
        check(battle.weapons.shots == shotsAtCredit, "second exchange");
        if (tick < due) {
            check(pending == 1 && next == due && battle.spawns == 2 && battle.replacements == 0,
                    "provider replacement queue");
            return;
        }
        check(pending == 0 && next == 0 && battle.spawns == 3 && battle.replacements == 1,
                "provider replacement count");
        if (replacement == null) {
            replacement = find(victimSide);
            check(tick == due && replacement != subject && replacement.getId() != subject.getId()
                    && !replacement.getUUID().equals(subject.getUUID())
                    && subject.isRemoved() && battle.level.getEntity(subject.getUUID()) == null
                    && rifle(victimSide).equals(item(replacement.getMainHandItem())), "replacement identity");
            BrokenAccord.LOG.info("BA_CLIENT FIELD RETURN match={} tick={} battle={} due={} side={} uuid={} id={} item={} x={} y={} z={} originalGone=true",
                    match, server.getTickCount(), tick, due, victimSide, replacement.getUUID(), replacement.getId(),
                    rifle(victimSide), replacement.getX(), replacement.getY(), replacement.getZ());
        }
        check(replacement.isAlive() && battle.level.getEntity(replacement.getUUID()) == replacement,
                "replacement changed");
        // Keep the real new soldier at its native spawn. A second casualty would confound body expiry.
        replacement.cooldown = Integer.MAX_VALUE;
        replacement.getNavigation().stop();
    }

    private void stop() throws Exception {
        check(replacement != null && battle.replacements == 1 && battle.playerDeaths == 0,
                "provider replacement absent");
        command("ba stop");
        var row = BrokenAccord.lastRound(battle.level).orElseThrow();
        check(row.matchId() == match && row.remainingSoldiers() == 0 && row.remainingArrows() == 0
                && row.playerDeaths() == 0 && row.rifleShots() == shotsAtCredit && row.rifleShots() >= 2
                && row.soldierFallbacks() == 0 && row.targetingFailures() == 0 && row.arrowsFired() == 0
                && (side == Side.NATO ? row.natoPlayerSeconds() : row.edcPlayerSeconds()) > 0
                && !ally.isAlive() && !replacement.isAlive(), "provider teardown");
        command("ba reset");
        check(BrokenAccord.battle == null && BrokenAccord.lastRound(battle.level).isEmpty(), "provider reset");
        BrokenAccord.LOG.info("BA_CLIENT FIELD STOP match={} tick={} dead={} shots={} playerDeaths=0 replacements=1 soldiers=0 arrows=0 reset=true",
                match, server.getTickCount(), server.getTickCount() - deathTick, row.rifleShots());
        done = true;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tick(ServerTickEvent.Post event) {
        if (event.getServer() != server || done || failure != null) return;
        try {
            if (battle == null) {
                start();
                return;
            }
            check(BrokenAccord.battle == battle && !battle.closed && battle.round.index() == 0
                    && server.getPlayerList().getPlayer(owner) == player && player.connection.player == player
                    && player.level() == battle.level && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                    && player.isAlive() && battle.team(player) == side && !battle.watchers.contains(owner)
                    && !battle.rifleman.pending(owner) && !battle.rifleman.arriving(owner)
                    && player.position().distanceToSqr(deployed) < 0.001
                    && battle.weapons.fallbacks == 0 && battle.targeting.failures == 0, "provider round");
            check(++elapsed < 1810, "provider time budget");
            if (battle.spawns == 0) return;
            if (subject == null) stage();
            check(ally.isAlive() && battle.level.getEntity(ally.getUUID()) == ally, "provider ally");
            ally.getNavigation().stop();
            var counters = battle.profileCounters();
            long now = counters.get("battleTick");
            if (deathTick == -1) {
                check(subject.isAlive() && battle.spawns == 2 && elapsed < 1060, "provider first casualty");
                subject.getNavigation().stop();
                if (!fired && armed) {
                    check(battle.weapons.shots == 0, "premature shot");
                    subject.cooldown = 0;
                    fired = true;
                }
                if (fired && !returning && battle.weapons.shots > 0) {
                    check(battle.weapons.shots == 1 && subject.getTarget() == ally, "outgoing identity");
                    subject.cooldown = Integer.MAX_VALUE;
                    ally.cooldown = 0;
                    returning = true;
                    BrokenAccord.LOG.info("BA_CLIENT FIELD OUTGOING tick={} victim={} target={}",
                            server.getTickCount(), subject.getUUID(), ally.getUUID());
                }
            } else {
                account(now, counters.get("pendingReplacements"), counters.get("nextReplacementTick"));
                if (observedEnd) {
                    stop();
                    return;
                }
            }
            latest = new Sample(server.getTickCount(), now, match,
                    deathTick < 0 ? -1 : server.getTickCount() - deathTick, battle.weapons.shots,
                    battle.round.tickets(), new Actor(subject), new Actor(ally),
                    replacement == null ? null : new Actor(replacement));
        } catch (Exception | LinkageError ex) {
            BrokenAccord.LOG.info("BA_CLIENT FIELD ABORT age={} tick={} cause={} line={}", elapsed,
                    server.getTickCount(), ex.getClass().getSimpleName(), line(ex));
            failure = ex;
        }
    }

    private static int line(Throwable ex) {
        for (StackTraceElement e : ex.getStackTrace())
            if (HostedGaitPlayer.class.getName().equals(e.getClassName())) return e.getLineNumber();
        return -1;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void before(RenderFrameEvent.Pre event) {
        renders++;
        frame = latest;
        if (inspect) appearance.reset();
    }

    private boolean cameraReady() {
        if (mc.level == null || mc.getSingleplayerServer() != server || mc.player != local
                || !local.isAlive() || local.isSpectator() || local.isCreative()
                || mc.isPaused() || mc.screen != null || mc.getOverlay() != null
                || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()
                || mc.getCameraEntity() != local || !mc.options.getCameraType().isFirstPerson()) return false;
        var view = BattleUi.shownView();
        return view.stage() == BattleMenu.Stage.ACTIVE && view.role().name().equals(side.name())
                && view.objective() != null && view.objective().sector() == 1 && !view.spectatorCamera()
                && view.dimension().equals(mc.level.dimension().location().toString());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void capture(RenderFrameEvent.Post event) {
        Sample s = frame;
        frame = null;
        if (s == null || failure != null || done || observedEnd) return;
        try {
            boolean ready = cameraReady() && rifle(side).equals(item(local.getMainHandItem()));
            if (count == 0) {
                if (!ready || s.subject.client(mc) == null || s.ally.client(mc) == null) return;
                first = renders;
            }
            check(ready && renders == first + count && count < 2100, "provider view gap or bound");
            Pillager original = s.subject.client(mc);
            Pillager allyActor = s.ally.client(mc);
            Pillager fresh = s.replacement == null ? null : s.replacement.client(mc);
            boolean live = original != null && original.isAlive();
            String freshItem = fresh == null ? "none" : item(fresh.getMainHandItem());
            boolean replacementLive = fresh != null && fresh.isAlive() && SoldierRoster.contains(server, fresh)
                    && rifle(victimSide).equals(freshItem);
            if (s.shots == 0 && live && allyActor != null && allyActor.isAlive()
                    && SoldierRoster.contains(server, original) && SoldierRoster.contains(server, allyActor)
                    && rifle(victimSide).equals(item(original.getMainHandItem()))
                    && rifle(side).equals(item(allyActor.getMainHandItem()))) armedFrames++;
            if (s.shots > 0 && s.dead < 0 && live) liveFrames++;
            if (s.dead >= 0 && original == null) absentFrames++;
            if (replacementLive) {
                check(original == null, "invalid replacement view");
                replacementFrames++;
            }
            var camera = mc.gameRenderer.getMainCamera();
            Vec3 pos = camera.getPosition();
            long time = System.nanoTime();
            String name = String.format(Locale.ROOT, "field-%04d.png", ++count);
            if (inspect) appearance.record(s, name, original);
            if (writes.size() >= 4) writes.removeFirst().join();
            var image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            writes.addLast(CompletableFuture.runAsync(() -> {
                try (image) {
                    image.writeToFile(directory.resolve(name));
                } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
            }));
            BrokenAccord.LOG.info("BA_CLIENT FIELD FRAME file={} render={} ns={} match={} tick={} battle={} clientTime={} dead={} shots={} tickets={} viewer={} kit={} camera=first hud=true x={} y={} z={} yaw={} pitch={} id={} uuid={} sx={} sy={} sz={} present={} live={} ally={} fresh={} freshId={} freshLive={} freshItem={}",
                    name, renders, time, s.match, s.tick, s.battleTick, mc.level.getGameTime(), s.dead,
                    s.shots, s.tickets, side, rifle(side), pos.x, pos.y, pos.z, camera.getYRot(), camera.getXRot(),
                    s.subject.id, s.subject.uuid, s.subject.pos.x, s.subject.pos.y, s.subject.pos.z,
                    original != null, live, allyActor != null && allyActor.isAlive(),
                    s.replacement == null ? "none" : s.replacement.uuid, s.replacement == null ? -1 : s.replacement.id,
                    replacementLive, freshItem);
            if (trauma != null) trauma.frame(renders, name, time);
            if (armedFrames >= 12) armed = true;
            if (s.dead >= WATCH_TICKS) {
                check(liveFrames >= 2 && absentFrames >= 2 && replacementFrames >= 2 && replacementLive,
                        "incomplete player evidence");
                observedEnd = true;
            }
        } catch (Exception | LinkageError ex) {
            BrokenAccord.LOG.info("BA_CLIENT FIELD VIEW_FAIL frame={} render={} cause={} line={}",
                    count, renders, ex.getClass().getSimpleName(), line(ex));
            failure = ex;
        }
    }

    private void close() {
        if (detached) return;
        detached = true;
        try {
            NeoForge.EVENT_BUS.unregister(this);
            if (inspect) RiflemanRenderer.observe(null);
        } finally {
            try {
                if (trauma != null) trauma.close();
            } finally {
                for (var write : writes) write.handle((unused, error) -> null).join();
            }
        }
    }

    boolean finished() {
        if (failure != null) throw new IllegalStateException("Provider field scene", failure);
        if (!done) return false;
        try {
            for (var write : writes) write.join();
            if (trauma != null) trauma.finish(count);
        } finally {
            close();
        }
        BrokenAccord.LOG.info("BA_CLIENT FIELD PASS viewer={} frames={} armed={} live={} absent={} replacement={} cleaned=true expiry=review",
                side, count, armedFrames, liveFrames, absentFrames, replacementFrames);
        return true;
    }

    CompletableFuture<Void> abort() {
        close();
        return server.submit(() -> {
            if (battle != null && BrokenAccord.battle == battle && !battle.closed)
                battle.close("Provider field scene aborted");
        });
    }
}
