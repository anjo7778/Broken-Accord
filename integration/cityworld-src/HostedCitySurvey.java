package org.brokenaccord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

/** Static, loaded-surface discovery only. Never resolves or reserves a live spawn. */
final class HostedCitySurvey {
    enum Status { CANDIDATE, EXPOSED, NO_ROUTE, INCOMPLETE, MISMATCH }
    record Cell(Side side, int slot, BlockPos proposed, BlockPos feet, String support,
                boolean occupied, boolean duplicate, int pathSteps) {}
    record Approach(Side side, int number, List<BlockPos> points) {}
    record Site(int index, BlockPos center, Direction forward, int radius,
                List<Cell> cells, List<Approach> approaches, String terrain, List<String> witness) {}
    record Sight(int index, Side side, int slot, String objective, List<String> opponents) {
        boolean exposed() { return objective.equals("open") || opponents.contains("open"); }
    }
    record Route(String id, List<Site> sectors, List<BlockPos> transfer, List<Sight> sights, String digest) {
        long exposed() { return sights.stream().filter(Sight::exposed).count(); }
    }
    record Report(String phase, long seed, BlockPos spawn, BlockPos owner, long elapsedMs,
                  List<ChunkPos> loaded, List<ChunkPos> unknown, Status status,
                  String reason, Optional<Route> route) {}
    private record Surface(BlockPos feet, String support, boolean clear, String blocks) {}
    private final MinecraftServer server;
    private final UUID owner;
    private final HostedCityWorld.Identity identity;
    private final long entered;
    private final String phase;
    private final Optional<Route> reference;
    private final ChunkPos center;
    private final List<ChunkPos> loaded = new ArrayList<>();
    private final Deque<ChunkPos> waiting = new ArrayDeque<>();
    private final Map<Long, Surface> ground = new HashMap<>();
    private List<BlockPos> starts;
    private int tries, cursor;
    private Route openControl;
    private boolean complete;

    private HostedCitySurvey(MinecraftServer server, HostedCityWorld.Identity identity, String phase,
                             long entered, Optional<Route> reference) {
        this.server = server;
        this.identity = identity;
        this.phase = phase;
        this.entered = entered;
        this.reference = reference;
        this.owner = server.getPlayerList().getPlayers().getFirst().getUUID();
        center = new ChunkPos(identity.spawn());
        var chunks = new ArrayList<ChunkPos>();
        for (int x = -4; x <= 4; x++)
            for (int z = -4; z <= 4; z++) chunks.add(new ChunkPos(center.x + x, center.z + z));
        chunks.sort(Comparator.comparingInt(p -> square(p.x - center.x) + square(p.z - center.z)));
        waiting.addAll(chunks);
    }

    static HostedCitySurvey begin(MinecraftServer server, HostedCityWorld.Identity identity, String phase,
                                  long enteredNanos, Optional<Route> reference) {
        if (!server.isSameThread() || !Set.of("FIRST", "RECOVERY", "CONTROL").contains(phase)
                || phase.equals("FIRST") && reference.isPresent()) throw new IllegalArgumentException("survey phase");
        return new HostedCitySurvey(server, identity, phase, enteredNanos, reference);
    }

    private static int square(int n) { return n * n; }
    private long elapsed() { return (System.nanoTime() - entered) / 1_000_000; }
    private Surface surface(BlockPos pos) { return ground.get(ChunkPos.asLong(pos.getX(), pos.getZ())); }

