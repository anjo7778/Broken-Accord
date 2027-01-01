package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.client.BattleClient;
import org.brokenaccord.client.ui.BattleUi;
import org.lwjgl.glfw.GLFW;

/** One disposable hosted client, one deployment, no game-state writes. */
public final class HostedMatchPause {
    private enum Phase { DEPLOY, OPEN, ENTER, HOLD, RETURN, RUN, END }
    private record Body(int id, Side side, Vec3 position, float health) {}
    private record Kit(int weapon, int supply, int reserve) {}
    private record State(int tick, long world, long matchTick, int sector, int seconds, int tickets,
            int progress, String status, int shots, int spawns, int deaths, int replacements,
            Map<String, Long> counters, Body player, Kit kit, Map<UUID, Body> soldiers) {}
    private record Sample(long nanos, State state) {}
    private record Feet(long nanos, int tick, Vec3 position, Vec3 motion, float hp, float forward, float left) {}
    private record Step(Feet pre, Feet post, boolean preNeutral, boolean postNeutral) {}
    private record Trail(List<Step> steps, Feet pending, boolean neutral, String error) {}
    private static final int MAX_STEPS = 8;
    private record Render(int number, long nanos, String tag, BattleMenu.Objective objective) {}

    private final long start = System.nanoTime();
    private final Minecraft client;
    private final ClientLevel level;
    private final MinecraftServer server;
    private final LocalPlayer local;
    private final UUID owner;
    private final Role role;
    private final Side side;
    private final boolean mods;

    // Server-thread state. Publish only immutable observations to the client.
    private Battle battle;
    private ServerPlayer body;
    private Sample last, frozen;
    private Kit issued;
    private boolean roster, inPlace;
    private int resumedTicks;
    private long firstNanos;
    private final Set<UUID> observedArrows = new HashSet<>();
    private int arrowsAtPause;
    private volatile Sample combat, follow;
    private volatile RuntimeException failure;
    private volatile boolean closed, ending, cleaned;
    private volatile long resumeRequest, resumeRelease;
    private volatile Feet atEscape, clientPre, clientPost;
    private final AtomicReference<Trail> trail = new AtomicReference<>(new Trail(List.of(), null, true, null));

    // Client thread only.
    private Phase phase = Phase.DEPLOY;
    private PauseScreen menu;
    private int renders, samples, captures, neutralTicks, forwardDown, forwardUp;
    private long firstRead;
    private long frameRequest, frameReady;
    private int activeRender, activeTick;
    private CompletableFuture<Sample> read;
    private Render render;
    private String frame;

    public HostedMatchPause(Minecraft mc, Role role, boolean mods) throws IOException {
        client = mc;
        server = mc.getSingleplayerServer();
        level = mc.level;
        local = mc.player;
        this.role = role;
        this.mods = mods;
        check(Boolean.getBoolean("brokenaccord.clientSmoke") && mc.isSameThread()
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && (role == Role.NATO || role == Role.EDC) && role.name().equals(System.getenv("BA_MATCH_PAUSE"))
                && System.getenv("BA_PLAYER_PACING") == null && ModList.get().isLoaded("tacz") == mods
                && ModList.get().isLoaded("activeragdoll") == mods, "profile");
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        check(home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && server != null && server.isSingleplayer() && !server.isPublished()
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo"))
                && level != null && local != null && mc.isPaused() && server.isPaused(), "private demo");
        side = Side.valueOf(role.name());
        owner = local.getUUID();
        try {
            NeoForge.EVENT_BUS.register(this);
        } catch (RuntimeException | Error ex) {
            NeoForge.EVENT_BUS.unregister(this);
            throw ex;
        }
    }

    private static void check(boolean ok, String why) {
        if (!ok) throw new IllegalStateException("Match pause " + why);
    }

    private void log(String marker, String values) {
        BrokenAccord.LOG.info("BA_CLIENT MATCH_PAUSE {} role={} {}", marker, role, values);
    }

    private long now() { return System.nanoTime() - start; }

    private static Body actor(LivingEntity e, Side team) {
        return new Body(e.getId(), team, e.position(), e.getHealth());
    }

