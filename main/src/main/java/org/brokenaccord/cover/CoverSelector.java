package org.brokenaccord.cover;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.infantry.InfantryTactics.Decision;
import org.brokenaccord.infantry.InfantryTactics.Intent;
import org.brokenaccord.infantry.InfantryTactics.Point;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.infantry.InfantryTactics.Scope;
import org.brokenaccord.infantry.InfantryTactics.Snapshot;
import org.brokenaccord.pathrecovery.PathRecovery;

/**
 * Lets a soldier in contact use nearby cover on the way to, or on, its objective.
 * Each order pass, after InfantryTactics and PathRecovery.reroute: {@link #selectSquad},
 * then {@link #steer} in place of PathRecovery.steer. Tactics still owns the intent and
 * PathRecovery still owns blocked soldiers. Main owns sampling, navigation and firing.
 *
 * <p>The only hostile input is the soldier's own sighting inside its tactical decision.
 * Candidates describe terrain, so an unseen enemy must never influence them.
 */
public final class CoverSelector {
    private CoverSelector() {}

    public static final int MAX_CANDIDATES = 32;
    public static final int MAX_FRIENDS = 64;
    /** Longest walk to cover. Sampling beyond it is wasted. */
    public static final int MAX_STEPS = 10;
    /** An older observation no longer proves that cover exists or can be reached. */
    public static final int OBSERVATION_TICKS = 20;
    static final int MAX_SQUAD = 16;
    /** Matches InfantryTactics.MEMORY_TICKS. */
    static final int THREAT_TICKS = 40;
    /** Cover short of the objective is a pause of this length, walking included. */
    static final int COVER_TICKS = 100;
    /** Measured from the start of one pause to the next, and applied to each cell left. */
    static final int REARM_TICKS = 300;
    static final int SWITCH_TICKS = 40;
    /** Tolerates a brief change of contact before cover counts as flanked. */
    static final int EXPOSED_TICKS = 20;
    static final int FINAL_PUSH_SECONDS = 15;
    static final int MAX_LEFT = 8;
    private static final double SPACING_SQUARED = 9;
    private static final double OCCUPIED_SQUARED = 1;
    private static final double MIN_THREAT_SQUARED = 25;
    private static final double BACKTRACK = 2;
    /** Beyond this slope part of a body one cell behind the wall shows around it. */
    private static final double CORNER_SLOPE = 0.4;
    private static final double CORNER_COST = 3;
    private static final double LOW_COST = 2;
    private static final long NEVER = -1;

    public enum Access { REACHABLE, UNREACHABLE, UNKNOWN }

    /**
     * What fills the neighboring cell. LOW is solid at feet level only, HIGH at feet and
     * head level. Anything open at feet level is NONE. Unknown cells are NONE too.
     */
    public enum Wall { NONE, LOW, HIGH }

    /** East is +x and south is +z. Sample all four sides, whether or not a threat is known. */
    public record Walls(Wall east, Wall west, Wall south, Wall north) {
        public Walls {
            Objects.requireNonNull(east);
            Objects.requireNonNull(west);
            Objects.requireNonNull(south);
            Objects.requireNonNull(north);
        }
    }

    /**
     * One safely standable feet cell inside the active sector, as observed for one soldier.
     * Access and steps describe that soldier's walk. Steps matter only when reachable.
     * OnPoint means standing here counts toward the active capture zone.
     */
    public record Candidate(BattlefieldPlan.Point cell, long observed, Access access, int steps,
                            Walls walls, boolean onPoint) {
        public Candidate {
            Objects.requireNonNull(cell);
            Objects.requireNonNull(access);
            Objects.requireNonNull(walls);
            if (observed < 0 || steps < 0) throw new IllegalArgumentException("Negative observation");
        }

        public Point destination() {
            return new Point(cell.x() + 0.5, cell.y(), cell.z() + 0.5);
        }
    }

    /** Sheltered is the last tick at which the spot faced the soldier's known threat. */
    public record Claim(Candidate spot, long sheltered) {
        public Claim {
            Objects.requireNonNull(spot);
        }
    }

    /** A cell given up at this tick. It is not taken again until the rearm time passes. */
    public record Left(BattlefieldPlan.Point cell, long tick) {
        public Left {
            Objects.requireNonNull(cell);
        }
    }

