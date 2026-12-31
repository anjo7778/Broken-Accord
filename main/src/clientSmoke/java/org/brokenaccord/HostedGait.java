package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.client.RiflemanRenderer;
import org.brokenaccord.locomotion.client.PillagerLocomotion.Outcome;
import static org.brokenaccord.HostedDeployment.check;

/** Single-player side view. Only the private trial stages starting positions and posture flags. */
public final class HostedGait {
    private enum Phase { WALK, SPRINT, CROUCH, FIRE, DEATH, VANILLA }
    private record Shot(Phase phase, int age, UUID uuid, int id, double travel) {}
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean rifles = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final boolean FRESH = "fresh".equals(System.getenv("BA_GAIT_LOADOUT"));
    private final boolean previousGui;
    private volatile Shot shot;
    private volatile Throwable failed;
    private volatile boolean done;

    // Server thread.
    private Battle battle;
    private ServerPlayer player;
    private Soldier subject, ally;
    private Pillager control;
    private int elapsed, dead, discharges, deathEvents;
    private int damageSequence;
    private boolean tracedKill;
    private final java.util.IdentityHashMap<net.minecraft.world.damagesource.DamageSource, Integer> damageSources =
            new java.util.IdentityHashMap<>();
    private boolean returningFire, casualtyVerified, profileVerified;
    private BlockPos point;
    private Vec3 from;

    // Render thread.
    private static final class Counts {
        int applied, restored, changed, sprint, crouch, vanilla, frames, bad, draws;
        int pre, post, canceled, present, movingApplied;
        int beforeSetup, afterSetup, bypassed, armChanges;
        final EnumMap<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
        float sink;
        double travel;
        long first, last;
    }
    private final EnumMap<Phase, Counts> counts = new EnumMap<>(Phase.class);
    private float[] before, arms;
    private Counts active;
    private Shot frame;
    private final java.util.ArrayDeque<CompletableFuture<Void>> writes = new java.util.ArrayDeque<>();
    private int sequence;
    private boolean reported;

    public static boolean expectsRagdoll(boolean armed) {
        String loadout = System.getenv("BA_GAIT_LOADOUT");
        check(armed ? "mods".equals(loadout) || "rifle".equals(loadout) || FRESH : "standalone".equals(loadout),
                "gait loadout selector");
        return "mods".equals(loadout) || FRESH;
    }

