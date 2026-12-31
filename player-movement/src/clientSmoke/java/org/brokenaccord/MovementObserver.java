package org.brokenaccord;

import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.smoke.gunplay.MovementRifle;

/** Passive integrated-server observations. Only immutable samples cross to the renderer. */
public final class MovementObserver {
    record Sample(long tick, Vec3 position, Pose pose, double height, float eye, boolean sprint,
                  boolean crouch, float aim, int rounds, int bullets, int still, float health,
                  int lowTicks, int standingTicks) {
        boolean upright() { return pose == Pose.STANDING && !sprint && !crouch && height > 1.7; }
        boolean low() { return height < 1.2 && eye < 1.2; }
    }

    private final MinecraftServer server;
    private final UUID owner;
    private final MovementRifle rifle;
    private final View deployed;
    private ServerPlayer original;
    private Battle battle;
    private ItemStack supply;
    private int slot, ammoSlot, bullets;
    private boolean aimedShot;
    volatile Sample latest;
    volatile Throwable failure;

    MovementObserver(MinecraftServer server, UUID owner, MovementRifle rifle, View deployed) {
        this.server = server;
        this.owner = owner;
        this.rifle = rifle;
        this.deployed = deployed;
    }

    static void checkView(View v) {
        require(v.stage() == Stage.ACTIVE && v.role() == Role.NATO && v.objective() != null
                && !v.spectatorCamera() && v.ragdoll() && v.route().size() == 2
                && "M4A1 / bow fallback".equals(v.natoWeapon()) && "AK-47 / bow fallback".equals(v.edcWeapon())
                && new Settings(1, 30, 120).equals(v.settings()) && !v.allows(Action.SUPPLY)
                && v.allows(Action.END), "NATO demo, settings or kit changed");
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void projectile(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !server.isSameThread() || event.loadedFromDisk()
                || !(event.getEntity() instanceof Projectile shot) || !(shot.getOwner() instanceof ServerPlayer shooter)
                || !owner.equals(shooter.getUUID())) return;
        try {
            require(shooter == original && shot.level() == server.overworld() && shot.tickCount == 0
                    && shot.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet"),
                    "Unexpected owner projectile");
            float aim = rifle.aim(shooter);
            aimedShot = aim >= 0.85f;
            BrokenAccord.LOG.info("BA_CLIENT MOVEMENT BULLET tick={} id={} owner={} aim={} pos={} eye={}",
                    server.getTickCount(), shot.getId(), owner, aim, shot.position(), shooter.getEyePosition());
            require(++bullets == 1 && aimedShot, "Extra or unaimed shot");
        } catch (RuntimeException | LinkageError e) { failure = e; }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void post(ServerTickEvent.Post event) {
        if (event.getServer() != server || failure != null) return;
        try { latest = observe(); }
        catch (RuntimeException | LinkageError e) { failure = e; }
    }

    private Sample observe() {
        var p = server.getPlayerList().getPlayer(owner);
        require(server.isSameThread() && server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && p != null && server.isSingleplayerOwner(p.getGameProfile()) && p.serverLevel() == server.overworld()
                && p.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && p.isAlive() && !p.isPassenger()
                && !p.isInWater() && !p.isFallFlying(), "Lost the live owner");
        var active = BrokenAccord.battle;
        require(active != null && active.level == p.serverLevel() && active.team(p) == Side.NATO
                && active.playerDeaths == 0 && active.weapons.available() && active.weapons.fallbacks == 0
                && active.weapons.arrows == 0, "Lost team, player or rifle profile");
        var inv = p.getInventory();
        var previous = latest;
        if (previous == null) {
            require(server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource, "Expected flat demo");
            var counters = BrokenAccord.profileCounters(p.serverLevel());
            require(counters.get("matchId") == 1 && counters.get("botsPerSide") == 1, "Unexpected battle");
            original = p;
            battle = active;
            slot = inv.selected;
            for (int i = 0; i < inv.items.size(); i++) {
                var stack = inv.getItem(i);
                if (stack.isEmpty() || i == slot) continue;
                require(supply == null && stack.getCount() == 30
                        && BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals("tacz"), "Reserve issue");
                supply = stack.copy();
                ammoSlot = i;
            }
            require(supply != null && rifle.rounds(p.getMainHandItem()) == 30 && bullets == 0, "Initial kit");
            BrokenAccord.LOG.info("BA_CLIENT MOVEMENT ISSUE owner={} match=1 role=NATO survival=true bots=1 gun=tacz:m4a1 slot={} rounds=30 reserve=30",
                    owner, slot);
        }
        require(p == original && active == battle && slot == inv.selected
                && ItemStack.matches(supply, inv.getItem(ammoSlot))
                && inv.items.stream().filter(s -> !s.isEmpty()).count() == 2, "Player, slots or ammunition changed");
        long tick = server.getTickCount();
        if (previous == null || tick % 5 == 0) {
            var reply = BattleMenu.handle(server, owner, null, Action.READ, null);
            require(reply.accepted() && reply.view().freeSlots() == deployed.freeSlots()
                    && reply.view().route().equals(deployed.route()), "Deployment changed");
            checkView(reply.view());
        }
        int rounds = rifle.rounds(p.getMainHandItem());
        require(rounds == 30 - bullets && (bullets == 0 || aimedShot), "Round and projectile mismatch");
        int still = 0;
        if (previous != null) {
            double displacement = p.position().subtract(previous.position()).horizontalDistance();
            require(displacement < 3.0, "Large movement discontinuity");
            if (displacement < 0.002) still = previous.still() + 1;
        }
        double height = p.getBoundingBox().getYsize();
        int low = previous == null ? 0 : previous.lowTicks();
        int standing = previous == null ? 0 : previous.standingTicks();
        if (height < 1.2 && p.getEyeHeight() < 1.2) low++;
        if (height > 1.7 && p.getEyeHeight() > 1.5 && p.getPose() == Pose.STANDING && !p.isCrouching()) standing++;
        return new Sample(tick, p.position(), p.getPose(), height, p.getEyeHeight(),
                p.isSprinting(), p.isCrouching(), rifle.aim(p), rounds, bullets, still, p.getHealth(), low, standing);
    }

    void abort() {
        if (battle == null || battle != BrokenAccord.battle) return;
        var read = BattleMenu.handle(server, owner, null, Action.READ, null);
        if (read.accepted() && read.view().allows(Action.END))
            require(BattleMenu.handle(server, owner, read.view(), Action.END, read.view().settings()).accepted(),
                    "Failed to stop movement demo");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("Movement observer: " + message);
    }
}
