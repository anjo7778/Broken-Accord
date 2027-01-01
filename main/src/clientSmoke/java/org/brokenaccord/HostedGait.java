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
    private enum Phase { NATO, REDUCED, WALK, SPRINT, CROUCH, FIRE, DEATH, VANILLA }
    private record Shot(Phase phase, int age, UUID uuid, int id, double travel, int fired,
                        int serverTick, Vec3 position) {}

    // Snapshot one server observation with the frame identity. Never read a live server actor on the renderer.
    private Shot observe(Phase phase, int age, Pillager actor, double travel, int fired) {
        return new Shot(phase, age, actor.getUUID(), actor.getId(), travel, fired,
                server.getTickCount(), actor.position());
    }

    private static final boolean PROVIDER = "ragdollified".equals(System.getenv("BA_GAIT_LOADOUT"));
    private static final boolean REVERSE = PROVIDER && "NATO".equals(System.getenv("BA_GAIT_SUBJECT"));
    private static final Side SUBJECT = REVERSE ? Side.NATO : Side.EDC;
    private static final Side OPPONENT = REVERSE ? Side.EDC : Side.NATO;

    // Keep the historical NATO filename for the first walk. RIFLE_VIEW.side names the actual actor.
    private static String phaseSide(Phase phase) {
        return switch (phase) {
            case NATO, REDUCED -> OPPONENT.name();
            case VANILLA -> "NONE";
            default -> SUBJECT.name();
        };
    }
    private boolean ownedDeath;
    private long sceneMatch;
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean rifles = Boolean.getBoolean("brokenaccord.expectCompat");
    private static final boolean FRESH = "fresh".equals(System.getenv("BA_GAIT_LOADOUT"));
    private final boolean previousGui;
    private HostedGaitPlayer playerView;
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
        int paired, armed, unrelated;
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

    static boolean traumaField() {
        return Boolean.getBoolean("brokenaccord.traumaField");
    }

    public static boolean expectsRagdoll(boolean armed) {
        String loadout = System.getenv("BA_GAIT_LOADOUT");
        var mods = ModList.get();
        boolean trauma = traumaField();
        if (trauma) {
            String variant = System.getenv("BA_TRAUMA_CASE");
            String viewer = System.getenv("BA_PROVIDER_VIEWER");
            check(PROVIDER && ("on".equals(variant) || "off".equals(variant))
                    && ("NATO".equals(viewer) || "EDC".equals(viewer)) && !SUBJECT.name().equals(viewer)
                    && "true".equals(System.getenv("BA_TRAUMA_TRACE"))
                    && "true".equals(System.getenv("BA_RAGDOLLIFIED")), "trauma first-person profile");
        }
        if (PROVIDER) {
            check(armed && SUBJECT.name().equals(System.getenv("BA_GAIT_SUBJECT"))
                    && mods.isLoaded("tacz") && mods.isLoaded("ragdollified")
                    && !mods.isLoaded("activeragdoll") && mods.isLoaded("brokenaccord_trauma") == trauma
                    && !mods.isLoaded("brokenaccord_performance"), "gait provider isolation");
            return false; // The legacy menu flag reports Gore Ragdoll only.
        }
        check(!mods.isLoaded("ragdollified"), "another provider in gait control");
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

    private final RifleAudit audit = new RifleAudit();

    /** Per-frame evidence only. The adapter gets neither input nor a pose from this observer. */
    private final class RifleAudit implements RiflemanRenderer.Probe {
        private final String[] names = {"right_arm", "left_arm", "body", "head"};
        private final boolean initialReduced = org.brokenaccord.client.ui.BattleUi.reducedMotion();
        private java.lang.reflect.Field preference;
        private java.lang.reflect.Method progress, gun, gunId;
        private float[] original, draw;
        private int phase, complete, vanilla, skipped;
        private String item;
        private float aiming;
        private boolean held, reduced;
        private long render;
        private int handCalls, handStep, actorAge;
        private float[] atHand, basis;
        private String posture;
        private record Attachment(int step, int tick, String pose, boolean held, String arms, String matrix, String callers) {}
        private final Attachment[] attachments = new Attachment[2];
        private int livingPre, livingPost, canceledPre;

        private boolean transition(Shot s) {
            return s.phase == Phase.FIRE && s.age <= 30 || s.phase == Phase.CROUCH && s.age >= 55;
        }

        // Class and method identifiers only, above the real attachment call. No paths or frame text.
        private String attachmentCallers() {
            return StackWalker.getInstance().walk(stream -> {
                var context = stream.limit(24)
                        .dropWhile(f -> !f.getClassName().equals(RiflemanRenderer.class.getName() + "$StrideModel")
                                || !f.getMethodName().equals("translateToHand"))
                        .skip(1).limit(6)
                        .map(f -> identifier(f.getClassName()) + "#" + identifier(f.getMethodName()))
                        .toList();
                return context.isEmpty() ? "unknown" : String.join(",", context);
            });
        }


        void prepare() throws ReflectiveOperationException {
            preference = Class.forName("org.brokenaccord.client.ui.BattleOptions").getDeclaredField("reducedMotion");
            preference.setAccessible(true);
            if (rifles) {
                var api = Class.forName("com.tacz.guns.api.item.IGun");
                gun = api.getMethod("getIGunOrNull", ItemStack.class);
                gunId = api.getMethod("getGunId", ItemStack.class);
                progress = Class.forName("com.tacz.guns.api.entity.IGunOperator").getMethod("getSynAimingProgress");
            }
        }

        void preference(boolean next) {
            if (org.brokenaccord.client.ui.BattleUi.reducedMotion() == next) return;
            try {
                preference.setBoolean(null, next);
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException("gait preference", failure);
            }
            check(org.brokenaccord.client.ui.BattleUi.reducedMotion() == next, "gait presentation state");
        }

        void begin() {
            if (phase != 0) failed = new IllegalStateException("incomplete preceding weapon draw");
            render++;
            complete = vanilla = skipped = 0;
            held = false;
            handCalls = 0;
            Arrays.fill(attachments, null);
            livingPre = livingPost = canceledPre = 0;
            handStep = actorAge = -1;
            atHand = basis = null;
            posture = "unobserved";
            original = draw = null;
            item = "unobserved";
            aiming = -1;
            reduced = frame != null && frame.phase == Phase.REDUCED;
            preference(frame == null ? initialReduced : reduced);
        }

        private boolean tracks(Pillager actor) {
            return frame != null && frame.id == actor.getId() && frame.uuid.equals(actor.getUUID());
        }

        private float[] snapshot(ModelPart root) {
            float[] values = new float[44];
            int i = 0;
            for (String name : names) {
                var p = root.getChild(name);
                for (float v : new float[] {p.x, p.y, p.z, p.xRot, p.yRot, p.zRot,
                        p.xScale, p.yScale, p.zScale, p.visible ? 1 : 0, p.skipDraw ? 1 : 0}) {
                    if (!Float.isFinite(v)) counts.get(frame.phase).bad++;
                    values[i++] = v;
                }
            }
            return values;
        }

        private void equipment(Pillager actor, boolean ownedDraw) {
            var stack = actor.getMainHandItem();
            item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            if (!rifles || frame.phase == Phase.VANILLA) return;
            try {
                Object equipped = gun.invoke(null, stack);
                if (equipped != null) item = gunId.invoke(equipped, stack).toString();
                if (!ownedDraw) return;
                aiming = (float) progress.invoke(actor);
                if (!Float.isFinite(aiming) || aiming < 0 || aiming > 1) counts.get(frame.phase).bad++;
            } catch (ReflectiveOperationException | RuntimeException failure) {
                failed = failure;
            }
        }

        private void step(int expected) {
            if (phase != expected) counts.get(frame.phase).bad++;
            phase = (expected + 1) % 6;
        }

        // Sample the genuine vanilla right-hand attachment after super.translateToHand.
        // Neither the eventual gun-model transform nor a ballistic direction is implied.
        @Override public void hand(Pillager actor, ModelPart root, org.joml.Matrix4fc transform) {
            if (!tracks(actor)) return;
            handCalls++;
            if (handCalls > attachments.length) {
                if (transition(frame)) counts.get(frame.phase).bad++;
                return;
            }
            float[] parts = snapshot(root);
            float[] transformCopy = transform.get(new float[16]);
            for (float v : transformCopy) if (!Float.isFinite(v)) counts.get(frame.phase).bad++;
            if (transition(frame)) attachments[handCalls - 1] = new Attachment(phase, actor.tickCount,
                    actor.getPose().name(), held, rotations(parts), Arrays.toString(transformCopy).replace(" ", ""),
                    attachmentCallers());
            if (handCalls == 1) {
                handStep = phase;
                actorAge = actor.tickCount;
                posture = actor.getPose().name();
                atHand = parts;
                basis = transformCopy;
            }
        }

        private String rotations(float[] parts) {
            if (parts == null) return "na";
            return parts[3] + "," + parts[4] + "," + parts[5] + "/" + parts[14] + "," + parts[15] + "," + parts[16];
        }

        void handTrace(String file, Shot s) {
            boolean observed = handCalls == 1 && handStep == 4 && draw != null;
            boolean same = observed && Arrays.equals(draw, 3, 6, atHand, 3, 6)
                    && Arrays.equals(draw, 14, 17, atHand, 14, 17);
            BrokenAccord.LOG.info("BA_CLIENT RIFLE_HAND file={} render={} phase={} age={} fired={} uuid={} tickAge={} pose={} held={} draws={} bypassed={} calls={} step={} observed={} sameRot={} original={} draw={} hand={} matrix={}",
                    file, render, s.phase, s.age, s.fired, s.uuid, actorAge, posture, held, complete, skipped,
                    handCalls, handStep, observed, same, rotations(original), rotations(draw), rotations(atHand),
                    basis == null ? "na" : Arrays.toString(basis).replace(" ", ""));
            if (!transition(s)) return;
            BrokenAccord.LOG.info("BA_CLIENT RIFLE_ROUTE file={} render={} phase={} age={} fired={} uuid={} pre={} post={} canceled={} calls={} draws={} bypassed={}",
                    file, render, s.phase, s.age, s.fired, s.uuid, livingPre, livingPost, canceledPre, handCalls,
                    complete, skipped);
            for (int i = 0; i < Math.min(handCalls, attachments.length); i++) {
                var a = attachments[i];
                BrokenAccord.LOG.info("BA_CLIENT RIFLE_CALL file={} render={} phase={} age={} fired={} uuid={} ordinal={} calls={} step={} tickAge={} pose={} held={} hand={} matrix={} callers={}",
                        file, render, s.phase, s.age, s.fired, s.uuid, i + 1, handCalls, a.step(), a.tick(),
                        a.pose(), a.held(), a.arms(), a.matrix(), a.callers());
            }
        }

        @Override public void weapon(Pillager actor, ModelPart root, RiflemanRenderer.WeaponStage stage, boolean applied) {
            if (!tracks(actor)) return;
            var c = counts.get(frame.phase);
            switch (stage) {
                case ORIGINAL -> {
                    step(0);
                    original = snapshot(root);
                    equipment(actor, true);
                }
                case DRAW -> {
                    step(1);
                    held = applied;
                    draw = snapshot(root);
                    if (held) {
                        if (!rifles || !actor.isAlive() || frame.phase == Phase.VANILLA
                                || Arrays.equals(draw, 0, 11, original, 0, 11)
                                || Arrays.equals(draw, 11, 22, original, 11, 22)) c.bad++;
                    } else if (!Arrays.equals(original, draw)) c.bad++;
                }
                case RETURNED -> {
                    step(5);
                    if (held != applied || !Arrays.equals(original, snapshot(root))) c.bad++;
                    complete++;
                }
            }
        }

        @Override public void sample(Pillager actor, ModelPart root, RiflemanRenderer.Stage stage,
                                     Outcome result, boolean reducedMotion) {
            if (!tracks(actor)) return;
            HostedGait.this.sample(actor, root, stage, result, reducedMotion);
            var c = counts.get(frame.phase);
            // A wrapper can return before setupAnim. No preference was sampled on that path.
            boolean bypass = stage == RiflemanRenderer.Stage.RESTORED && result == null;
            if (!bypass && reduced != reducedMotion) c.bad++;
            switch (stage) {
                case VANILLA -> {
                    // The live roster can retire the subject before Minecraft removes its death model.
                    // tracks() above still requires the exact frame UUID and entity id.
                    boolean retired = frame.phase == Phase.DEATH && !actor.isAlive() && actor.isDeadOrDying();
                    if (phase != 0 || result != Outcome.NOT_SOLDIER || held || complete != 0 || skipped != 0
                            || (!retired && frame.phase != Phase.VANILLA)) c.bad++;
                    equipment(actor, false);
                    vanilla++;
                }
                case BEFORE -> {
                    step(2);
                    if (!Arrays.equals(draw, snapshot(root))) c.bad++;
                }
                case AFTER -> {
                    step(3);
                    // The existing motion observer checks legs, sink and arm angles independently.
                    if (result == null || held && result != Outcome.APPLIED) c.bad++;
                }
                case RESTORED -> {
                    if (result == null) {
                        skipped++;
                        if (phase != 0) c.bad++;
                    } else {
                        step(4);
                        if (!Arrays.equals(draw, snapshot(root))) c.bad++;
                    }
                }
            }
        }

        void index(String name, Shot s, boolean present, boolean clientAlive) {
            var c = counts.get(s.phase);
            boolean live = s.phase != Phase.DEATH && s.phase != Phase.VANILLA;
            boolean paired = phase == 0 && complete == 1 && skipped == 0 && vanilla == 0 && present;
            if (complete > 1 || phase != 0 || vanilla > 1 || complete > 0 && vanilla > 0) c.bad++;
            if (s.phase == Phase.DEATH && vanilla == 1
                    && (!present || clientAlive || held || complete != 0 || skipped != 0 || aiming != -1)) c.bad++;
            if (paired && live) {
                boolean nato = "NATO".equals(phaseSide(s.phase));
                String expected = rifles ? (nato ? "tacz:m4a1" : "tacz:ak47") : "minecraft:bow";
                if (!expected.equals(item) || !clientAlive) c.bad++;
            }
            paired &= c.bad == 0;
            if (paired && live) {
                c.paired++;
                if (held) c.armed++;
            }
            if (s.phase == Phase.VANILLA && present && vanilla == 1 && complete == 0) c.unrelated++;
            String side = phaseSide(s.phase);
            BrokenAccord.LOG.info("BA_CLIENT RIFLE_VIEW file={} render={} phase={} age={} side={} uuid={} item={} progress={} reduced={} livePhase={} clientAlive={} held={} paired={} draws={} bypassed={} vanilla={} bad={}",
                    name, render, s.phase, s.age, side, s.uuid, item, aiming < 0 ? "na" : Float.toString(aiming),
                    reduced, live, clientAlive, held, paired, complete, skipped, vanilla, c.bad);
        }
    }

    public HostedGait(Minecraft mc) {
        server = mc.getSingleplayerServer();
        boolean vanilla = Boolean.getBoolean("brokenaccord.fieldVanilla");
        if (vanilla) check(PROVIDER && System.getenv("BA_PROVIDER_VIEWER") != null
                && "vanilla".equals(System.getenv("BA_FIELD_RENDERER"))
                && "observe".equals(System.getenv("BA_FIELD_GEAR")), "vanilla field control");
        check(server != null && mc.player != null && SoldierRoster.ENABLED
                && Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("BA_GAIT"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("GITHUB_ACTIONS")),
                "private gait client");
        owner = mc.player.getUUID();
        previousGui = mc.options.hideGui;
        try {
            if (PROVIDER) check(mc.gameDirectory.toPath().toRealPath()
                    .equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath()), "provider client home");
            if (System.getenv("BA_PROVIDER_VIEWER") != null) {
                check(PROVIDER && rifles && !expectsRagdoll(true), "isolated provider first person");
                playerView = new HostedGaitPlayer(mc, server, SUBJECT);
                return;
            }
            audit.prepare();
        } catch (ReflectiveOperationException | IOException failure) {
            throw new IllegalStateException("Unable to observe rifle state", failure);
        }
        mc.options.hideGui = true;
        for (var phase : Phase.values()) counts.put(phase, new Counts());
        RiflemanRenderer.observe(audit);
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
        if (PROVIDER) {
            sceneMatch = battle.profileCounters().get("matchId");
            BrokenAccord.LOG.info("BA_CLIENT PROVIDER START profile=ragdollified tacz=true gore=false trauma=false performance=false subject={} opponent={} match={} tickets={}",
                    SUBJECT, OPPONENT, sceneMatch, battle.round.tickets());
        }
        point = battle.front().center().relative(forward.getClockWise(), -1);
        camera(true);
    }

    private void camera(boolean nato) {
        camera(nato, false);
    }

    private void camera(boolean nato, boolean sprint) {
        var forward = battle.front().forward();
        var across = nato ? forward.getCounterClockWise() : forward.getClockWise();
        // Center the wider sprint view on the runner's path. Keep the close view for all other poses.
        var site = point.relative(forward, sprint ? 8 : nato ? -11 : 10).relative(across, sprint ? -9 : -6);
        var camera = Vec3.atBottomCenterOf(site);
        player.teleportTo(battle.level, camera.x, camera.y, camera.z, across.toYRot(), sprint ? 4 : 6);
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
        ownedDeath = owned && source.getEntity() == ally && !event.isCanceled()
                && "EntityKineticBullet".equals(direct.getClass().getSimpleName());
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
                    if (bot.side == SUBJECT) subject = bot; else ally = bot;
                }
                place(subject, 32);
                BrokenAccord.LOG.info("BA_CLIENT GAIT START mods={} uuid={} id={} ally={} side={} ragdoll={}",
                        ModList.get().isLoaded("tacz"), subject.getUUID(), subject.getId(), ally.getUUID(), SUBJECT,
                        ModList.get().isLoaded("activeragdoll"));
            }
            check(ally.isAlive() && battle.spawns == 2, "gait identities");
            int age = elapsed++;
            boolean nato = age < 120;
            if (age == 120) {
                place(ally, -32);
                camera(false);
            }
            (nato ? subject : ally).getNavigation().stop();
            if (age < 300) {
                Phase phase = Phase.values()[age / 60];
                var walker = nato ? ally : subject;
                int t = age % 60;
                if (t == 0) {
                    if (phase == Phase.SPRINT || phase == Phase.CROUCH) camera(false, phase == Phase.SPRINT);
                    place(walker, nato ? -17 : 17);
                    if (nato) {
                        float yaw = battle.front().forward().toYRot();
                        walker.setYRot(yaw);
                        walker.setYHeadRot(yaw);
                    }
                    from = walker.position();
                }
                boolean sprint = phase == Phase.SPRINT;
                if (walker.isSprinting() != sprint) walker.setSprinting(sprint);
                walker.setShiftKeyDown(phase == Phase.CROUCH);
                walker.setPose(phase == Phase.CROUCH ? Pose.CROUCHING : Pose.STANDING);
                double travel = from.distanceTo(walker.position());
                shot = observe(phase, t, walker, travel, 0);
                if (t == 59) {
                    BrokenAccord.LOG.info("BA_CLIENT GAIT TRAVEL phase={} blocks={} orders={} shots={} arrows={}",
                            phase, travel, battle.ordersIssued, battle.weapons.shots, battle.weapons.arrows);
                    check(travel > 3 && battle.weapons.shots + battle.weapons.arrows == 0, "gait travel");
                }
                return;
            }
            if (age == 300) {
                // One outgoing shot, then normal return fire. No damage injection.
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
                        age, fired, ally.distanceTo(subject), (REVERSE ? subject : ally).getHealth(),
                        (REVERSE ? ally : subject).getHealth(), battle.hits);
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
                check(age < 1220, "gait casualty timeout");
                shot = observe(Phase.FIRE, age - 300, subject, 0, fired);
                return;
            }
            if (++dead <= 60) {
                shot = observe(Phase.DEATH, dead, subject, 0, 0);
                return;
            }
            int kills = REVERSE ? battle.edcKills : battle.natoKills;
            if (control == null) {
                BrokenAccord.LOG.info("BA_CLIENT GAIT CASUALTY returning={} kills={} deaths={} hits={} removed={} events={} remainingHealth={}",
                        returningFire, kills, battle.deaths, battle.hits, subject.isRemoved(), deathEvents,
                        subject.getHealth());
                // Preserve the original tick-61 gate and collect the control and teardown evidence even on a mismatch.
                casualtyVerified = returningFire && kills == 1 && battle.deaths == 1
                        && battle.hits > 0 && subject.isRemoved();
                control = new Pillager(EntityType.PILLAGER, battle.level);
                control.setCustomName(Component.literal("EDC"));
                control.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.GOLDEN_HELMET));
                control.setNoAi(true);
                place(control, PROVIDER ? 13 : 10);
                boolean added = battle.level.addFreshEntity(control);
                BrokenAccord.LOG.info("BA_CLIENT GAIT CONTROL added={} uuid={} id={}", added, control.getUUID(), control.getId());
                check(added, "gait control");
            }
            shot = observe(Phase.VANILLA, dead - 60, control, 0, 0);
            // Same observation window on both sides, ending before the first possible NATO replacement.
            if (dead >= (PROVIDER ? 78 : 110)) {
                if (PROVIDER) {
                    int otherKills = REVERSE ? battle.natoKills : battle.edcKills;
                    BrokenAccord.LOG.info("BA_CLIENT PROVIDER END match={} subject={} events={} owned={} kills={} otherKills={} deaths={} tickets={} replacements={} tick={}",
                            sceneMatch, SUBJECT, deathEvents, ownedDeath, kills, otherKills, battle.deaths,
                            battle.round.tickets(), battle.replacements, server.getTickCount());
                    casualtyVerified &= deathEvents == 1 && ownedDeath && kills == 1 && otherKills == 0
                            && battle.deaths == 1 && battle.replacements == 0
                            && battle.round.tickets() == (REVERSE ? 29 : 30);
                }
                control.discard();
                command("ba stop");
                var row = BrokenAccord.lastRound(battle.level).orElseThrow();
                check(row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && row.playerDeaths() == 0
                        && (rifles ? row.rifleShots() > 0 : row.arrowsFired() > 0), "gait teardown");
                command("ba reset");
                check(BrokenAccord.battle == null && BrokenAccord.lastRound(battle.level).isEmpty(), "gait reset");
                BrokenAccord.LOG.info("BA_CLIENT GAIT STOP shots={} arrows={} kills={} control={} cleaned=true",
                        row.rifleShots(), row.arrowsFired(), kills, control.getUUID());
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
        audit.livingPre++;
        if (event.isCanceled()) audit.canceledPre++;
        if (++c.pre == 1) BrokenAccord.LOG.info("BA_CLIENT GAIT RENDER phase={} uuid={} renderer={}",
                s.phase, s.uuid, event.getRenderer().getClass().getSimpleName());
        if (event.isCanceled()) c.canceled++;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(RenderLivingEvent.Post<?, ?> event) {
        Shot s = frame;
        if (s != null && s.id == event.getEntity().getId() && s.uuid.equals(event.getEntity().getUUID())) {
            counts.get(s.phase).post++;
            audit.livingPost++;
        }
    }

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
            audit.begin();
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || failed != null || done) return;
        Shot s = frame;
        if (s == null) return;
        var c = counts.get(s.phase);
        boolean moving = s.phase.ordinal() <= Phase.CROUCH.ordinal();
        boolean skip = moving ? s.age < 12 || s.age > 46 || c.frames >= 65 : s.phase == Phase.VANILLA ? s.age < 10 || c.frames >= 3
                : s.phase == Phase.DEATH ? s.age < 1 + c.frames * 8 : s.age > 30 || c.frames >= 65;
        if (PROVIDER && !moving) skip = false;
        if (skip) {
            if (s.phase == Phase.FIRE && s.age <= 30 || s.phase == Phase.CROUCH && s.age >= 55)
                audit.handTrace("none", s);
            return;
        }
        var mc = Minecraft.getInstance();
        String name = "gait-" + (1000 + sequence++) + "-" + s.phase + "-" + s.age;
        try {
            check(!PROVIDER || sequence <= 850, "provider frame budget");
            if (writes.size() >= 4) writes.removeFirst().join();
            long captured = System.nanoTime();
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
            if (PROVIDER) {
                Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
                BrokenAccord.LOG.info("BA_CLIENT PROVIDER FRAME file={} match={} render={} ns={} tick={} clientTime={} side={} uuid={} id={} x={} y={} z={} camX={} camY={} camZ={} same={} alive={}",
                        name, sceneMatch, audit.render, captured, s.serverTick, mc.level.getGameTime(), phaseSide(s.phase),
                        s.uuid, s.id, s.position.x, s.position.y, s.position.z, camera.x, camera.y, camera.z,
                        same, same && entity.isAlive());
            }
            if (same) c.present++;
            audit.index(name, s, same, same && entity.isAlive());
            audit.handTrace(name, s);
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
        audit.preference(audit.initialReduced);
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
        if (playerView != null) return playerView.finished();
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
            BrokenAccord.LOG.info("BA_CLIENT RIFLE_CHECK phase={} paired={} armed={} unrelated={} bad={}",
                    phase, c.paired, c.armed, c.unrelated, c.bad);
            if (phase.ordinal() <= Phase.CROUCH.ordinal()) valid &= c.paired >= 6;
            if (phase == Phase.FIRE) valid &= c.paired >= 2;
            if (!rifles) valid &= c.armed == 0;
            else if (phase == Phase.NATO || phase == Phase.REDUCED || phase == Phase.WALK || phase == Phase.FIRE)
                valid &= c.armed >= (phase == Phase.FIRE ? 2 : 6);
            if (phase == Phase.VANILLA) valid &= c.unrelated > 0;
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
        check(valid && audit.phase == 0, "pose, identity or restore evidence");
        detach(mc);
        BrokenAccord.LOG.info("BA_CLIENT RIFLE_CHECK PASS frames={} restored=true", sequence);
        return true;
    }

    public CompletableFuture<Void> abort(Minecraft mc) {
        if (playerView != null) return playerView.abort();
        callbacks();
        detach(mc);
        return server.submit(() -> {
            if (control != null) control.discard();
            if (battle != null && battle == BrokenAccord.battle && !battle.closed) battle.close("Gait trial aborted");
        });
    }
}
