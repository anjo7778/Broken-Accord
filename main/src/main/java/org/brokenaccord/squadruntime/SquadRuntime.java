package org.brokenaccord.squadruntime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.coversampling.CoverSampler.Area;
import org.brokenaccord.coversampling.CoverSampler.Fill;
import org.brokenaccord.infantry.InfantryTactics;
import org.brokenaccord.infantry.InfantryTactics.Contact;
import org.brokenaccord.infantry.InfantryTactics.Pressure;
import org.brokenaccord.squadcontroller.SquadController.Front;
import org.brokenaccord.squadcontroller.SquadController.Order;
import org.brokenaccord.squadruntime.SquadSession.Actor;

import static org.brokenaccord.squadruntime.WalkingTerrain.feet;

/** Opt-in Battle adapter. One instance per trial. Only Main selects enemies and fires weapons. */
public final class SquadRuntime implements AutoCloseable {
    /** The nullable target must be the soldier's own already validated visible enemy this pass. */
    public record Input<T extends Mob>(T bot, boolean nato, int slot, Vec3 point,
                                       boolean onPoint, LivingEntity target) {}

    @FunctionalInterface
    public interface Apply<T extends Mob> {
        /** Revalidate the selected target before firing. Return whether navigation accepted a move. */
        boolean order(T bot, Vec3 destination, LivingEntity target, boolean cover, boolean repath);
    }

    public record Stats(long passes, long natoOrders, long edcOrders, long natoMoved, long edcMoved,
                        long fallbacks, long probes, long paths, long totalNanos, long maxNanos,
                        long retained, boolean closed) {}

    private final SquadSession session = new SquadSession();
    private ServerLevel level;
    private long passes, natoOrders, edcOrders, fallbacks, probes, paths, totalNanos, maxNanos;

    public SquadRuntime(ServerLevel level) {
        this.level = Objects.requireNonNull(level);
        requireServer();
    }

    private void requireServer() {
        if (level == null || !level.getServer().isSameThread())
            throw new IllegalStateException("Expected active server-thread trial");
    }

    public Stats stats() {
        return new Stats(passes, natoOrders, edcOrders, session.natoMoved(), session.edcMoved(),
                fallbacks, probes, paths, totalNanos, maxNanos, session.retained(), level == null);
    }

    @Override public void close() {
        if (level == null) return;
        requireServer();
        session.reset();
        level = null;
    }

    public <T extends Mob> void orders(long tick, int sector, BlockPos center, int radius,
                                      String state, int seconds, int tickets,
                                      List<Input<T>> inputs, Apply<T> apply) {
        requireServer();
        long start = System.nanoTime();
        Area area = area(center, radius);
        var terrain = new WalkingTerrain(area.active(), tick, this::observe);
        var live = new ArrayList<Input<T>>();
        var actors = new ArrayList<Actor>();
        for (var input : inputs) {
            T bot = input.bot;
            if (bot.level() != level || !bot.isAlive()) continue;
            live.add(input);
            var goal = point(input.point);
            if (!inside(area, goal) || !terrain.stands(feet(goal)))
                goal = point(Vec3.atBottomCenterOf(center));
            LivingEntity target = input.target;
            Optional<Contact> visible = target != null && target.level() == level && target.isAlive()
                    ? Optional.of(new Contact(target.getUUID(), point(target.position()))) : Optional.empty();
            actors.add(new Actor(bot.getUUID(), input.nato, input.slot, point(bot.position()),
                    goal, input.onPoint, visible, bot.onGround() && bot.getBbWidth() <= 1 && bot.getBbHeight() <= 2));
        }

        Map<UUID, Order> orders;
        try {
            Pressure pressure = switch (state) {
                case "Capturing" -> Pressure.CAPTURING;
                case "Contested" -> Pressure.CONTESTED;
                default -> Pressure.QUIET;
            };
            orders = session.plan(tick, new Front(sector, area, pressure, seconds, tickets), actors, terrain);
        } catch (RuntimeException rejected) {
            // Never retry application or fire twice. Drop both sides if either batch failed.
            session.reset();
            if (fallbacks == 0) com.mojang.logging.LogUtils.getLogger().warn("Squad trial rejected pass", rejected);
            orders = Map.of();
        }
        for (int i = 0; i < live.size(); i++) {
            var input = live.get(i);
            T bot = input.bot;
            Actor actor = actors.get(i);
            if (bot.level() != level || !bot.isAlive() || !actor.id().equals(bot.getUUID())) continue;
            Order order = orders.get(actor.id());
            LivingEntity target = actor.visible().isPresent() ? input.target : null;
            if (order == null || !terrain.stillSafe(feet(order.destination()))) {
                fallbacks++;
                Vec3 safe = terrain.stillSafe(feet(actor.goal())) ? vector(actor.goal()) : bot.position();
                apply.order(bot, safe, target, false, true);
                continue;
            }
            boolean accepted = apply.order(bot, vector(order.destination()), target,
                    order.takingCover(), order.requestRepath());
            if (input.nato) natoOrders++;
            else edcOrders++;
            session.consumed(actor, order, accepted);
            if (target == null) order.watch().ifPresent(p -> bot.getLookControl().setLookAt(p.x(), p.y(), p.z()));
        }
        passes++;
        probes += terrain.probes();
        paths += terrain.paths();
        long elapsed = System.nanoTime() - start;
        totalNanos += elapsed;
        maxNanos = Math.max(maxNanos, elapsed);
    }

    private Area area(BlockPos center, int radius) {
        var border = level.getWorldBorder();
        Bounds world = Bounds.fromWorld(border.getMinX(), border.getMinZ(), border.getMaxX(), border.getMaxZ(),
                level.getMinBuildHeight(), level.getMaxBuildHeight());
        int x = center.getX(), y = center.getY(), z = center.getZ();
        // Includes both deployment lines plus the local search margin. Loaded cells only.
        var min = new Point(Math.max(x - 32, world.min().x()), Math.max(y - 12, world.min().y()),
                Math.max(z - 32, world.min().z()));
        var max = new Point(Math.min(x + 32, world.max().x()), Math.min(y + 12, world.max().y()),
                Math.min(z + 32, world.max().z()));
        return new Area(new Bounds(min, max), new Point(x, y, z), radius);
    }

    private static boolean inside(Area area, InfantryTactics.Point point) {
        Point center = area.center();
        return Math.abs(point.y() - center.y()) <= BattlefieldPlan.CAPTURE_HEIGHT
                && Math.hypot(point.x() - center.x() - 0.5, point.z() - center.z() - 0.5) <= area.radius();
    }

    private Optional<Fill> observe(Point p) {
        var chunk = level.getChunkSource().getChunkNow(p.x() >> 4, p.z() >> 4);
        if (chunk == null) return Optional.empty();
        var pos = new BlockPos(p.x(), p.y(), p.z());
        var state = chunk.getBlockState(pos);
        if (!state.getFluidState().isEmpty() || EntityType.PILLAGER.isBlockDangerous(state)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.MOVING_PISTON)
                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.CACTUS))
            return Optional.of(Fill.UNSAFE);
        if (state.isAir()) return Optional.of(Fill.CLEAR);
        // No world, entity or chunk access from block shape callbacks.
        return Optional.of(state.canOcclude() && state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, pos)
                ? Fill.SOLID : Fill.UNSAFE);
    }

    private static InfantryTactics.Point point(Vec3 p) {
        return new InfantryTactics.Point(p.x, p.y, p.z);
    }

    private static Vec3 vector(InfantryTactics.Point p) {
        return new Vec3(p.x(), p.y(), p.z());
    }
}