    private Kit kit(Player p) {
        var inv = p.getInventory();
        int supply = -1, reserve = mods ? 30 : 32;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            boolean tacz = "tacz".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace());
            if (i == inv.selected) {
                check(stack.getCount() == 1 && (mods ? tacz : stack.is(Items.BOW)), "selected weapon");
            } else {
                check(supply == -1 && stack.getCount() == reserve && (mods ? tacz : stack.is(Items.ARROW)),
                        "extra or changed kit stack");
                supply = i;
            }
        }
        check(supply >= 0 && !p.getMainHandItem().isEmpty() && !p.isUsingItem(), "missing kit or use");
        return new Kit(inv.selected, supply, reserve);
    }

    private void attach(Battle live) {
        body = server.getPlayerList().getPlayer(owner);
        var reply = BattleMenu.handle(server, owner, null, BattleMenu.Action.READ, null);
        var view = reply.view();
        check(body != null && live.level == server.overworld()
                && live.level.getChunkSource().getGenerator() instanceof FlatLevelSource
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && reply.accepted() && view.stage() == BattleMenu.Stage.ACTIVE && view.role() == role
                && view.settings().equals(BattleMenu.Settings.DEFAULT) && view.route().size() == 2
                && view.ragdoll() == mods && live.shotProbe == null && live.lanes == null && live.squads == null,
                "unexpected deployment");
        battle = live;
        issued = kit(body);
        check(live.profileCounters().get("matchId") == 1 && body.gameMode.getGameModeForPlayer() == GameType.SURVIVAL,
                "first Survival round");
        log("START", "match=1 bots=8 tickets=30 seconds=120 sectors=2 survival=true synthetic=true tacz="
                + mods + " activeragdoll=" + mods + " seed=" + live.level.getSeed());
    }

    private State state() {
        check(server.isSameThread() && server.isRunning() && !server.isPublished()
                && server.getPlayerCount() == 1 && server.getPlayerList().getPlayer(owner) == body
                && server.isSingleplayerOwner(body.getGameProfile()) && body.connection.player == body
                && body.isAlive() && body.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && battle == BrokenAccord.battle && !battle.closed && battle.playerDeaths == 0
                && body.level() == battle.level && battle.team(body) == side && battle.players.size() == 1
                && !battle.rifleman.pending(owner) && !battle.rifleman.arriving(owner), "owner or battle changed");
        Kit current = kit(body);
        check(current.equals(issued), "kit changed");
        var c = battle.profileCounters();
        var w = battle.weapons;
        var round = battle.round;
        check(c.get("matchId") == 1 && c.get("botsPerSide") == 8 && round.index() == 0
                && round.winner() == null && w.available() == mods && w.ragdoll == mods && w.fallbacks == 0
                && (mods ? w.arrows == 0 : w.shots == 0), "match, front or weapon path changed");
        Map<UUID, Body> soldiers = new HashMap<>();
        int nato = 0, edc = 0;
        for (var e : battle.level.getAllEntities()) {
            if (!(e instanceof Soldier s) || !s.isAlive()) continue;
            check(s.battle == battle && s.rifle == mods && !s.isNoAi()
                    && soldiers.put(s.getUUID(), actor(s, s.side)) == null, "foreign or duplicate soldier");
            if (s.side == Side.NATO) nato++; else edc++;
        }
        if (!roster && nato == 8 && edc == 8) {
            roster = true;
            log("ROSTER", "nato=8 edc=8 tick=" + server.getTickCount());
        }
        long dying = c.get("unprocessedDeaths");
        check(nato <= 8 && edc <= 8 && c.get("liveSoldiers") == soldiers.size()
                && battle.spawns == soldiers.size() + battle.deaths + dying
                && (!roster || (battle.spawns == 16 + battle.replacements
                && soldiers.size() + dying + c.get("pendingReplacements") + c.get("spawnRetries") == 16)),
                "roster mismatch");
        for (var arrow : battle.arrows) observedArrows.add(arrow.getUUID());
        return new State(server.getTickCount(), battle.level.getGameTime(), c.get("battleTick"), 1 + round.index(),
                round.seconds(), round.tickets(), round.progress(), round.state(), mods ? w.shots : w.arrows,
                battle.spawns, battle.deaths, battle.replacements, c, actor(body, side), current, Map.copyOf(soldiers));
    }

    private static String describe(Sample sample) {
        var s = sample.state;
        return "us=" + sample.nanos / 1000 + " tick=" + s.tick + " world=" + s.world
                + " battle=" + s.matchTick + " sector=" + s.sector + " seconds=" + s.seconds
                + " tickets=" + s.tickets + " progress=" + s.progress + " state=" + s.status.replace(' ', '_')
                + " shots=" + s.shots + " spawns=" + s.spawns + " deaths=" + s.deaths
                + " replacements=" + s.replacements + " live=" + s.soldiers.size()
                + " pending=" + s.counters.get("pendingReplacements") + " dying=" + s.counters.get("unprocessedDeaths")
                + " retries=" + s.counters.get("spawnRetries") + " rosterHash=" + s.soldiers.hashCode()
                + " player=" + s.player.id + " hp=" + s.player.health + " x=" + s.player.position.x
                + " y=" + s.player.position.y + " z=" + s.player.position.z + " reserve=" + s.kit.reserve;
    }

    // Publish complete immutable prefixes. Server Pre atomically ends observation.
    // A racing client callback cannot append to a prefix already taken by the server.
    private Feet feet() {
        return new Feet(now(), local.tickCount, local.position(), local.getDeltaMovement(),
                local.getHealth(), local.input.forwardImpulse, local.input.leftImpulse);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void clientBefore(ClientTickEvent.Pre event) {
        if (phase != Phase.RUN || closed || client.isPaused()) return;
        Trail old = trail.get();
        if (old == null && clientPre != null) return;
        Feet pre = feet();
        if (clientPre == null) clientPre = pre;
        if (old == null || old.error != null) return;
        String error = old.pending != null ? "missing Post" : old.steps.size() >= MAX_STEPS ? "overflow" : null;
        trail.compareAndSet(old, new Trail(old.steps, pre, inputsNeutral(), error));
    }

    private void clientAfter() {
        Trail old = trail.get();
        if (old == null && clientPost != null) return;
        Feet post = feet();
        if (clientPost == null) clientPost = post;
        if (old == null || old.error != null) return;
        if (old.pending == null) {
            trail.compareAndSet(old, new Trail(old.steps, null, false, "missing Pre"));
            return;
        }
        var steps = new java.util.ArrayList<>(old.steps);
        steps.add(new Step(old.pending, post, old.neutral, inputsNeutral()));
        trail.compareAndSet(old, new Trail(List.copyOf(steps), null, true, null));
    }

    private static String xyz(Vec3 p) {
        return p.x + "," + p.y + "," + p.z;
    }

    private static String position(Feet f) {
        if (f == null) return "unobserved";
        return f.nanos / 1000 + "," + f.tick + "," + xyz(f.position) + "," + xyz(f.motion)
                + "," + f.hp + "," + f.forward + "," + f.left;
    }

    private static String values(Body b) {
        return b == null ? "missing" : b.id + "," + b.side + "," + b.health + "," + xyz(b.position);
    }

    private static String difference(Body expected, Body actual) {
        String pair = "expected=" + values(expected) + " actual=" + values(actual);
        if (expected == null || actual == null) return pair;
        return pair + " deltaHp=" + (actual.health - expected.health)
                + " deltaFeet=" + xyz(actual.position.subtract(expected.position));
    }

    private static void diff(StringBuilder changes, String name, Object expected, Object actual) {
        if (!java.util.Objects.equals(expected, actual))
            changes.append(' ').append(name).append('=').append(expected).append("->").append(actual);
    }

    // Failure-only, still inside the first Pre event. Read raw data even if an
    // ownership, inventory or roster guard rejected the normal state() snapshot.
    private void explainPre(long at, Feet pre, Feet post) {
        State b = frozen.state;
        var round = battle.round;
        var c = battle.profileCounters();
        var p = server.getPlayerList().getPlayer(owner);
        Body player = p == null ? null : actor(p, battle.team(p));
        int shots = mods ? battle.weapons.shots : battle.weapons.arrows;
        int tick = server.getTickCount();
        long world = battle.level.getGameTime();
        log("PRE_ACTUAL", "us=" + at / 1000 + " requestUs=" + resumeRequest / 1000
                + " paused=" + server.isPaused() + " sameBattle=" + (battle == BrokenAccord.battle)
                + " expectedTick=" + (b.tick + 1) + " expectedWorld=" + b.world + " expectedBattle=" + b.matchTick
                + " sameBody=" + (p == body) + " tick=" + tick + " world=" + world + " battle=" + c.get("battleTick")
                + " sector=" + (round.index() + 1) + " seconds=" + round.seconds() + " tickets=" + round.tickets()
                + " progress=" + round.progress() + " state=" + round.state().replace(' ', '_') + " shots=" + shots
                + " spawns=" + battle.spawns + " deaths=" + battle.deaths + " replacements=" + battle.replacements);
        log("PRE_OWNER", difference(b.player, player) + " motion=" + (p == null ? "missing" : xyz(p.getDeltaMovement()))
                + " escape=" + position(atEscape) + " clientPre=" + position(pre) + " clientPost=" + position(post));
        StringBuilder items = new StringBuilder();
        if (p != null) {
            var inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                var stack = inv.getItem(i);
                if (!stack.isEmpty()) items.append(" slot").append(i).append('=')
                        .append(BuiltInRegistries.ITEM.getKey(stack.getItem())).append(',').append(stack.getCount());
            }
        }
        log("PRE_KIT", "expectedWeapon=" + b.kit.weapon + " expectedSupply=" + b.kit.supply
                + " expectedReserve=" + b.kit.reserve + " selected=" + (p == null ? -1 : p.getInventory().selected)
                + " using=" + (p != null && p.isUsingItem()) + items);
        StringBuilder delta = new StringBuilder();
        diff(delta, "tick", b.tick + 1, tick);
        diff(delta, "world", b.world, world);
        diff(delta, "sector", b.sector, round.index() + 1);
        diff(delta, "seconds", b.seconds, round.seconds());
        diff(delta, "tickets", b.tickets, round.tickets());
        diff(delta, "progress", b.progress, round.progress());
        diff(delta, "state", b.status.replace(' ', '_'), round.state().replace(' ', '_'));
        diff(delta, "shots", b.shots, shots);
        diff(delta, "spawns", b.spawns, battle.spawns);
        diff(delta, "deaths", b.deaths, battle.deaths);
        diff(delta, "replacements", b.replacements, battle.replacements);
        var keys = new java.util.TreeSet<>(b.counters.keySet());
        keys.addAll(c.keySet());
        for (String key : keys) diff(delta, "counter." + key, b.counters.get(key), c.get(key));
        log("PRE_DIFF", "clockOrCountersChanged=" + !delta.isEmpty()
                + " playerChanged=" + !b.player.equals(player) + delta);
        Map<UUID, Body> current = new HashMap<>();
        for (var e : battle.level.getAllEntities())
            if (e instanceof Soldier s && s.isAlive()) current.put(s.getUUID(), actor(s, s.side));
        var ids = new java.util.TreeSet<>(b.soldiers.keySet());
        ids.addAll(current.keySet());
        int changed = 0;
        for (UUID id : ids) {
            Body before = b.soldiers.get(id), after = current.get(id);
            if (!java.util.Objects.equals(before, after))
                log("PRE_ACTOR", "index=" + (++changed) + " " + difference(before, after));
        }
        log("PRE_ROSTER", "expected=" + b.soldiers.size() + " actual=" + current.size() + " changed=" + changed);
    }

    private static boolean neutralFeet(Feet f) {
        return f.forward == 0 && f.left == 0 && Double.isFinite(f.motion.x)
                && Double.isFinite(f.motion.y) && Double.isFinite(f.motion.z);
    }

    // Minecraft 1.21.1 zeroes small velocity components independently. Require
    // the observed stopped axis, never apply a tolerance to either coordinate.
    private static boolean cutoff(double p, double v, double q, double after) {
        return v != 0 && Math.abs(v) < 0.003 && q == p && after == 0;
    }

    private static boolean cutX(Step s) {
        return cutoff(s.pre.position.x, s.pre.motion.x, s.post.position.x, s.post.motion.x);
    }

    private static boolean cutZ(Step s) {
        return cutoff(s.pre.position.z, s.pre.motion.z, s.post.position.z, s.post.motion.z);
    }

    private void reportSteps(Trail seen) {
        int i = 0;
        for (Step s : seen.steps)
            log("STEP", "index=" + (++i) + " pre=" + position(s.pre) + " post=" + position(s.post)
                    + " preNeutral=" + s.preNeutral + " postNeutral=" + s.postNeutral
                    + " cutX=" + cutX(s) + " cutZ=" + cutZ(s));
    }

    private void validateSteps(Trail seen, long at, boolean exact) {
        check(seen.error == null, "client history " + seen.error);
        check(seen.pending == null || (exact && seen.steps.isEmpty() && seen.neutral
                && neutralFeet(seen.pending)), "incomplete client step");
        Feet previous = atEscape;
        int i = 0;
        for (Step s : seen.steps) {
            Feet pre = s.pre, post = s.post;
            check(s.preNeutral && s.postNeutral && neutralFeet(pre) && neutralFeet(post), "non-neutral step");
            check((i == 0 ? resumeRelease >= resumeRequest && resumeRelease <= pre.nanos
                            : previous.nanos / 1000 < pre.nanos / 1000)
                    && pre.nanos / 1000 < post.nanos / 1000 && post.nanos / 1000 < at / 1000
                    && pre.tick == previous.tick && post.tick == pre.tick + 1, "client step gap " + (i + 1));
            previous = post;
            i++;
        }
    }

    // Require the final observed Post, with an unbroken chain starting at Escape.
    // No extrapolation from an earlier client position, even if velocity is known.
    private boolean clientFirst(Body base, Body actual, Trail seen) {
        Feet previous = atEscape;
        if (seen.steps.isEmpty() || seen.pending != null || previous == null || !neutralFeet(previous)
                || previous.nanos > resumeRequest || !previous.position.equals(base.position)
                || base.id != actual.id || base.side != actual.side || base.health != actual.health
                || previous.hp != base.health || actual.position.equals(base.position)) return false;
        for (Step s : seen.steps) {
            Feet pre = s.pre, post = s.post;
            Vec3 p = pre.position, q = post.position;
            if (!p.equals(previous.position) || !pre.motion.equals(previous.motion)
                    || pre.hp != base.health || post.hp != base.health || q.y != p.y
                    || !(cutX(s) || q.x == p.x + pre.motion.x)
                    || !(cutZ(s) || q.z == p.z + pre.motion.z)) return false;
            previous = post;
        }
        return actual.position.equals(previous.position);
    }

    // NeoForge increments the server tick immediately before Pre. Compare the actual
    // bodies before the world can move a soldier or apply a legitimate incoming hit.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void before(ServerTickEvent.Pre e) {
        if (e.getServer() != server || closed || failure != null || frozen == null || inPlace) return;
        Trail seen = trail.getAndSet(null);
        long at = now();
        Feet pre = clientPre, post = clientPost;
        try {
            reportSteps(seen);
            check(resumeRequest > 0 && !server.isPaused(), "server advanced during pause");
            State s = state();
            State base = frozen.state;
            boolean exact = s.player.equals(base.player);
            validateSteps(seen, at, exact);
            check(s.tick == base.tick + 1 && s.world == base.world && s.matchTick == base.matchTick
                    && (exact || clientFirst(base.player, s.player, seen))
                    && s.soldiers.equals(base.soldiers) && s.kit.equals(base.kit)
                    && s.counters.equals(base.counters) && s.seconds == base.seconds && s.tickets == base.tickets
                    && s.sector == base.sector && s.progress == base.progress && s.status.equals(base.status)
                    && s.shots == base.shots && s.spawns == base.spawns && s.deaths == base.deaths
                    && s.replacements == base.replacements,
                    "changed before first resumed world tick");
            inPlace = true;
            log("IN_PLACE", describe(new Sample(at, s)) + " order=" + (exact ? "EXACT" : "CLIENT_FIRST")
                    + " pairs=" + seen.steps.size() + " stepPending=" + (seen.pending != null));
        } catch (RuntimeException ex) {
            try {
                log("PRE_HISTORY", "pairs=" + seen.steps.size() + " pending=" + position(seen.pending)
                        + " pendingNeutral=" + seen.neutral);
                explainPre(at, pre, post);
            } catch (RuntimeException diagnostic) {
                ex.addSuppressed(diagnostic);
            }
            failure = ex;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(ServerTickEvent.Post e) {
        if (e.getServer() != server || closed || cleaned || failure != null) return;
        try {
            if (battle == null) {
                if (BrokenAccord.battle == null) return;
                attach(BrokenAccord.battle);
            }
            if (battle.closed) {
                summary();
                return;
            }
            Sample next = new Sample(now(), state());
            var s = next.state;
            if (last != null) {
                var prev = last.state;
                check(s.tick == prev.tick + 1 && s.world == prev.world + 1 && s.matchTick == prev.matchTick + 1,
                        "discontinuous server, world or match tick at " + describe(next));
                check(s.seconds == prev.seconds - (s.matchTick % 20 == 0 ? 1 : 0), "clock jump");
            }
            if (frozen != null) {
                resumed(next);
            } else if (combat == null && roster && s.matchTick >= 20 && s.shots > 0
                    && (mods || !observedArrows.isEmpty())) {
                check(last != null && s.seconds < 120, "no running clock");
                log("COMBAT", describe(next));
                combat = next;
            }
            last = next;
        } catch (RuntimeException ex) {
            failure = ex;
        }
    }

    // Called by three distinct server tasks. Post ticks are deliberately unnecessary here.
    private Sample sample(int index) {
        check(!closed && server.isPaused() && combat != null && resumeRequest == 0, "read outside pause");
        State actual = state();
        Sample result = new Sample(now(), actual);
        if (index == 1) {
            check(last != null && actual.tick == last.state.tick && actual.matchTick == last.state.matchTick
                            && actual.world == last.state.world,
                    "missing pre-pause tick");
            frozen = result;
            arrowsAtPause = observedArrows.size();
        }
        check(actual.equals(frozen.state), "paused state changed at " + describe(result));
        StringBuilder actors = new StringBuilder();
        actual.soldiers.values().stream().sorted(java.util.Comparator.comparingInt(Body::id)).forEach(b ->
                actors.append(' ').append(b.id).append('=').append(b.side).append(',').append(b.health)
                        .append(',').append(b.position.x).append(',').append(b.position.y).append(',').append(b.position.z));
        log("ACTORS", "sample=" + index + actors);
        log("FROZEN", "sample=" + index + " spanUs=" + (result.nanos - frozen.nanos) / 1000
                + " serverPaused=true " + describe(result));
        return result;
    }

    private void resumed(Sample next) {
        long request = resumeRequest;
        check(inPlace && request > 0 && next.nanos >= request && !server.isPaused(), "tick during pause");
        var s = next.state;
        var base = frozen.state;
        int n = ++resumedTicks;
        check(s.tick - base.tick == n && s.world - base.world == n && s.matchTick - base.matchTick == n
                && base.seconds - s.seconds == s.matchTick / 20 - base.matchTick / 20, "resume discontinuity");
        if (n == 1) {
            firstNanos = next.nanos;
            log("FIRST", "requestUs=" + request / 1000 + " " + describe(next));
        }
        // One partial tick plus two ticks of scheduling jitter. Check every prefix, not just the last one.
        long elapsed = next.nanos - firstNanos;
        check(n <= 3 + elapsed / 50_000_000L, "accelerated resume n=" + n + " elapsedUs=" + elapsed / 1000);
        if (follow == null && n >= 20 && s.shots > base.shots && (mods || observedArrows.size() > arrowsAtPause)) {
            log("FOLLOW", "ticks=" + n + " elapsedUs=" + elapsed / 1000 + " newShots=" + (s.shots - base.shots)
                    + " newArrows=" + (observedArrows.size() - arrowsAtPause) + " " + describe(next));
            follow = next;
        }
    }

    private void summary() {
        check(ending && follow != null && BrokenAccord.battle == null, "premature stop");
        var row = BrokenAccord.lastRound(server.overworld()).orElseThrow();
        log("SUMMARY", row.toString());
        check(row.matchId() == 1 && row.winner() == Role.NONE && row.natoDeployed() == 8 && row.edcDeployed() == 8
                && row.playerDeaths() == 0 && row.playerCombatDeaths() == 0 && row.soldierFallbacks() == 0
                && row.targetingFailures() == 0 && row.watcherSeconds() == 0 && row.spectatorSeconds() == 0
                && row.rifleShots() == battle.weapons.shots && row.arrowsFired() == battle.weapons.arrows
                && (mods ? row.arrowsFired() == 0 && row.rifleShots() >= follow.state.shots
                         : row.rifleShots() == 0 && row.arrowsFired() >= follow.state.shots)
                && (side == Side.NATO ? row.natoPlayerSeconds() > 0 && row.edcPlayerSeconds() == 0
                                      : row.edcPlayerSeconds() > 0 && row.natoPlayerSeconds() == 0),
                "round summary");
        check(row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && battle.arrows.isEmpty()
                && BrokenAccord.profileCounters(battle.level).isEmpty(), "cleanup counters");
        for (var e : battle.level.getAllEntities()) {
            check(!(e instanceof Soldier && e.isAlive()) && !observedArrows.contains(e.getUUID()), "stale actor");
        }
        cleaned = true;
    }

    private boolean world() {
        return client.screen == null && !client.isPaused() && !server.isPaused();
    }

    private boolean paused() {
        return menu != null && client.screen == menu && client.isPaused() && server.isPaused()
                && menu.children().stream().anyMatch(c -> c instanceof Button b && b.active && b.visible
                && b.getMessage().getString().equals(Component.translatable("menu.returnToGame").getString()));
    }

    @SubscribeEvent
    public void rendered(RenderFrameEvent.Post e) {
        renders++;
        render = null;
        if (closed || client.player != local || client.level != level || client.getOverlay() != null
                || client.options.hideGui || client.getDebugOverlay().showDebugScreen()
                || !client.options.getCameraType().isFirstPerson() || client.getCameraEntity() != local) return;
        var v = BattleUi.shownView();
        if (v.stage() != BattleMenu.Stage.ACTIVE || v.role() != role || v.objective() == null
                || v.objective().sector() != 1 || v.objective().count() != 2 || v.spectatorCamera()
                || !v.dimension().equals(level.dimension().location().toString())) return;
        String tag = switch (phase) {
            case DEPLOY -> combat != null && world() ? "ACTIVE" : null;
            case HOLD -> paused() ? "PAUSED" : null;
            case RUN -> follow != null && world() ? "RESUMED" : null;
            default -> null;
        };
        if (tag != null) render = new Render(renders, now(), tag, v.objective());
    }

    private boolean capture(String tag) {
        if (render == null || !render.tag.equals(tag)) return false;
        check(frame == null && kit(local).reserve == (mods ? 30 : 32), "frame or client kit");
        var o = render.objective;
        log("HUD", "tag=" + tag + " render=" + render.number + " us=" + render.nanos / 1000
                + " sector=" + o.sector() + " progress=" + o.progress() + " seconds=" + o.seconds()
                + " tickets=" + o.tickets() + " hand=" + BuiltInRegistries.ITEM.getKey(local.getMainHandItem().getItem())
                + " screen=" + (client.screen == null ? "world" : client.screen.getClass().getSimpleName())
                + " paused=" + client.isPaused() + " serverPaused=" + server.isPaused());
        frame = tag;
        render = null;
        return true;
    }

    @SubscribeEvent
    public void pressed(ScreenEvent.KeyPressed.Pre e) {
        if (menu != null && e.getScreen() == menu && e.getKeyCode() == GLFW.GLFW_KEY_W) forwardDown++;
    }

    @SubscribeEvent
    public void released(ScreenEvent.KeyReleased.Pre e) {
        if (menu != null && e.getScreen() == menu && e.getKeyCode() == GLFW.GLFW_KEY_W) forwardUp++;
    }

    private void tap(String action, int key) {
        long window = client.getWindow().getWindow();
        int scan = GLFW.glfwGetKeyScancode(key);
        check(window != 0 && scan >= 0 && client.isSameThread(), "window or key");
        Feet input = feet();
        long at = now();
        if (action.equals("RESUME")) {
            atEscape = input;
            resumeRequest = at;
        }
        try {
            client.keyboardHandler.keyPress(window, key, scan, GLFW.GLFW_PRESS, 0);
        } finally {
            client.keyboardHandler.keyPress(window, key, scan, GLFW.GLFW_RELEASE, 0);
        }
        long released = now();
        if (action.equals("RESUME")) resumeRelease = released;
        log("KEY", "action=" + action + " synthetic=true pressUs=" + at / 1000 + " releaseUs=" + released / 1000
                + (action.equals("OPEN") ? " frameRequestUs=" + frameRequest / 1000
                        + " frameReadyUs=" + frameReady / 1000 : "")
                + " client=" + position(input));
    }

    private boolean inputsNeutral() {
        var k = client.options;
        return !k.keyUp.isDown() && !k.keyDown.isDown() && !k.keyLeft.isDown() && !k.keyRight.isDown()
                && !k.keyJump.isDown() && !k.keySprint.isDown() && !k.keyShift.isDown()
                && !k.keyAttack.isDown() && !k.keyUse.isDown() && !local.isUsingItem()
                && local.input.forwardImpulse == 0 && local.input.leftImpulse == 0
                && !local.input.jumping && !local.input.shiftKeyDown && !BattleClient.pending()
                && Arrays.stream(k.keyMappings).noneMatch(key -> key.isDown()
                && ("key.tacz.shoot.desc".equals(key.getName()) || "key.brokenaccord.battle_menu".equals(key.getName())));
    }

    private void neutral() {
        check(inputsNeutral(), "input leaked in " + phase);
    }

    private void hold() {
        check(paused(), "lost pause");
        neutral();
        if (read == null) {
            int index = samples + 1;
            if (index > 1 && now() - firstRead < (index - 1) * 1_500_000_000L) return;
            read = server.submit(() -> sample(index));
        }
        if (!read.isDone()) return;
        Sample result = read.join();
        read = null;
        switch (++samples) {
            case 1 -> firstRead = result.nanos;
            case 2 -> {
                check(client.options.keyUp.matches(GLFW.GLFW_KEY_W, GLFW.glfwGetKeyScancode(GLFW.GLFW_KEY_W)),
                        "Forward binding changed");
                tap("FORWARD", GLFW.GLFW_KEY_W);
                check(forwardDown == 1 && forwardUp == 1 && paused(), "Forward missed pause screen");
                neutral();
            }
            case 3 -> {
                check(result.nanos - firstRead >= 3_000_000_000L && capture("PAUSED"), "freeze span or frame");
                phase = Phase.RETURN;
            }
            default -> throw new IllegalStateException("Extra pause read");
        }
    }

    private void checkClient(Minecraft mc) {
        if (failure != null) {
            if (phase == Phase.RUN)
                log("PRE_CLIENT", "escape=" + position(atEscape) + " clientPre=" + position(clientPre)
                        + " clientPost=" + position(clientPost));
            throw failure;
        }
        check(!closed && mc == client && mc.isSameThread() && mc.getSingleplayerServer() == server
                && mc.player == local && mc.level == level && local.isAlive() && !local.isSpectator()
                && !local.isCreative() && frame == null && now() < 60_000_000_000L, "client, life or timeout " + phase);
        if (phase != Phase.DEPLOY) {
            check(mc.getOverlay() == null && !BattleClient.pending(), "overlay or action");
            neutral();
        }
    }

    /** Called synchronously after the driver retains ACTIVE pixels and logs FRAME, before PNG encoding. */
    public void activeCaptured(Minecraft mc) {
        long ready = now();
        check(phase == Phase.OPEN && captures == 1 && frameReady == 0, "unexpected ACTIVE callback");
        checkClient(mc);
        check(world() && activeRender == renders && activeTick == local.tickCount
                && mc.getCameraEntity() == local && mc.options.getCameraType().isFirstPerson()
                && !mc.options.hideGui && !mc.getDebugOverlay().showDebugScreen(), "stale ACTIVE frame");
        frameReady = ready;
        tap("OPEN", GLFW.GLFW_KEY_ESCAPE);
        check(mc.screen != null && mc.screen.getClass() == PauseScreen.class, "ordinary PauseScreen missing");
        menu = (PauseScreen) mc.screen;
        phase = Phase.ENTER;
    }

    public boolean tick(Minecraft mc) {
        if (phase == Phase.RUN && !mc.isPaused()) clientAfter();
        checkClient(mc);
        switch (phase) {
            case DEPLOY -> {
                if (world() && mc.getOverlay() == null && !BattleClient.pending() && capture("ACTIVE")) {
                    neutral();
                    activeRender = renders;
                    activeTick = local.tickCount;
                    frameRequest = now();
                    phase = Phase.OPEN;
                }
            }
            case OPEN -> throw new IllegalStateException("Missing same-tick ACTIVE callback");
            case ENTER -> {
                check(mc.screen == menu, "pause screen replaced");
                if (paused()) phase = Phase.HOLD;
            }
            case HOLD -> hold();
            case RETURN -> {
                check(captures == 2 && paused(), "lost pause before Escape");
                tap("RESUME", GLFW.GLFW_KEY_ESCAPE);
                check(mc.screen == null, "Escape did not resume");
                phase = Phase.RUN;
            }
            case RUN -> {
                check(mc.screen == null, "unexpected screen on resume");
                if (!mc.isPaused() && ++neutralTicks == 1)
                    log("INPUT", "us=" + now() / 1000 + " first=true neutral=true forwardPress="
                            + forwardDown + " forwardRelease=" + forwardUp + " clientPre=" + position(clientPre)
                            + " clientPost=" + position(clientPost));
                if (world() && neutralTicks >= 2 && capture("RESUMED")) phase = Phase.END;
            }
            case END -> {
                check(world() && captures == 3 && samples == 3 && follow != null,
                        "resume incomplete");
                ending = true;
                return false;
            }
        }
        return true;
    }

    public String takeFrame() {
        String tag = frame;
        if (tag != null) captures++;
        frame = null;
        return tag;
    }

    public void close() {
        if (closed) return;
        closed = true;
        NeoForge.EVENT_BUS.unregister(this);
        if (read != null) read.cancel(false);
    }

    public void verifyClosed() {
        if (failure != null) throw failure;
        neutral();
        check(closed && cleaned && ending && captures == 3 && frame == null && read == null
                && forwardDown == 1 && forwardUp == 1 && neutralTicks >= 2 && world(), "incomplete cleanup");
        log("END", "complete=true cleaned=true summaryMatches=true neutralTicks=" + neutralTicks);
    }
}