    private static Properties config(Path file) throws IOException {
        var result = new Properties();
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 262144) {
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { result.load(input); }
        }
        return result;
    }

    // File evidence alone cannot establish which route rendered the actor.
    private static boolean observeConfig(String phase) throws IOException {
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        var dir = FMLPaths.CONFIGDIR.get().toRealPath();
        check(dir.equals(home.resolve("config")) && home.getFileName().toString().startsWith("ba-client-isolated-")
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath()), "gait config home");
        var gore = config(dir.resolve("activeragdoll-gore.properties"));
        var actors = config(dir.resolve("activeragdoll.properties"));
        var setting = gore.getProperty("compat.freshAnimations", "").strip().toLowerCase(java.util.Locale.ROOT);
        String stored = switch (setting) {
            case "always", "auto", "off" -> setting;
            case "" -> "missing";
            default -> "unknown";
        };
        boolean enabled = Boolean.parseBoolean(actors.getProperty("voxelMobs.enabled", "").strip());
        boolean physics = Boolean.parseBoolean(actors.getProperty("voxelMobs.physics", "").strip());
        boolean pillager = Arrays.stream(actors.getProperty("voxelMobs.types", "").split("[,;\\s]+"))
                .anyMatch(type -> type.equals("minecraft:pillager") || type.equals("pillager"));
        BrokenAccord.LOG.info("BA_CLIENT GAIT CONFIG phase={} variant=fresh stored={} enabled={} physics={} pillager={}",
                phase, stored, enabled, physics, pillager);
        return stored.equals("always") && enabled && physics && pillager;
    }

    public HostedGait(Minecraft mc) {
        server = mc.getSingleplayerServer();
        check(server != null && mc.player != null && SoldierRoster.ENABLED
                && Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("BA_GAIT"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("GITHUB_ACTIONS")),
                "private gait client");
        owner = mc.player.getUUID();
        previousGui = mc.options.hideGui;
        mc.options.hideGui = true;
        for (var phase : Phase.values()) counts.put(phase, new Counts());
        RiflemanRenderer.observe(armObserver);
        NeoForge.EVENT_BUS.register(this);
    }

    private void command(String line) throws Exception {
        check(server.getCommands().getDispatcher().execute(line, player.createCommandSourceStack()
                .withSuppressedOutput()) == 1, "gait command");
    }

    // The pinned mod documents standard health as "locational". Accept only a real
    // command in this disposable world. A successful command alone proves no damage ownership.
    private void standardPillagerHealth() throws Exception {
        var dispatcher = server.getCommands().getDispatcher();
        var source = player.createCommandSourceStack().withSuppressedOutput();
        for (String type : java.util.List.of("minecraft:pillager", "pillager")) {
            var parsed = dispatcher.parse("ragdoll health " + type + " locational", source);
            if (parsed.getReader().canRead() || parsed.getContext().getCommand() == null) {
                BrokenAccord.LOG.info("BA_CLIENT GAIT HEALTH type={} parsed=false", type);
                continue;
            }
            try {
                int result = dispatcher.execute(parsed);
                BrokenAccord.LOG.info("BA_CLIENT GAIT HEALTH type={} mode=locational result={}", type, result);
                if (result > 0) return;
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException rejected) {
                BrokenAccord.LOG.info("BA_CLIENT GAIT HEALTH type={} rejected=true", type);
            }
        }
        check(false, "gait pillager health command unavailable");
    }

    private void start() throws Exception {
        player = server.getPlayerList().getPlayer(owner);
        check(server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && player != null && player.level() == server.overworld() && !player.isCreative() && !player.isSpectator()
                && server.isSingleplayerOwner(player.getGameProfile()) && BrokenAccord.battle == null
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName()), "gait demo");
        profileVerified = !FRESH || observeConfig("start");
        if (FRESH) {
            check(profileVerified && rifles, "gait isolated settings");
            standardPillagerHealth();
        }
        command("ba sector 3");
        command("ba start 1 30 120");
        battle = BrokenAccord.battle;
        check(battle != null && battle.squads == null && battle.lanes == null && battle.team(player) == null
                && battle.weapons.available() == rifles && battle.weapons.ragdoll == expectsRagdoll(rifles), "gait loadout");
        var forward = battle.front().forward();
        var across = forward.getClockWise();
        point = battle.front().center().relative(across, -1);
        var camera = Vec3.atBottomCenterOf(point.relative(forward, 10).relative(across, -8));
        player.teleportTo(battle.level, camera.x, camera.y, camera.z, across.toYRot(), 5);
    }

    private void place(Pillager actor, int offset) {
        var forward = battle.front().forward();
        var pos = Vec3.atBottomCenterOf(point.relative(forward, offset));
        actor.getNavigation().stop();
        actor.setDeltaMovement(Vec3.ZERO);
        actor.moveTo(pos.x, pos.y, pos.z, forward.getOpposite().toYRot(), 0);
    }

    // Observe the original hits even if another listener causes a nested, unattributed death.
    // A preceding hit must never substitute for the actual killer.
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public void incoming(LivingIncomingDamageEvent event) {
        if (!server.isSameThread() || event.getEntity() != subject) return;
        var source = event.getSource();
        damage("incoming", source, event.getAmount(), event.isCanceled());
        if (!tracedKill && "genericKill".equals(source.getMsgId())) {
            tracedKill = true;
            // Only class and method identifiers around the first kill. Never dump frames,
            // arguments, paths or messages from the integrated server.
            var names = StackWalker.getInstance().walk(frames -> frames.limit(64)
                    .skip(1)
                    .map(f -> identifier(f.getClassName()) + "#" + identifier(f.getMethodName()))
                    .toList());
            int kill = -1;
            for (int i = 0; i < names.size(); i++) {
                if (names.get(i).endsWith("#kill")) { kill = i; break; }
            }
            int first = Math.max(0, kill);
            if (kill < 0) {
                while (first < names.size() && (names.get(first).startsWith("net.neoforged.")
                        || names.get(first).startsWith("jdk.") || names.get(first).startsWith("java."))) first++;
            }
            String caller = kill >= 0 && kill + 1 < names.size() ? names.get(kill + 1) : "unknown";
            String context = String.join(",", names.subList(first, Math.min(names.size(), first + 5)));
            BrokenAccord.LOG.info("BA_CLIENT GAIT CALLER tick={} age={} subject={} source={} seq={} caller={} context={}",
                    server.getTickCount(), elapsed, subject.getUUID(), damageSources.get(source), damageSequence,
                    caller, context.isEmpty() ? "unknown" : context);
        }
    }

    private static String identifier(String name) {
        String value = name.replaceAll("[^A-Za-z0-9_.$]", "_");
        return value.substring(Math.max(0, value.length() - 96));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void applied(LivingDamageEvent.Post event) {
        if (server.isSameThread() && event.getEntity() == subject)
            damage("post", event.getSource(), event.getNewDamage(), false);
    }

    private void damage(String stage, net.minecraft.world.damagesource.DamageSource source, float amount, boolean canceled) {
        var direct = source.getDirectEntity();
        var projectile = direct instanceof net.minecraft.world.entity.projectile.Projectile p ? p : null;
        var owner = projectile == null ? null : projectile.getOwner();
        int serial = damageSources.computeIfAbsent(source, ignored -> damageSources.size() + 1);
        BrokenAccord.LOG.info("BA_CLIENT GAIT DAMAGE seq={} stage={} tick={} age={} subject={} source={} type={} attacker={} direct={} directId={} projectile={} owner={} owned={} amount={} health={} canceled={}",
                ++damageSequence, stage, server.getTickCount(), elapsed, subject.getUUID(), serial, source.getMsgId(),
                actor(source.getEntity()), direct == null ? "none" : direct.getClass().getSimpleName(),
                direct == null ? -1 : direct.getId(), projectile == null ? -1 : projectile.getId(), actor(owner),
                owner != null && owner == ally, amount, subject.getHealth(), canceled);
    }

    private String actor(net.minecraft.world.entity.Entity entity) {
        if (entity == null) return "none";
        if (entity == ally || entity == subject) return entity.getUUID().toString();
        return "other";
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void casualty(LivingDeathEvent event) {
        if (!server.isSameThread() || event.getEntity() != subject) return;
        var source = event.getSource();
        damage("death", source, 0, event.isCanceled());
        var direct = source.getDirectEntity();
        boolean owned = direct instanceof net.minecraft.world.entity.projectile.Projectile p && p.getOwner() == ally;
        BrokenAccord.LOG.info("BA_CLIENT GAIT SOURCE count={} age={} type={} attacker={} direct={} projectileOwner={} canceled={}",
                ++deathEvents, elapsed, source.getMsgId(), source.getEntity() == ally,
                direct == null ? "none" : direct.getClass().getSimpleName(), owned, event.isCanceled());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void serverTick(ServerTickEvent.Post event) {
        if (event.getServer() != server || failed != null || done) return;
        try {
            if (battle == null) {
                start();
                return;
            }
            check(!battle.closed && BrokenAccord.battle == battle && player.isAlive()
                    && battle.weapons.fallbacks == 0 && battle.targeting.failures == 0, "gait round");
            if (battle.spawns == 0) return;
            if (subject == null) {
                var soldiers = battle.level.getEntitiesOfClass(Soldier.class, new AABB(point).inflate(32),
                        bot -> bot.battle == battle && bot.isAlive());
                check(soldiers.size() == 2 && battle.ordersIssued == 2, "gait spawns");
                for (var bot : soldiers) {
                    check(bot.rifle == rifles && !bot.isNoAi(), "gait soldier");
                    bot.cooldown = Integer.MAX_VALUE;
                    if (bot.side == Side.EDC) subject = bot; else ally = bot;
                }
                place(ally, -32);
                BrokenAccord.LOG.info("BA_CLIENT GAIT START mods={} uuid={} id={} ally={} side=EDC ragdoll={}",
                        ModList.get().isLoaded("tacz"), subject.getUUID(), subject.getId(), ally.getUUID(),
                        ModList.get().isLoaded("activeragdoll"));
            }
            ally.getNavigation().stop();
            check(ally.isAlive() && battle.spawns == 2, "gait identities");
            int age = elapsed++;
            if (age < 180) {
                Phase phase = Phase.values()[age / 60];
                int t = age % 60;
                if (t == 0) {
                    place(subject, 17);
                    from = subject.position();
                }
                boolean sprint = phase == Phase.SPRINT;
                if (subject.isSprinting() != sprint) subject.setSprinting(sprint);
                subject.setShiftKeyDown(phase == Phase.CROUCH);
                subject.setPose(phase == Phase.CROUCH ? Pose.CROUCHING : Pose.STANDING);
                double travel = from.distanceTo(subject.position());
                shot = new Shot(phase, t, subject.getUUID(), subject.getId(), travel);
                if (t == 59) {
                    BrokenAccord.LOG.info("BA_CLIENT GAIT TRAVEL phase={} blocks={} orders={} shots={} arrows={}",
                            phase, travel, battle.ordersIssued, battle.weapons.shots, battle.weapons.arrows);
                    check(travel > 3 && battle.weapons.shots + battle.weapons.arrows == 0, "gait travel");
                }
                return;
            }
            if (age == 180) {
                // Allow one EDC shot, then resume normal NATO fire. No damage injection.
                subject.setSprinting(false);
                subject.setShiftKeyDown(false);
                subject.setPose(Pose.STANDING);
                place(subject, 10);
                place(ally, rifles ? -5 : 5);
                subject.cooldown = 0;
            }
            int fired = battle.weapons.shots + battle.weapons.arrows;
            if (fired != discharges || dead == 0 && !subject.isAlive()) {
                discharges = fired;
                BrokenAccord.LOG.info("BA_CLIENT GAIT EXCHANGE age={} fired={} range={} natoHealth={} edcHealth={} hits={}",
                        age, fired, ally.distanceTo(subject), ally.getHealth(), subject.getHealth(), battle.hits);
            }
            if (subject.isAlive()) {
                subject.getNavigation().stop();
                if (!returningFire && battle.weapons.shots + battle.weapons.arrows == 1) {
                    subject.cooldown = Integer.MAX_VALUE;
                    ally.cooldown = 0;
                    returningFire = true;
                    BrokenAccord.LOG.info("BA_CLIENT GAIT OUTGOING age={} shots={} arrows={}", age,
                            battle.weapons.shots, battle.weapons.arrows);
                }
                check(age < 1100, "gait casualty timeout");
                shot = new Shot(Phase.FIRE, age - 180, subject.getUUID(), subject.getId(), 0);
                return;
            }
            if (++dead <= 60) {
                shot = new Shot(Phase.DEATH, dead, subject.getUUID(), subject.getId(), 0);
                return;
            }
            if (control == null) {
                BrokenAccord.LOG.info("BA_CLIENT GAIT CASUALTY returning={} kills={} deaths={} hits={} removed={} events={} remainingHealth={}",
                        returningFire, battle.natoKills, battle.deaths, battle.hits, subject.isRemoved(), deathEvents,
                        subject.getHealth());
                // Preserve the original tick-61 gate and collect the control and teardown evidence even on a mismatch.
                casualtyVerified = returningFire && battle.natoKills == 1 && battle.deaths == 1
                        && battle.hits > 0 && subject.isRemoved();
                control = new Pillager(EntityType.PILLAGER, battle.level);
                control.setCustomName(Component.literal("EDC"));
                control.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.GOLDEN_HELMET));
                control.setNoAi(true);
                place(control, 10);
                boolean added = battle.level.addFreshEntity(control);
                BrokenAccord.LOG.info("BA_CLIENT GAIT CONTROL added={} uuid={} id={}", added, control.getUUID(), control.getId());
                check(added, "gait control");
            }
            shot = new Shot(Phase.VANILLA, dead - 60, control.getUUID(), control.getId(), 0);
            if (dead >= 110) {
                control.discard();
                command("ba stop");
                var row = BrokenAccord.lastRound(battle.level).orElseThrow();
                check(row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && row.playerDeaths() == 0
                        && (rifles ? row.rifleShots() > 0 : row.arrowsFired() > 0), "gait teardown");
                command("ba reset");
                check(BrokenAccord.battle == null && BrokenAccord.lastRound(battle.level).isEmpty(), "gait reset");
                BrokenAccord.LOG.info("BA_CLIENT GAIT STOP shots={} arrows={} kills={} control={} cleaned=true",
                        row.rifleShots(), row.arrowsFired(), battle.natoKills, control.getUUID());
                if (FRESH) profileVerified &= observeConfig("stop");
                done = true;
            }
        } catch (Exception | LinkageError error) {
            int line = Arrays.stream(error.getStackTrace()).filter(f -> HostedGait.class.getName().equals(f.getClassName()))
                    .mapToInt(StackTraceElement::getLineNumber).findFirst().orElse(-1);
            BrokenAccord.LOG.info("BA_CLIENT GAIT ABORT elapsed={} dead={} type={} shots={} arrows={} hits={} line={}",
                    elapsed, dead, error.getClass().getSimpleName(), battle == null ? 0 : battle.weapons.shots,
                    battle == null ? 0 : battle.weapons.arrows, battle == null ? 0 : battle.hits, line);
            failed = error;
        }
    }

    private static float[] pair(ModelPart root, String name) {
        var l = root.getChild("left_" + name);
        var r = root.getChild("right_" + name);
        return new float[] {l.xRot, l.yRot, l.zRot, r.xRot, r.yRot, r.zRot};
    }

    private static float[] pose(ModelPart root) {
        var parts = Arrays.copyOf(pair(root, "leg"), 11);
        parts[6] = root.getChild("head").y;
        parts[7] = root.getChild("body").y;
        parts[8] = root.getChild("arms").y;
        parts[9] = root.getChild("left_arm").y;
        parts[10] = root.getChild("right_arm").y;
        return parts;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void pre(RenderLivingEvent.Pre<?, ?> event) {
        Shot s = frame;
        if (s == null || s.id != event.getEntity().getId() || !s.uuid.equals(event.getEntity().getUUID())) return;
        var c = counts.get(s.phase);
        if (++c.pre == 1) BrokenAccord.LOG.info("BA_CLIENT GAIT RENDER phase={} uuid={} renderer={}",
                s.phase, s.uuid, event.getRenderer().getClass().getSimpleName());
        if (event.isCanceled()) c.canceled++;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(RenderLivingEvent.Post<?, ?> event) {
        Shot s = frame;
        if (s != null && s.id == event.getEntity().getId() && s.uuid.equals(event.getEntity().getUUID()))
            counts.get(s.phase).post++;
    }

    // Only the TaCZ-only comparison alternates adjacent FIRE draws. All other phases retain
    // their original behavior and casualty gate, including during renderer bypass.
    private final boolean compareFire = "rifle".equals(System.getenv("BA_GAIT_LOADOUT"));
    private boolean fireControl;
    private int fireBefore, fireAfter, fireHands, sampledOn, sampledOff;
    private int validHolds, returnedHolds;
    private HostedRifleHold hold;
    private float[] anchor;
    private Outcome fireOutcome;

    private boolean fireSubject(Pillager actor) {
        return compareFire && frame != null && frame.phase == Phase.FIRE && frame.age >= 8
                && counts.get(Phase.FIRE).frames < 4 && actor.getId() == frame.id && actor.getUUID().equals(frame.uuid);
    }

    private static float[] orientation(com.mojang.blaze3d.vertex.PoseStack poses) {
        var m = poses.last().pose();
        return new float[] {m.m00(), m.m01(), m.m02(), m.m10(), m.m11(), m.m12(), m.m20(), m.m21(), m.m22()};
    }

    private static float[] armBasis(Pillager actor, ModelPart root) {
        var local = new com.mojang.blaze3d.vertex.PoseStack();
        root.getChild(actor.getMainArm() == net.minecraft.world.entity.HumanoidArm.LEFT ? "left_arm" : "right_arm")
                .translateAndRotate(local);
        return orientation(local);
    }

    private static String vector(float[] values) {
        return Arrays.toString(values).replace(" ", "");
    }

    private void fireSample(Pillager actor, ModelPart root, RiflemanRenderer.Stage stage, Outcome result) {
        float[] local = armBasis(actor, root);
        if (stage == RiflemanRenderer.Stage.BEFORE) {
            fireBefore++;
            anchor = local;
        } else {
            fireAfter++;
            fireOutcome = result;
            if (!Arrays.equals(anchor, local)) counts.get(Phase.FIRE).bad++;
        }
        BrokenAccord.LOG.info("BA_CLIENT AIM stage={} control={} seq={} uuid={} age={} tick={} hand={} item={} pose={} rotations={} localBasis={} outcome={}",
                stage, fireControl, 1000 + sequence, frame.uuid, frame.age, actor.tickCount, actor.getMainArm(),
                actor.getMainHandItem().getItem(), actor.getArmPose(), vector(pair(root, "arm")), vector(local), result);
    }

    private final RiflemanRenderer.Probe armObserver = new RiflemanRenderer.Probe() {
        @Override public void sample(Pillager actor, ModelPart root, RiflemanRenderer.Stage stage, Outcome outcome,
                                     boolean reduced) {
            if (stage == RiflemanRenderer.Stage.RESTORED && hold != null) {
                // Validate gait against the post-hold pivots before returning the arms to vanilla.
                try {
                    HostedGait.this.sample(actor, root, stage, outcome, reduced);
                } finally {
                    var current = hold;
                    hold = null;
                    if (current.restore()) returnedHolds++;
                    else counts.get(Phase.FIRE).bad++;
                }
                return;
            }
            if (fireSubject(actor) && stage == RiflemanRenderer.Stage.BEFORE) {
                if (hold != null) {
                    hold.restore();
                    counts.get(Phase.FIRE).bad++;
                }
                hold = new HostedRifleHold(actor, root, 1000 + sequence, fireControl);
                if (hold.apply()) validHolds++;
                else counts.get(Phase.FIRE).bad++;
            }
            if (fireSubject(actor) && (stage == RiflemanRenderer.Stage.BEFORE || stage == RiflemanRenderer.Stage.AFTER))
                fireSample(actor, root, stage, outcome);
            HostedGait.this.sample(actor, root, stage, outcome, reduced);
        }

        // The control skips only the TaCZ call. Gait stays on for both.
        @Override public boolean vanillaControl(Pillager actor) { return false; }

        @Override public void hand(Pillager actor, net.minecraft.world.entity.HumanoidArm arm,
                                   com.mojang.blaze3d.vertex.PoseStack poses) {
            if (!fireSubject(actor) || arm != actor.getMainArm() || actor.getMainHandItem().isEmpty()) return;
            float[] transform = orientation(poses);
            for (float n : transform) if (!Float.isFinite(n)) counts.get(Phase.FIRE).bad++;
            fireHands++;
            BrokenAccord.LOG.info("BA_CLIENT AIM stage=HAND control={} seq={} uuid={} age={} hand={} drawBasis={}",
                    fireControl, 1000 + sequence, frame.uuid, frame.age, arm, vector(transform));
        }
    };

    private void sample(Pillager actor, ModelPart root, RiflemanRenderer.Stage stage, Outcome result, boolean reduced) {
        Shot s = frame;
        if (s == null || actor.getId() != s.id || !actor.getUUID().equals(s.uuid)) return;
        Counts c = counts.get(s.phase);
        switch (stage) {
            case VANILLA -> {
                c.vanilla++;
                if (s.phase == Phase.VANILLA && (result != Outcome.NOT_SOLDIER || root.getChild("body").y != 0))
                    c.bad++;
            }
            case BEFORE -> {
                c.beforeSetup++;
                active = c;
                before = pose(root);
                arms = pair(root, "arm");
            }
            case AFTER -> {
                c.afterSetup++;
                c.outcomes.merge(result, 1, Integer::sum);
                boolean armChange = active == c && !Arrays.equals(arms, pair(root, "arm"));
                if (armChange) c.armChanges++;
                if (active != c || before == null || armChange) {
                    c.bad++;
                    return;
                }
                if (result != Outcome.APPLIED) return;
                c.applied++;
                if (s.age >= 12 && s.age <= 46
                        && Math.hypot(actor.getX() - actor.xOld, actor.getZ() - actor.zOld) > 0.01) c.movingApplied++;
                if (actor.isDeadOrDying() || s.phase == Phase.VANILLA) c.bad++;
                if (actor.isSprinting()) c.sprint++;
                if (actor.isCrouching()) c.crouch++;
                float[] next = pose(root);
                if (Math.abs(next[0] - before[0]) > 0.01 || Math.abs(next[3] - before[3]) > 0.01) c.changed++;
                c.sink = Math.max(c.sink, next[7] - before[7]);
                if (c.applied == 1 || c.applied % 15 == 0)
                    BrokenAccord.LOG.info("BA_CLIENT GAIT POSE phase={} age={} uuid={} tick={} item={} left={} right={} sink={} reduced={} sprint={} crouch={}",
                            s.phase, s.age, s.uuid, actor.tickCount, actor.getMainHandItem().getItem(),
                            next[0], next[3], next[7] - before[7], reduced, actor.isSprinting(), actor.isCrouching());
            }
            case RESTORED -> {
                c.draws++;
                if (result == null) {
                    // A wrapped draw returned without invoking StrideModel.setupAnim. Cause unknown.
                    if (++c.bypassed == 1)
                        BrokenAccord.LOG.info("BA_CLIENT GAIT BYPASS phase={} age={} uuid={} item={} pose={} sprint={} crouch={} pre={} post={} canceled={}",
                                s.phase, s.age, s.uuid, actor.getMainHandItem().getItem(), actor.getPose(),
                                actor.isSprinting(), actor.isCrouching(), c.pre, c.post, c.canceled);
                    return;
                }
                if (active != c || !Arrays.equals(before, pose(root))) c.bad++;
                else if (result == Outcome.APPLIED) c.restored++;
                active = null;
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void capture(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            frame = shot;
            fireControl = (counts.get(Phase.FIRE).frames & 1) == 1;
            fireBefore = fireAfter = fireHands = validHolds = returnedHolds = 0;
            fireOutcome = null;
            anchor = null;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || failed != null || done) return;
        Shot s = frame;
        if (s == null) return;
        var c = counts.get(s.phase);
        boolean moving = s.phase == Phase.WALK || s.phase == Phase.SPRINT || s.phase == Phase.CROUCH;
        if (moving ? s.age < 12 || s.age > 46 || c.frames >= 65 : s.phase == Phase.VANILLA ? s.age < 10 || c.frames >= 3
                : s.phase == Phase.DEATH ? s.age < 1 + c.frames * 8 : s.age < 8 || c.frames >= 4) return;
        var mc = Minecraft.getInstance();
        String name = "gait-" + (1000 + sequence++) + "-" + s.phase + "-" + s.age;
        try {
            if (writes.size() >= 4) writes.removeFirst().join();
            var image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
            writes.addLast(CompletableFuture.runAsync(() -> {
                try (image) {
                    image.writeToFile(Path.of(System.getenv("BA_CLIENT_HOME"), "frames", name + ".png"));
                } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            }));
            c.travel = Math.max(c.travel, s.travel);
            long time = System.nanoTime();
            if (c.frames++ == 0) c.first = time;
            c.last = time;
            var entity = mc.level.getEntity(s.id);
            boolean same = entity instanceof Pillager && s.uuid.equals(entity.getUUID());
            if (same) c.present++;
            if (compareFire && s.phase == Phase.FIRE) {
                boolean paired = same && fireBefore > 0 && fireBefore == fireAfter && fireHands > 0
                        && validHolds == fireBefore && returnedHolds == fireBefore && hold == null
                        && fireOutcome == Outcome.APPLIED;
                if (paired) {
                    if (fireControl) sampledOff++;
                    else sampledOn++;
                }
                BrokenAccord.LOG.info("BA_CLIENT AIM file={} uuid={} age={} control={} before={} after={} hands={} paired={}",
                        name, s.uuid, s.age, fireControl, fireBefore, fireAfter, fireHands, paired);
            }
            BrokenAccord.LOG.info("BA_CLIENT GAIT FRAME file={} uuid={} same={} travel={} draws={} applied={} restored={} sprint={} crouch={} vanilla={} elapsedMs={}",
                    name, s.uuid, same, s.travel, c.draws, c.applied, c.restored, c.sprint, c.crouch,
                    c.vanilla, (time - c.first) / 1000000);
        } catch (Exception error) { failed = error; }
    }

    private void detach(Minecraft mc) {
        for (var write : writes) write.handle((unused, error) -> null).join();
        RiflemanRenderer.observe(null);
        mc.options.hideGui = previousGui;
        NeoForge.EVENT_BUS.unregister(this);
    }

    private void callbacks() {
        if (reported) return;
        reported = true;
        for (var phase : Phase.values()) {
            var c = counts.get(phase);
            BrokenAccord.LOG.info("BA_CLIENT GAIT CALLBACKS phase={} pre={} post={} canceled={} draws={} bypassed={} before={} after={} armChanges={} applied={} restored={} notSoldier={} vanillaState={} unsupported={} bad={}",
                    phase, c.pre, c.post, c.canceled, c.draws, c.bypassed, c.beforeSetup, c.afterSetup,
                    c.armChanges, c.applied, c.restored, c.outcomes.getOrDefault(Outcome.NOT_SOLDIER, 0),
                    c.outcomes.getOrDefault(Outcome.VANILLA_STATE, 0), c.outcomes.getOrDefault(Outcome.UNSUPPORTED_MODEL, 0),
                    c.bad);
        }
    }

    public boolean finished(Minecraft mc) {
        if (failed != null) throw new IllegalStateException("Gait scene", failed);
        if (!done) return false;
        callbacks();
        for (var write : writes) write.join();
        boolean valid = true;
        for (var phase : Phase.values()) {
            var c = counts.get(phase);
            BrokenAccord.LOG.info("BA_CLIENT GAIT RESULT phase={} frames={} spanMs={} travel={} draws={} applied={} restored={} changed={} sink={} sprint={} crouch={} vanilla={} bad={}",
                    phase, c.frames, (c.last - c.first) / 1000000, c.travel, c.draws, c.applied, c.restored,
                    c.changed, c.sink, c.sprint, c.crouch, c.vanilla, c.bad);
            BrokenAccord.LOG.info("BA_CLIENT GAIT TRACE phase={} pre={} post={} canceled={} present={} movingApplied={}",
                    phase, c.pre, c.post, c.canceled, c.present, c.movingApplied);
            valid &= c.bad == 0 && c.applied == c.restored && c.frames > 0;
            if (phase.ordinal() <= Phase.CROUCH.ordinal()) {
                valid &= c.travel > 2 && c.frames >= 6 && c.present >= 6 && c.movingApplied >= 3
                        && c.applied >= 6 && c.changed >= 3 && c.pre >= 6 && c.post >= 6;
                if (phase == Phase.SPRINT) valid &= c.sprint >= 3;
                if (phase == Phase.CROUCH) valid &= c.crouch >= 3 && c.sink > 2;
            }
            if (phase == Phase.VANILLA) valid &= c.vanilla > 0 && c.applied == 0;
        }
        check(profileVerified, "gait animation settings and ragdoll capability");
        check(casualtyVerified, "gait casualty");
        check(valid, "pose, identity or restore evidence");
        if (compareFire) {
            BrokenAccord.LOG.info("BA_CLIENT AIM summary on={} off={} visual=REVIEW_REQUIRED", sampledOn, sampledOff);
            check(sampledOn == 2 && sampledOff == 2, "missing paired FIRE draws or held-item hand callbacks");
        }
        detach(mc);
        return true;
    }

    public CompletableFuture<Void> abort(Minecraft mc) {
        callbacks();
        detach(mc);
        return server.submit(() -> {
            if (control != null) control.discard();
            if (battle != null && battle == BrokenAccord.battle && !battle.closed) battle.close("Gait trial aborted");
        });
    }
}
