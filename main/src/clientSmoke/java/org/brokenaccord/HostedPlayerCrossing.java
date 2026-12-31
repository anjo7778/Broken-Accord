package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.lanesampling.AllySnapshot;
import org.brokenaccord.lanesampling.EntitySnapshots;
import org.brokenaccord.lanesampling.Sampling;
import org.brokenaccord.smoke.player.HostedPlayerChecks;

/** Two fresh 1v1 matches in one temporary demo. The owner crosses the shot on foot. */
public final class HostedPlayerCrossing {
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean rifle = Boolean.getBoolean("brokenaccord.expectCompat");
    private final boolean respawn = "true".equals(System.getenv("BA_CROSSING_RESPAWN"));
    private final HostedPlayerChecks replacementCheck = new HostedPlayerChecks();
    private volatile BattleMenu.View firstDeployment;
    private record Lane(Vec3 start, int shooter, UUID ally, int enemy, UUID target) {}
    private volatile Lane lane;
    private volatile boolean walking, released, landed;
    private volatile RuntimeException failure;

    // Client thread.
    private CompletableFuture<Void> transition;
    private int completed;
    private boolean registered, stopping, checkingReplacement, checkStarted;
    private double previous;
    private int steps, strideTick;
    private volatile int inputChanges;

    // Server thread.
    private Battle battle;
    private ServerPlayer player;
    private Soldier shooter, target;
    private ItemStack weapon;
    private long match;
    private int before, holds, movingHolds;
    private boolean armed, arrowSeen;
    private double priorZ;
    private Lives lives;
    private int priorHits, priorWaits;