    /**
     * Keep only the latest returned state. Window is when the current pause short of the
     * objective began. Timer values of -1 mean never started.
     */
    public record Memory(Scope scope, long revision, long tick, Optional<Claim> claim,
                         long window, long lastPick, List<Left> left) {
        public Memory {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(claim);
            left = List.copyOf(left);
            if (tick < 0 || window < NEVER || window > tick || lastPick < NEVER || lastPick > tick
                    || claim.isPresent() && claim.get().sheltered > tick)
                throw new IllegalArgumentException("Inconsistent memory ticks");
            if (left.size() > MAX_LEFT) throw new IllegalArgumentException("Too many abandoned cells");
        }

        private Memory take(Candidate spot) {
            long start = spot.onPoint || window != NEVER ? window : tick;
            return new Memory(scope, revision, tick, Optional.of(new Claim(spot, tick)), start, tick, left);
        }
    }

    /**
     * One living built-in squad member. Order and movement come from this same pass, with
     * movement taken after PathRecovery.reroute. Friends are current positions and claimed
     * cover of own-side actors outside this squad. Never list a hostile there, seen or not.
     */
    public record Member(Snapshot snapshot, Decision order, PathRecovery.Memory movement,
                         List<Candidate> candidates, List<Point> friends, Optional<Memory> previous) {
        public Member {
            Objects.requireNonNull(snapshot);
            Objects.requireNonNull(order);
            Objects.requireNonNull(movement);
            Objects.requireNonNull(previous);
            if (candidates.size() > MAX_CANDIDATES || friends.size() > MAX_FRIENDS)
                throw new IllegalArgumentException("Cover sample is too large");
            candidates = List.copyOf(candidates);
            friends = List.copyOf(friends);
            Scope scope = snapshot.scope();
            long tick = snapshot.tick();
            if (!order.memory().scope().equals(scope) || order.memory().tick() != tick
                    || !movement.scope().equals(scope) || movement.tick() != tick
                    || movement.revision() != snapshot.planRevision())
                throw new IllegalArgumentException("Order or movement from another pass");
            if (candidates.stream().anyMatch(c -> c.observed > tick))
                throw new IllegalArgumentException("Observation from the future");
            if (candidates.stream().map(Candidate::cell).distinct().count() != candidates.size())
                throw new IllegalArgumentException("Duplicate cover cell");
        }

        private UUID soldier() { return snapshot.scope().soldier(); }

        private long tick() { return snapshot.tick(); }

        /** Reads nothing but this soldier's own current or recent sighting. */
        private Optional<Point> threat() {
            return order.memory().lastSeen().filter(s -> tick() - s.tick() < THREAT_TICKS)
                    .map(s -> s.contact().position());
        }

        /** Regrouping and path recovery already decide where the soldier walks. */
        private boolean yields() {
            return order.intent() == Intent.REGROUP || snapshot.blocked() || movement.blocked()
                    || !PathRecovery.steer(movement, order).equals(order.destination());
        }

        /** When the point needs bodies, only cover that counts toward it is acceptable. */
        private boolean pointOnly() {
            var objective = snapshot.objective();
            return objective.onPoint() || objective.pressure() != Pressure.QUIET
                    || objective.secondsLeft() <= FINAL_PUSH_SECONDS;
        }
    }