    Optional<Report> tick(MinecraftServer active) throws Exception {
        if (complete) throw new IllegalStateException("completed survey reused");
        var level = active.overworld();
        var player = active.getPlayerList().getPlayer(owner);
        if (active != server || !active.isSameThread() || !active.isRunning() || active.isPublished()
                || active.getPlayerCount() != 1 || player == null || !player.isAlive() || player.level() != level
                || !active.isSingleplayerOwner(player.getGameProfile()) || BrokenAccord.battle != null
                || level.getSeed() != HostedCityWorld.SEED
                || !identity.generator().equals(level.getChunkSource().getGenerator().getClass().getName()))
            throw new IllegalStateException("survey session changed");
        if (elapsed() >= 117_000) return finish(Status.INCOMPLETE, "budget", null);
        if (starts == null) {
            if (!waiting.isEmpty() && elapsed() < 90_000 && tries++ < 720) {
                ChunkPos pos = waiting.removeFirst();
                LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
                if (chunk == null) waiting.addLast(pos);
                else {
                    loaded.add(pos);
                    scan(chunk);
                }
                return Optional.empty();
            }
            starts = ground.values().stream().filter(Surface::clear).map(Surface::feet)
                    .filter(p -> Math.abs(p.getY() - identity.spawn().getY()) <= 10)
                    .sorted(Comparator.<BlockPos>comparingDouble(p -> p.distSqr(identity.spawn()))
                            .thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ))
                    .toList();
        }
        if (reference.isPresent()) {
            Route first = reference.get();
            for (Site sector : first.sectors()) {
                int sample = 0;
                for (int f = -20; f <= 20; f++) for (int w = -9; w <= 9; w++) {
                    BlockPos p = sector.center().relative(sector.forward(), f).relative(sector.forward().getClockWise(), w);
                    if (surface(p) == null || !level.hasChunkAt(p))
                        return finish(Status.INCOMPLETE, "unloaded-" + coord(p), null);
                    if (!sector.witness().get(sample++).equals(witness(surface(p))))
                        return finish(Status.MISMATCH, "surface-" + coord(p), null);
                }
                var connected = distances(sector.center(), sector.forward());
                for (var cell : sector.cells()) {
                    if (connected.getOrDefault(cell.feet(), -1) != cell.pathSteps())
                        return finish(Status.MISMATCH, "distance-" + coord(cell.feet()), null);
                }
            }
            // Reuse the exact FIRST coordinates. A moving actor can occupy an otherwise identical pad.
            var observed = measure(first.sectors(), first.transfer());
            for (int i = 0; i < observed.sights().size(); i++) {
                var ray = observed.sights().get(i);
                if (!ray.equals(first.sights().get(i))) {
                    BrokenAccord.LOG.info("BA_CLIENT CITY_CHANGED phase={} sector={} side={} slot={} objective={} opposite={}",
                            phase, ray.index(), ray.side(), ray.slot(), ray.objective(), String.join("_", ray.opponents()));
                    return finish(Status.MISMATCH, "changed-eye-ray", null);
                }
            }
            if (!observed.digest().equals(first.digest())) return finish(Status.MISMATCH, "changed-layout", null);
            return reportRoute(observed);
        }
        // A later phase cannot turn an empty first search into an accepted replacement.
        if (!phase.equals("FIRST")) return finish(Status.NO_ROUTE, "no-first-route", null);
        long stop = System.nanoTime() + 5_000_000L;
        for (int count = 0; count < 64 && cursor < starts.size() && elapsed() < 113_000; count++) {
            var a = starts.get(cursor++);
            for (var facing : List.of(Direction.SOUTH, Direction.EAST, Direction.NORTH, Direction.WEST)) {
                var route = candidate(a, facing);
                if (route == null) continue;
                if (route.exposed() == 0) return reportRoute(route);
                if (openControl == null || route.exposed() < openControl.exposed()) openControl = route;
            }
            if (System.nanoTime() >= stop) break;
        }
        if (cursor < starts.size() && elapsed() < 113_000) return Optional.empty();
        if (openControl != null) return reportRoute(openControl);
        if (cursor < starts.size()) return finish(Status.INCOMPLETE, "surface-budget", null);
        return finish(waiting.isEmpty() ? Status.NO_ROUTE : Status.INCOMPLETE, "no-surface-pair", null);
    }

    private void scan(LevelChunk chunk) {
        var level = server.overworld();
        var base = chunk.getPos();
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
            int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            var p = new BlockPos(base.getMinBlockX() + x, top + 1, base.getMinBlockZ() + z);
            var floor = chunk.getBlockState(p.below());
            boolean clear = !level.isOutsideBuildHeight(p.above()) && !level.isOutsideBuildHeight(p.below())
                    && floor.getFluidState().isEmpty() && !floor.is(Blocks.MAGMA_BLOCK) && !floor.is(Blocks.CAMPFIRE)
                    && !floor.is(Blocks.SOUL_CAMPFIRE) && !floor.is(Blocks.CACTUS) && !floor.is(Blocks.POWDER_SNOW)
                    && floor.isFaceSturdy(level, p.below(), Direction.UP)
                    && chunk.getBlockState(p).isAir() && chunk.getBlockState(p.above()).isAir();
            ground.put(ChunkPos.asLong(p.getX(), p.getZ()),
                    new Surface(p, BuiltInRegistries.BLOCK.getKey(floor.getBlock()).toString(), clear,
                            floor + "/" + chunk.getBlockState(p) + "/" + chunk.getBlockState(p.above())));
        }
    }

    private static int along(BlockPos p, BlockPos origin, Direction axis) {
        return (p.getX() - origin.getX()) * axis.getStepX() + (p.getZ() - origin.getZ()) * axis.getStepZ();
    }

    // Search only measured surface cells on the same floor. Do not infer jump or door access.
    private List<BlockPos> walk(BlockPos start, BlockPos goal, Direction toward, Set<BlockPos> banned) {
        var pending = new ArrayDeque<BlockPos>();
        var parent = new HashMap<BlockPos, BlockPos>();
        var directions = List.of(toward, toward.getClockWise(), toward.getCounterClockWise(), toward.getOpposite());
        if (!clear(start) || !clear(goal) || start.getY() != goal.getY()) return List.of();
        pending.add(start);
        parent.put(start, start);
        int distance = along(goal, start, toward);
        while (!pending.isEmpty()) {
            var at = pending.removeFirst();
            if (at.equals(goal)) {
                var path = new ArrayList<BlockPos>();
                for (var pos = goal; !pos.equals(start); pos = parent.get(pos)) path.add(pos);
                path.add(start);
                Collections.reverse(path);
                return List.copyOf(path);
            }
            for (var d : directions) {
                var pos = at.relative(d);
                int f = along(pos, start, toward);
                if (f < -2 || f > distance + 2 || Math.abs(along(pos, goal, toward.getClockWise())) > 8
                        || parent.containsKey(pos) || banned.contains(pos) || !clear(pos) || drop(pos)) continue;
                parent.put(pos, at);
                pending.addLast(pos);
            }
        }
        return List.of();
    }

    private static List<BlockPos> turns(List<BlockPos> path) {
        var result = new ArrayList<BlockPos>();
        for (int i = 0; i < path.size(); i++) {
            if (i == 0 || i + 1 == path.size() ||
                    !path.get(i).subtract(path.get(i-1)).equals(path.get(i+1).subtract(path.get(i))))
                result.add(path.get(i));
        }
        return List.copyOf(result);
    }

    private boolean approaches(List<Approach> paths, Side side, BlockPos start, BlockPos goal, Direction forward) {
        Direction toward = side == Side.NATO ? forward : forward.getOpposite();
        var direct = walk(start, goal, toward, Set.of());
        if (direct.isEmpty()) return false;
        var banned = new HashSet<BlockPos>();
        for (var at : direct) {
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                BlockPos p = at.offset(dx, 0, dz);
                if (p.distSqr(start) > 4 && p.distSqr(goal) > 36) banned.add(p);
            }
        }
        var alternate = walk(start, goal, toward, banned);
        if (alternate.isEmpty() || direct.equals(alternate)) return false;
        var first = turns(direct);
        var second = turns(alternate);
        // Keep every turn and reject routes outside the camera budget.
        if (first.size() > 7 || second.size() > 7) return false;
        paths.add(new Approach(side, 1, first));
        paths.add(new Approach(side, 2, second));
        return true;
    }

    private Route candidate(BlockPos a, Direction facing) throws Exception {
        var b = a.relative(facing, 32);
        if (!clear(a) || !clear(b) || drop(a) || drop(b)) return null;
        // After finding an open-street control, prefer routes with cover at both fronts.
        for (BlockPos objective : List.of(a, b)) {
            if (!clear(objective.relative(facing, -13)) || !clear(objective.relative(facing, 13))) return null;
            if (openControl != null) {
                boolean open = true;
                for (int f = -12; f <= 12; f++) if (!clear(objective.relative(facing, f))) {
                    open = false;
                    break;
                }
                if (open) return null;
            }
        }
        Site first = site(1, a, facing);
        if (first == null) return null;
        Site second = site(2, b, facing);
        if (second == null) return null;
        List<BlockPos> transfer = turns(walk(a, b, facing, Set.of()));
        if (transfer.isEmpty()) return null;
        return measure(List.of(first, second), transfer);
    }

    // Use the real level collision shapes only after proving the entire rectangular
    // envelope plus one cell around the planned endpoints is still resident.
    private String obstruction(BlockPos from, BlockPos to) {
        var hit = server.overworld().clip(new net.minecraft.world.level.ClipContext(
                net.minecraft.world.phys.Vec3.atBottomCenterOf(from).add(0, 1.62, 0),
                net.minecraft.world.phys.Vec3.atBottomCenterOf(to).add(0, 1.62, 0),
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()));
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS ? "open" : coord(hit.getBlockPos());
    }

    private Route measure(List<Site> sites, List<BlockPos> transfer) throws Exception {
        var rays = new ArrayList<Sight>();
        var stable = new StringBuilder();
        for (Site site : sites) {
            stable.append(site.index()).append(site.forward()).append(coord(site.center())).append(site.terrain());
            for (var path : site.approaches()) stable.append(path);
            for (var cell : site.cells()) {
                stable.append(cell.side()).append(cell.slot()).append("/").append(cell.pathSteps()).append("/").append(coord(cell.proposed())).append(coord(cell.feet()));
                var obstacles = new ArrayList<String>();
                for (var opposite : site.cells()) if (cell.side() != opposite.side())
                    obstacles.add(obstruction(cell.feet(), opposite.feet()));
                var sight = new Sight(site.index(), cell.side(), cell.slot(), obstruction(cell.feet(), site.center()),
                        List.copyOf(obstacles));
                rays.add(sight);
                stable.append(sight);
            }
        }
        return new Route("modern-01", List.copyOf(sites), List.copyOf(transfer), List.copyOf(rays),
                digest(stable.append(transfer).toString()));
    }

    private Optional<Report> reportRoute(Route route) {
        boolean open = route.sights().stream().anyMatch(Sight::exposed);
        return finish(open ? Status.EXPOSED : Status.CANDIDATE,
                open ? "static-exposure-reject" : "static-review-only", route);
    }

    private boolean clear(BlockPos pos) {
        var s = surface(pos);
        return s != null && s.clear() && s.feet().equals(pos);
    }

    private boolean drop(BlockPos pos) {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            var next = surface(pos.relative(d));
            if (next == null || next.feet().getY() < pos.getY() - 1) return true;
        }
        return false;
    }

    // Reverse search once per site, keeping every footstep and all drop probes in its witness rectangle.
    private Map<BlockPos, Integer> distances(BlockPos center, Direction facing) {
        Map<BlockPos, Integer> found = new HashMap<>();
        var pending = new ArrayDeque<BlockPos>();
        pending.add(center);
        found.put(center, 0);
        while (!pending.isEmpty()) {
            var at = pending.removeFirst();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                var next = at.relative(d);
                if (Math.abs(along(next, center, facing)) > 19
                        || Math.abs(along(next, center, facing.getClockWise())) > 8
                        || found.containsKey(next) || !clear(next) || drop(next)) continue;
                found.put(next, found.get(at) + 1);
                pending.addLast(next);
            }
        }
        return found;
    }

    private boolean occupied(BlockPos feet) {
        return !server.overworld().getEntitiesOfClass(LivingEntity.class,
                new AABB(feet).expandTowards(0, 1, 0), LivingEntity::isAlive).isEmpty();
    }

    private Site site(int index, BlockPos center, Direction facing) throws Exception {
        var connected = distances(center, facing);
        var reserved = new HashSet<BlockPos>();
        var cells = new ArrayList<Cell>();
        var approaches = new ArrayList<Approach>();
        for (Side side : List.of(Side.NATO, Side.EDC)) {
            int sign = side == Side.NATO ? -1 : 1;
            for (int slot = -1; slot < 8; slot++) {
                int cell = slot == -1 ? 2 : slot;
                var proposed = center.relative(facing, sign * (13 + 2 * (cell / 5)))
                        .relative(facing.getClockWise(), (cell % 5 - 2) * 2);
                var start = surface(proposed);
                if (start == null) return null;
                boolean duplicate = reserved.contains(proposed);
                Surface chosen = null;
                for (var p : BlockPos.withinManhattan(proposed, 4, 4, 4)) {
                    if (!connected.containsKey(p) || reserved.contains(p)) continue;
                    chosen = surface(p);
                    break;
                }
                if (chosen == null || slot == -1 && !chosen.feet().equals(proposed)) return null;
                reserved.add(chosen.feet());
                cells.add(new Cell(side, slot, proposed, chosen.feet(), chosen.support(), occupied(proposed), duplicate, connected.get(chosen.feet())));
                if (slot == -1 && !approaches(approaches, side, chosen.feet(), center, facing)) return null;
            }
        }
        List<String> cellsSeen = new ArrayList<>();
        for (int f = -20; f <= 20; f++) for (int w = -9; w <= 9; w++) {
            var pos = center.relative(facing, f).relative(facing.getClockWise(), w);
            var s = surface(pos);
            if (s == null || !server.overworld().hasChunkAt(pos)) return null;
            cellsSeen.add(witness(s));
        }
        return new Site(index, center, facing, 6, List.copyOf(cells), List.copyOf(approaches), digest(cellsSeen.toString()), List.copyOf(cellsSeen));
    }

    private static String witness(Surface s) {
        return coord(s.feet()) + "/" + s.blocks() + "/" + s.clear();
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String coord(BlockPos p) { return p.getX() + "," + p.getY() + "," + p.getZ(); }

    private Optional<Report> finish(Status status, String reason, Route route) {
        complete = true;
        var result = new Report(phase, HostedCityWorld.SEED, identity.spawn(), identity.feet(), elapsed(),
                List.copyOf(loaded), List.copyOf(waiting), status, reason, Optional.ofNullable(route));
        BrokenAccord.LOG.info("BA_CLIENT CITY_SCAN phase={} status={} reason={} seed={} spawn={} owner={} bounds={},{},{},{} ms={} loaded={} unknown={} route={} digest={}",
                phase, status, reason, result.seed(), coord(result.spawn()), coord(result.owner()), center.x - 4,
                center.z - 4, center.x + 4, center.z + 4, result.elapsedMs(), loaded.size(), waiting.size(),
                route == null ? "none" : route.id(), route == null ? "none" : route.digest());
        for (ChunkPos p : loaded) BrokenAccord.LOG.info("BA_CLIENT CITY_CHUNK phase={} at={},{} loaded=true", phase, p.x, p.z);
        for (ChunkPos p : waiting) BrokenAccord.LOG.info("BA_CLIENT CITY_CHUNK phase={} at={},{} loaded=false", phase, p.x, p.z);
        if (route != null) for (Site sector : route.sectors()) {
            BrokenAccord.LOG.info("BA_CLIENT CITY_SECTOR phase={} route={} sector={} center={} facing={} radius={} terrain={}",
                    phase, route.id(), sector.index(), coord(sector.center()), sector.forward(), sector.radius(), sector.terrain());
            for (Cell cell : sector.cells()) {
                boolean proposedOccupied = occupied(cell.proposed());
                boolean plannedOccupied = occupied(cell.feet());
                var end = surface(cell.feet());
                BrokenAccord.LOG.info("BA_CLIENT CITY_CELL phase={} route={} sector={} side={} slot={} proposed={} planned={} plannedSupport={} plannedHeadroom={} proposedOccupied={} plannedOccupied={} proposedDuplicate={} proposedDrop={} plannedDrop={} objectiveSteps={} mode=PLANNED",
                        phase, route.id(), sector.index(), cell.side(), cell.slot(), coord(cell.proposed()),
                        coord(cell.feet()), end.support(), end.clear(), proposedOccupied, plannedOccupied,
                        cell.duplicate(), drop(cell.proposed()), drop(cell.feet()), cell.pathSteps());
                if (cell.occupied() != proposedOccupied || plannedOccupied)
                    BrokenAccord.LOG.info("BA_CLIENT CITY_OCCUPANCY phase={} sector={} side={} slot={} proposed={} planned={} initialProposed={} proposedNow={} plannedNow={}",
                            phase, sector.index(), cell.side(), cell.slot(), coord(cell.proposed()), coord(cell.feet()),
                            cell.occupied(), proposedOccupied, plannedOccupied);
            }
            for (Approach path : sector.approaches()) for (int i = 0; i < path.points().size(); i++)
                BrokenAccord.LOG.info("BA_CLIENT CITY_POINT phase={} route={} sector={} side={} approach={} ordinal={} feet={} mode=PLANNED",
                        phase, route.id(), sector.index(), path.side(), path.number(), i, coord(path.points().get(i)));
        }
        if (route != null) {
            for (int i = 0; i < route.transfer().size(); i++)
                BrokenAccord.LOG.info("BA_CLIENT CITY_TRANSFER phase={} route={} ordinal={} feet={} mode=PLANNED",
                        phase, route.id(), i, coord(route.transfer().get(i)));
            for (var sight : route.sights())
                BrokenAccord.LOG.info("BA_CLIENT CITY_SIGHT phase={} route={} sector={} side={} slot={} eye=1.62 objective={} oppositeOwner={} oppositeBots={} exposed={}",
                        phase, route.id(), sight.index(), sight.side(), sight.slot(), sight.objective(),
                        sight.opponents().getFirst(), String.join("_", sight.opponents().subList(1, 9)), sight.exposed());
        }
        return Optional.of(result);
    }
}