    public HostedPlayerCrossing(Minecraft mc) throws IOException {
        server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        check(server != null && mc.player != null && Boolean.getBoolean("brokenaccord.clientSmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")) && "true".equals(System.getenv("BA_CROSSING"))
                && "false".equals(System.getenv("BA_RAGDOLL_CONTROL")) && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                && System.getenv("BA_RAGDOLL_COMBAT") == null
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo")),
                "isolation");
        owner = mc.player.getUUID();
        NeoForge.EVENT_BUS.register(this);
        registered = true;
        checkingReplacement = respawn;
        transition = server.submit(() -> start(Side.NATO));
    }

    private ServerPlayer owner() {
        var p = server.getPlayerList().getPlayer(owner);
        check(server.isSameThread() && server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && p != null && p.isAlive() && p.level() == server.overworld() && !p.isPassenger()
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && server.isSingleplayerOwner(p.getGameProfile()),
                "owner");
        return p;
    }

    private void command(String command) {
        try {
            check(server.getCommands().getDispatcher().execute(command, owner().createCommandSourceStack()
                    .withSuppressedOutput()) == 1, command);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException error) {
            throw new IllegalStateException("Crossing command failed", error);
        }
    }

    private void start(Side side) {
        player = owner();
        check(BrokenAccord.battle == null, "overlap");
        if (side == Side.NATO) {
            check(BrokenAccord.lastRound(server.overworld()).isEmpty(), "stale demo");
            command("ba sector 6");
        }
        command("ba start 1 30 60");
        battle = BrokenAccord.battle;
        // The replacement trial uses the live rifleman kit and the existing scripted death checks.
        command((respawn ? "ba play " : "ba join ") + (side == Side.NATO ? "nato" : "edc"));
        // The initial player faces south. Only the replacement trial includes a death before walking.
        player.teleportTo(server.overworld(), player.getX(), player.getY(), player.getZ(), 0, 0);
        var counts = battle.profileCounters();
        match = counts.get("matchId");
        check(match == (side == Side.NATO ? 1 : 2) && counts.get("botsPerSide") == 1
                && battle.team(player) == side && battle.squads == null && battle.weapons.available() == rifle, "match");
        shooter = target = null;
        armed = arrowSeen = false;
        holds = movingHolds = 0;
        priorHits = priorWaits = 0;
        battle.lanes = new Battle.Lanes();
        if (respawn) {
            firstDeployment = null;
            lives = new Lives(player);
            battle.shotProbe = lives;
        }
    }

    private void arrange(boolean firstLife) {
        Vec3 start = player.position();
        var level = server.overworld();
        for (Soldier bot : level.getEntitiesOfClass(Soldier.class, new AABB(battle.front().center()).inflate(32),
                bot -> bot.battle == battle && bot.isAlive())) {
            boolean friend = battle.team(player) == bot.side;
            if (friend) shooter = bot;
            else target = bot;
            bot.setNoAi(true);
            bot.getNavigation().stop();
            bot.setDeltaMovement(Vec3.ZERO);
            bot.cooldown = Integer.MAX_VALUE;
            bot.moveTo(start.x + (friend ? -5 : 5), start.y, start.z + (firstLife ? 0 : 3), 0, 0);
        }
        check(shooter != null && target != null && shooter.hasLineOfSight(target)
                && shooter.isAlliedTo(player) && !target.isAlliedTo(player), "roster");
        target.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1000);
        target.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1);
        target.setHealth(1000);
        if (lives != null && !firstLife) {
            check(lives.shooterId.equals(shooter.getUUID()) && lives.targetId.equals(target.getUUID())
                    && weapon == shooter.getMainHandItem() && ammo() == before, "changed bots or weapon");
        }
        weapon = shooter.getMainHandItem();
        before = ammo();
        check(shooter.rifle == rifle && (rifle ? before == 30 : weapon.is(Items.BOW)), "loadout");
        if (firstLife) {
            lives.shooterId = shooter.getUUID();
            lives.targetId = target.getUUID();
            return;
        }
        priorZ = start.z;
        lane = new Lane(start, shooter.getId(), shooter.getUUID(), target.getId(), target.getUUID());
        BrokenAccord.LOG.info("BA_CLIENT CROSS START side={} match={} rifle={} ammo={} distance=10 bots=1",
                shooter.side, match, rifle, before);
    }

    /** Server-only observations of real ordered shots in the replacement trial. */
    private final class Lives implements Battle.ShotProbe {
        final ServerPlayer original;
        UUID shooterId, targetId;
        AllySnapshot firstBody;
        boolean deadSeen, triggered;
        int replacementSamples, movingBlocks, readyShots;

        Lives(ServerPlayer original) { this.original = original; }

        @Override public void spawned(Soldier soldier, int slot, boolean replacement) {}
        @Override public void before(Soldier soldier) {}
        @Override public void after(Soldier soldier) {
            if (failure != null || player == original) return;
            try {
                check(soldier == shooter && replacementSamples > 0, "unexpected weapon result");
                var w = battle.weapons;
                // A clear decision permits a shot. Record whether this exact call actually fired.
                BrokenAccord.LOG.info("BA_CLIENT ORDER_RESULT side={} match={} index={} tick={} shots={} arrows={} ammo={} waits={}",
                        soldier.side, match, replacementSamples, battle.level.getGameTime(),
                        w.shots, w.arrows, ammo(), w.waits);
            } catch (RuntimeException error) { failure = error; }
        }
        @Override public void friendlyContact() {
            failure = new IllegalStateException("Unexpected friendly bot contact");
        }

        @Override public void sampled(Soldier bot, Sampling sampling, LaneDecision decision, long nanos) {
            if (failure != null) return;
            try {
                var snapshot = EntitySnapshots.player(battle.level, owner, shooter.side.name());
                var sample = sampling.sample();
                check(bot == shooter && owner() == player && sampling.issue() == Sampling.Issue.NONE
                        && sample.expectedBodies() == 2 && sample.bodies().size() == 2
                        && snapshot.presence() == AllySnapshot.Presence.ACTIVE && sample.tick() == snapshot.tick()
                        && snapshot.position().equals(EntitySnapshots.point(player.position())), "live body identity");
                var body = sample.bodies().stream().filter(value -> owner.equals(value.id())).findFirst().orElseThrow();
                check(body.min().equals(snapshot.min()) && body.max().equals(snapshot.max())
                        && body.velocity().equals(snapshot.knownMovement()), "stale owner body");
                if (player == original) {
                    check(firstBody == null && decision.action() == LaneDecision.Action.WAIT
                            && owner.equals(decision.friendly()), "first life was not protected");
                    firstBody = snapshot;
                } else {
                    check(firstBody != null && deadSeen && player.getUUID().equals(original.getUUID())
                            && original.isDeadOrDying() && !player.isRemoved(), "replacement life");
                    BrokenAccord.LOG.info("BA_CLIENT POSTURE side={} match={} index={} tick={} offsetMm={} crouch={} sprint={} pose={} inputChanges={}",
                            shooter.side, match, replacementSamples + 1, sample.tick(),
                            Math.round((player.getZ() - lane.start.z - 3) * 1000), player.isCrouching(),
                            player.isSprinting(), player.getPose(), inputChanges);
                    check(!player.isCrouching() && !player.isSprinting()
                            && player.getPose() == net.minecraft.world.entity.Pose.STANDING, "unexpected crossing posture");
                    replacementSamples++;
                    BrokenAccord.LOG.info("BA_CLIENT ORDER side={} match={} index={} tick={} decision={} zMm={} offsetMm={} stepMm={} knownMm={} upright=true ammo={}",
                            shooter.side, match, replacementSamples, sample.tick(), decision.action(),
                            Math.round(player.getZ() * 1000), Math.round((player.getZ() - lane.start.z - 3) * 1000),
                            Math.round((player.getZ() - priorZ) * 1000), Math.round(snapshot.knownMovement().z() * 1000), ammo());
                    if (decision.mayFire()) readyShots++;
                    if (decision.action() == LaneDecision.Action.WAIT && owner.equals(decision.friendly())
                            && snapshot.knownMovement().z() > 0.02 && !body.min().equals(firstBody.min())) movingBlocks++;
                }
            } catch (RuntimeException error) { failure = error; }
        }

        void watchOriginal() {
            if (shooter == null) {
                if (battle.spawns == 2) arrange(true);
                return;
            }
            var guard = battle.lanes;
            check(ammo() == before && battle.weapons.shots + battle.weapons.arrows == 0
                    && guard.clears == 0 && guard.rechecks == 0 && battle.playerDeaths <= 1,
                    "discharge before replacement");
            if (!triggered && original.onGround() && original.getKnownMovement().lengthSqr() < 0.01) {
                shooter.cooldown = 0;
                triggered = true;
            }
            if (firstDeployment == null) {
                if (guard.waits == 0) return;
                check(guard.waits == 1 && firstBody != null && owner() == original && battle.hits == 0,
                        "original wait");
                shooter.cooldown = Integer.MAX_VALUE;
                var reply = BattleMenu.handle(server, owner, null, BattleMenu.Action.READ, null);
                check(reply.accepted(), "original menu");
                BrokenAccord.LOG.info("BA_CLIENT LIFE BLOCK side={} match={} held=1 owner=true ammo={} fired=0",
                        shooter.side, match, before);
                firstDeployment = reply.view();
            }
            if (!deadSeen && original.isDeadOrDying()) {
                var snapshot = EntitySnapshots.player(battle.level, owner, shooter.side.name());
                check(snapshot.presence() == AllySnapshot.Presence.DEAD && battle.playerDeaths == 1
                        && battle.playerCombatDeaths == 1, "missing dead owner");
                deadSeen = true;
                BrokenAccord.LOG.info("BA_CLIENT LIFE DEAD side={} match={} presence=DEAD deaths=1", shooter.side, match);
            }
        }

        void installReplacement() {
            var replacement = owner();
            check(deadSeen && replacement != original && original.getUUID().equals(replacement.getUUID())
                    && replacement.connection.player == replacement && battle.team(replacement) == shooter.side
                    && shooter.isAlliedTo(replacement) && !target.isAlliedTo(replacement)
                    && battle.lanes.waits == 1 && battle.hits == 2 && battle.playerDeaths == 1
                    && battle.round.tickets() == (shooter.side == Side.NATO ? 29 : 30), "replacement state");
            player = replacement;
            priorHits = battle.hits;
            priorWaits = battle.lanes.waits;
            // Face north and back across the same +Z lane. No forward double taps or position change.
            player.teleportTo(battle.level, player.getX(), player.getY(), player.getZ(), 180, 0);
            BrokenAccord.LOG.info("BA_CLIENT LIFE REPLACED side={} match={} sameUuid=true changedObject=true tickets={} setupHits={}",
                    shooter.side, match, battle.round.tickets(), priorHits);
            arrange(false);
        }
    }

    private int ammo() {
        if (!rifle) return 0;
        try {
            var api = Class.forName("com.tacz.guns.api.item.IGun");
            int mag = ((Number)api.getMethod("getCurrentAmmoCount", ItemStack.class)
                    .invoke(weapon.getItem(), weapon)).intValue();
            return mag + ((Boolean)api.getMethod("hasBulletInBarrel", ItemStack.class)
                    .invoke(weapon.getItem(), weapon) ? 1 : 0);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Crossing ammo unavailable", error);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void beforeOrders(ServerTickEvent.Post event) {
        if (event.getServer() != server || battle == null || failure != null || !walking || armed) return;
        try {
            // Arm once on approach. The real order cadence, guard and weapon handle every attempt thereafter.
            if (lane != null && player.getZ() >= lane.start.z + (respawn ? 2.6 : 2.4)) {
                shooter.cooldown = 0;
                armed = true;
            }
        } catch (RuntimeException error) { failure = error; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void afterOrders(ServerTickEvent.Post event) {
        if (event.getServer() != server || battle == null || failure != null) return;
        try {
            check(battle == BrokenAccord.battle && !battle.closed && battle.deaths == 0
                    && battle.weapons.fallbacks == 0 && battle.targeting.failures == 0, "battle changed");
            if (lives != null && player == lives.original) {
                lives.watchOriginal();
                return;
            }
            check(owner() == player && battle.playerDeaths == (respawn ? 1 : 0), "unexpected owner change");
            if (lane == null) {
                if (battle.spawns == 2) arrange(false);
                return;
            }
            double dz = player.getZ() - priorZ;
            priorZ = player.getZ();
            double offset = player.getZ() - lane.start.z - 3;
            check(Math.abs(player.getX() - lane.start.x) < 0.2 && Math.abs(player.getY() - lane.start.y) < 0.2
                    && dz >= -0.02 && dz < 1 && offset < 6, "unexpected movement");
            if (!armed) return;
            var guard = battle.lanes;
            var w = battle.weapons;
            check(shooter.getMainHandItem() == weapon && shooter.rifle == rifle && shooter.shotPolicy.faults() == 0
                    && w.resupplies == 0 && guard.rechecks == 0 && shooter.getTarget() == target
                    && shooter.hasLineOfSight(target) && (rifle ? guard.bowChecks : guard.rifleChecks) == 0, "weapon");
            if (guard.waits > priorWaits + holds) {
                var motion = EntitySnapshots.player(server.overworld(), owner, shooter.side.name()).knownMovement();
                check(guard.waits == priorWaits + holds + 1 && guard.clears == 0 && owner.equals(guard.last.friendly())
                        && guard.last.action() == org.brokenaccord.firelane.LaneDecision.Action.WAIT
                        && battle.hits == priorHits && target.getHealth() == 1000 && w.waits == 0 && w.shots == 0 && w.arrows == 0
                        && battle.arrows.isEmpty() && before == ammo(), "hold");
                holds++;
                boolean moving = dz > 0.02 && motion.z() > 0.02 && walking;
                if (moving) movingHolds++;
                BrokenAccord.LOG.info("BA_CLIENT CROSS HOLD side={} match={} owner=true reason={} offsetMm={} stepMm={} knownMm={} moving={} ammo={} faults=0 fallbacks=0",
                        shooter.side, match, guard.last.reason(), Math.round(offset * 1000), Math.round(dz * 1000),
                        Math.round(motion.z() * 1000), moving, before);
            }
            if (battle.arrows.stream().anyMatch(a -> a.getOwner() == shooter && !a.isRemoved())) arrowSeen = true;
            if (w.shots + w.arrows == 0) return;
            check(holds > 0 && movingHolds > 0 && guard.clears > 0 && guard.last.mayFire() && offset > 0.3
                    && (rifle ? w.arrows == 0 && ammo() == before - w.shots : w.shots == 0), "discharge");
            if (battle.hits > priorHits && target.getHealth() < 1000 && (rifle || arrowSeen)) landed = true;
        } catch (RuntimeException error) { failure = error; }
    }

    private void finish(int movingSteps) {
        var current = battle;
        var w = current.weapons;
        var side = shooter.side;
        int after = ammo();
        float damage = 1000 - target.getHealth();
        check(landed && released && movingSteps > 0 && player.getZ() - lane.start.z >= 5 && damage > 0
                && current.lanes.waits == priorWaits + holds && current.lanes.clears >= w.shots + w.arrows
                && current.lanes.bowChecks + current.lanes.rifleChecks == current.lanes.clears + priorWaits + holds,
                "clearance");
        if (respawn) {
            check(lives.movingBlocks >= movingHolds && lives.readyShots == current.lanes.clears
                    && lives.replacementSamples == holds + lives.readyShots, "replacement sampling");
            BrokenAccord.LOG.info("BA_CLIENT LIFE SAMPLED side={} match={} samples={} moving={} clears={} fresh=true",
                    side, match, lives.replacementSamples, lives.movingBlocks, lives.readyShots);
        }
        command("ba stop");
        var row = BrokenAccord.lastRound(server.overworld()).orElseThrow();
        check(current.closed && row.matchId() == match && row.natoDeployed() == 1 && row.edcDeployed() == 1
                && row.rifleShots() == w.shots && row.arrowsFired() == w.arrows
                && row.playerDeaths() == (respawn ? 1 : 0) && row.playerCombatDeaths() == row.playerDeaths()
                && current.shotProbe == null && row.targetingFailures() == 0 && row.soldierFallbacks() == 0
                && row.remainingArrows() == 0 && row.remainingSoldiers() == 0 && current.arrows.isEmpty()
                && shooter.isRemoved() && target.isRemoved() && BrokenAccord.profileCounters(server.overworld()).isEmpty(),
                "cleanup");
        BrokenAccord.LOG.info("BA_CLIENT CROSS PASS side={} match={} rifle={} steps={} held={} movingHolds={} clears={} before={} after={} shots={} arrows={} arrowSeen={} hits={} damage={} faults=0 fallbacks=0 rechecks=0 released=true cleaned=true",
                side, match, rifle, movingSteps, holds, movingHolds, current.lanes.clears, before, after,
                w.shots, w.arrows, arrowSeen, current.hits - priorHits, damage);
        lives = null;
        firstDeployment = null;
        battle = null;
        lane = null;
    }

    /** Render thread. A complete stop is acknowledged before starting the other role. */
    public boolean tick(Minecraft mc) {
        if (failure != null) throw failure;
        if (checkingReplacement) {
            if (!transition.isDone()) return true;
            transition.join();
            if (!checkStarted) {
                var initial = firstDeployment;
                if (initial == null || mc.player == null || mc.getOverlay() != null || mc.screen != null) return true;
                try { replacementCheck.begin(mc, initial); }
                catch (IOException error) { throw new IllegalStateException("Private replacement check", error); }
                checkStarted = true;
            }
            if (replacementCheck.tick(mc)) return true;
            checkingReplacement = checkStarted = false;
            transition = server.submit(() -> lives.installReplacement());
            return true;
        }
        check(mc.player != null && mc.player.isAlive() && mc.level != null && mc.screen == null && !mc.isPaused()
                && mc.player.getUUID().equals(owner) && mc.getSingleplayerServer() == server, "client");
        if (!transition.isDone()) return true;
        transition.join();
        if (stopping) {
            check(!mc.options.keyUp.isDown() && !mc.options.keyDown.isDown(), "input still held");
            if (++completed == 2) {
                close(mc);
                return false;
            }
            stopping = walking = released = landed = false;
            steps = 0;
            checkingReplacement = respawn;
            transition = server.submit(() -> start(Side.EDC));
            return true;
        }
        Lane current = lane;
        if (current == null || mc.getOverlay() != null) return true;
        if (!walking) {
            var a = mc.level.getEntity(current.shooter);
            var b = mc.level.getEntity(current.enemy);
            if (a == null || b == null || !a.getUUID().equals(current.ally) || !b.getUUID().equals(current.target)
                    || mc.player.position().distanceToSqr(current.start) >= 0.01 || !mc.player.onGround()
                    || (respawn ? -1 : 1) * mc.player.getLookAngle().z < 0.99) return true;
            previous = mc.player.getZ();
            strideTick = 0;
            inputChanges = 0;
            walking = true;
        }
        double dz = mc.player.getZ() - previous;
        if (dz > 0.02) steps++;
        previous = mc.player.getZ();
        if (previous - current.start.z >= 5.5) released = true;
        if (respawn) {
            // Pulsing back keeps the slower approach without double-tapping the sprint input.
            int tick = ++strideTick;
            boolean back = !released && (previous - current.start.z >= 4.5 || tick % 3 == 1);
            check(!mc.options.keyUp.isDown() && !mc.options.keySprint.isDown() && !mc.options.keyShift.isDown(),
                    "unexpected movement keys");
            if (mc.options.keyDown.isDown() != back) {
                mc.options.keyDown.setDown(back);
                BrokenAccord.LOG.info("BA_CLIENT LANE_INPUT side={} match={} change={} clientStep={} back={} offsetMm={} crouch={} sprint={}",
                        completed == 0 ? Side.NATO : Side.EDC, completed + 1, ++inputChanges, tick, back,
                        Math.round((previous - current.start.z - 3) * 1000), mc.player.isCrouching(), mc.player.isSprinting());
            }
        } else mc.options.keyUp.setDown(!released);
        if (released && landed && Math.abs(dz) < 0.001) {
            int measured = steps;
            stopping = true;
            transition = server.submit(() -> finish(measured));
        }
        return true;
    }

    public CompletableFuture<Void> abort(Minecraft mc) {
        close(mc);
        return server.submit(() -> {
            if (battle != null && battle == BrokenAccord.battle) {
                BrokenAccord.LOG.info("BA_CLIENT CROSS ABORT match={} armed={} held={} moving={} rechecks={} shots={} arrows={} hits={}",
                        match, armed, holds, movingHolds, battle.lanes == null ? -1 : battle.lanes.rechecks,
                        battle.weapons.shots, battle.weapons.arrows, battle.hits);
                if (respawn) battle.close("Crossing replacement trial aborted");
                else command("ba stop");
            }
        });
    }

    private void close(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        if (respawn) mc.options.keyDown.setDown(false);
        if (registered) NeoForge.EVENT_BUS.unregister(this);
        registered = false;
    }

    private static void check(boolean valid, String label) {
        if (!valid) throw new IllegalStateException("Player crossing failed at " + label);
    }
}