    /**
     * Pass the same complete living squad as InfantryTactics.decideSquad. Existing claims
     * are settled first, then new ones in UUID order. At most half the squad, rounded up,
     * starts to pause short of the objective, so the others keep moving. Sightings are
     * never shared between members.
     */
    public static Map<UUID, Memory> selectSquad(List<Member> members) {
        if (members.isEmpty() || members.size() > MAX_SQUAD) throw new IllegalArgumentException("Expected 1-16 members");
        var squad = new ArrayList<>(members);
        squad.sort(Comparator.comparing(Member::soldier));
        Snapshot first = squad.getFirst().snapshot;
        var positions = new HashMap<UUID, Point>();
        for (Member member : squad)
            if (!samePass(first, member.snapshot) || member.snapshot.squad().otherMembers() != squad.size() - 1
                    || positions.putIfAbsent(member.soldier(), member.movement.position()) != null)
                throw new IllegalArgumentException("Incomplete, duplicate or mixed squad");

        var memories = new HashMap<UUID, Memory>();
        // Where each member is expected to stand: its claim, or else where it is now.
        var spots = new HashMap<UUID, Point>(positions);
        int paused = 0;
        for (Member member : squad) {
            Memory memory = carry(member, positions);
            memories.put(member.soldier(), memory);
            if (memory.claim.isEmpty()) continue;
            Candidate spot = memory.claim.get().spot;
            spots.put(member.soldier(), spot.destination());
            if (!spot.onPoint) paused++;
        }

        int limit = (squad.size() + 1) / 2;
        for (Member member : squad) {
            Memory memory = memories.get(member.soldier());
            if (memory.claim.isPresent()) continue;
            Optional<Candidate> found = pick(member, memory, paused < limit, positions, spots);
            if (found.isEmpty()) continue;
            Candidate spot = found.get();
            memories.put(member.soldier(), memory.take(spot));
            spots.put(member.soldier(), spot.destination());
            if (!spot.onPoint) paused++;
        }
        return Map.copyOf(memories);
    }

    /**
     * Walking destination for this pass: claimed cover, or else what PathRecovery says.
     * Pass the same value to the next PathRecovery.Observation as the ordered destination.
     */
    public static Point steer(Memory memory, Decision order, PathRecovery.Memory movement) {
        Point otherwise = PathRecovery.steer(movement, order);
        boolean current = order.memory().scope().equals(memory.scope) && order.memory().tick() == memory.tick;
        if (!current || !otherwise.equals(order.destination())) return otherwise;
        return memory.claim.map(c -> c.spot.destination()).orElse(otherwise);
    }

    private static boolean samePass(Snapshot a, Snapshot b) {
        return a.tick() == b.tick() && a.scope().match().equals(b.scope().match())
                && a.scope().sector() == b.scope().sector() && a.scope().role() == b.scope().role();
    }

    /** Bring the previous state to this pass, giving up a claim that no longer holds. */
    private static Memory carry(Member member, Map<UUID, Point> positions) {
        Snapshot now = member.snapshot;
        long tick = now.tick();
        Memory prior = member.previous.filter(m -> m.scope.equals(now.scope())).orElse(null);
        if (prior == null)
            return new Memory(now.scope(), now.planRevision(), tick, Optional.empty(), NEVER, NEVER, List.of());
        if (tick <= prior.tick) throw new IllegalArgumentException("Stale cover pass");

        var left = new ArrayList<Left>();
        for (Left old : prior.left) if (tick - old.tick < REARM_TICKS) left.add(old);
        Claim claim = prior.claim.map(c -> refresh(c, member)).orElse(null);
        if (claim != null && !holds(claim, prior, member, positions)) {
            if (left.size() == MAX_LEFT) left.removeFirst();
            left.add(new Left(claim.spot.cell, tick));
            claim = null;
        }
        long window = prior.window != NEVER && tick - prior.window >= REARM_TICKS ? NEVER : prior.window;
        return new Memory(now.scope(), now.planRevision(), tick, Optional.ofNullable(claim), window,
                prior.lastPick, left);
    }

    private static Claim refresh(Claim claim, Member member) {
        Candidate spot = claim.spot;
        for (Candidate seen : member.candidates)
            if (seen.cell.equals(spot.cell) && seen.observed >= spot.observed) spot = seen;
        Candidate latest = spot;
        boolean sheltered = member.threat().filter(t -> shelters(latest, t)).isPresent();
        return new Claim(latest, sheltered ? member.tick() : claim.sheltered);
    }

    /** A better candidate is deliberately not a reason to leave. */
    private static boolean holds(Claim claim, Memory prior, Member member, Map<UUID, Point> positions) {
        long tick = member.tick();
        boolean pausing = prior.window != NEVER && tick - prior.window < COVER_TICKS;
        return member.threat().isPresent() && !member.yields()
                && prior.revision == member.snapshot.planRevision()
                && usable(claim.spot, tick)
                && (claim.spot.onPoint || pausing && !member.pointOnly())
                && tick - claim.sheltered <= EXPOSED_TICKS
                && !taken(claim.spot, member, positions);
    }

    /** Someone else stands in the spot before this soldier got there. Passing by is fine. */
    private static boolean taken(Candidate spot, Member member, Map<UUID, Point> positions) {
        Point at = spot.destination();
        return squared(at, member.movement.position()) >= OCCUPIED_SQUARED
                && !clear(at, member, positions, OCCUPIED_SQUARED);
    }

    private static Optional<Candidate> pick(Member member, Memory memory, boolean mayPause,
                                            Map<UUID, Point> positions, Map<UUID, Point> spots) {
        long tick = member.tick();
        Point threat = member.threat().orElse(null);
        if (threat == null || member.yields()
                || memory.lastPick != NEVER && tick - memory.lastPick < SWITCH_TICKS)
            return Optional.empty();
        // Do not start walking to cover that the pause leaves no time to use.
        boolean pause = mayPause && !member.pointOnly()
                && (memory.window == NEVER || tick - memory.window <= COVER_TICKS - SWITCH_TICKS);
        Point goal = member.order.destination();
        double reach = distance(member.movement.position(), goal) + BACKTRACK;
        return member.candidates.stream()
                .filter(c -> usable(c, tick) && c.steps <= MAX_STEPS)
                .filter(c -> c.onPoint || pause && distance(c.destination(), goal) <= reach)
                .filter(c -> memory.left.stream().noneMatch(old -> old.cell.equals(c.cell)))
                .filter(c -> horizontalSquared(c.destination(), threat) >= MIN_THREAT_SQUARED && shelters(c, threat))
                .filter(c -> clear(c.destination(), member, positions, SPACING_SQUARED))
                .filter(c -> clear(c.destination(), member, spots, SPACING_SQUARED))
                .min(Comparator.comparingDouble((Candidate c) -> cost(c, threat, goal))
                        .thenComparingInt(c -> c.cell.x())
                        .thenComparingInt(c -> c.cell.z())
                        .thenComparingInt(c -> c.cell.y()));
    }

    private static boolean usable(Candidate spot, long tick) {
        return spot.access == Access.REACHABLE && tick - spot.observed <= OBSERVATION_TICKS;
    }

    private static boolean clear(Point at, Member member, Map<UUID, Point> squad, double limit) {
        for (Point friend : member.friends) if (squared(at, friend) < limit) return false;
        for (var other : squad.entrySet())
            if (!other.getKey().equals(member.soldier()) && squared(at, other.getValue()) < limit) return false;
        return true;
    }

    /** In blocks walked. Progress toward the order is worth half its distance. */
    private static double cost(Candidate spot, Point threat, Point goal) {
        return spot.steps + distance(spot.destination(), goal) / 2 + exposure(spot, threat);
    }

    private static boolean shelters(Candidate spot, Point threat) {
        return exposure(spot, threat) != Double.POSITIVE_INFINITY;
    }

    /**
     * A line from the cell center toward the threat enters the neighbor on its longer axis,
     * so that neighbor must be solid. Near the diagonal an open second side costs extra.
     */
    private static double exposure(Candidate spot, Point threat) {
        Point at = spot.destination();
        double x = threat.x() - at.x(), rise = threat.y() - at.y(), z = threat.z() - at.z();
        double major = Math.max(Math.abs(x), Math.abs(z)), minor = Math.min(Math.abs(x), Math.abs(z));
        if (major == 0) return Double.POSITIVE_INFINITY;
        Wall alongX = x > 0 ? spot.walls.east : spot.walls.west;
        Wall alongZ = z > 0 ? spot.walls.south : spot.walls.north;
        boolean facingX = Math.abs(x) >= Math.abs(z);
        Wall front = facingX ? alongX : alongZ, side = facingX ? alongZ : alongX;
        boolean overlooked = front == Wall.HIGH ? rise * 2 > major : rise > 1;
        if (front == Wall.NONE || overlooked) return Double.POSITIVE_INFINITY;
        double corner = minor > major * CORNER_SLOPE && side == Wall.NONE ? CORNER_COST : 0;
        return corner + (front == Wall.LOW ? LOW_COST : 0);
    }

    private static double horizontalSquared(Point a, Point b) {
        double x = a.x() - b.x(), z = a.z() - b.z();
        return x * x + z * z;
    }

    private static double squared(Point a, Point b) {
        double y = a.y() - b.y();
        return horizontalSquared(a, b) + y * y;
    }

    private static double distance(Point a, Point b) {
        return Math.sqrt(squared(a, b));
    }
}
