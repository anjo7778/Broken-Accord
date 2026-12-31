package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.smoke.control.HostedRagdollControl;

/** Only the disposable control job. Two matched subjects outside the empty scored roster. */
public final class HostedControlScene {
    private final MinecraftServer server;
    private final UUID owner;
    private final HostedRagdollControl control;
    private final CompletableFuture<Void> configured;
    private CompletableFuture<Void> placement, damage, cleanup;
    // Accessed only on the integrated server thread.
    private Battle battle;
    private Pillager vanilla;
    private Soldier soldier;

    public HostedControlScene(Minecraft mc, HostedRagdollControl control) throws IOException {
        server = mc.getSingleplayerServer();
        this.control = control;
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && Boolean.getBoolean("brokenaccord.expectCompat")
                && "true".equals(System.getenv("GITHUB_ACTIONS")) && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("BA_RAGDOLL_CONTROL")) && !"true".equals(System.getenv("BA_LATE_OBSERVATION"))
                && server != null && mc.player != null && mc.player.isSpectator()
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo")),
                "Expected private control home");
        owner = mc.player.getUUID();
        configured = server.submit(this::start);
    }

    private ServerPlayer viewer() {
        require(server.isSameThread() && server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource, "Lost private demo");
        var p = server.getPlayerList().getPlayer(owner);
        require(p != null && p.isSpectator() && p.level() == server.overworld()
                && server.isSingleplayerOwner(p.getGameProfile()), "Expected sole spectator");
        return p;
    }

    private void start() {
        var source = viewer().createCommandSourceStack().withSuppressedOutput();
        require(BrokenAccord.battle == null && BrokenAccord.lastRound(server.overworld()).isEmpty(), "Not a fresh demo");
        try {
            var commands = server.getCommands().getDispatcher();
            require(commands.execute("ba sector 6", source) == 1 && commands.execute("ba start 0 30 30", source) == 1,
                    "Empty roster setup failed");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException("Control commands unavailable", e);
        }
        battle = BrokenAccord.battle;
        validate();
    }

    private void validate() {
        viewer();
        var counters = BrokenAccord.profileCounters(server.overworld());
        require(battle != null && battle == BrokenAccord.battle && !battle.closed && battle.round.sectors == 1
                && battle.players.isEmpty() && battle.watchers.contains(owner)
                && counters.getOrDefault("matchId", -1L) == 1 && counters.get("botsPerSide") == 0
                && counters.get("liveSoldiers") == 0 && counters.get("soldierDeaths") == 0, "Unexpected control battle");
    }

    public boolean configured() {
        if (!configured.isDone()) return false;
        configured.join();
        return true;
    }

    public void place() {
        require(placement == null, "Duplicate placement");
        placement = server.submit(this::spawn);
    }

    private void spawn() {
        validate();
        var level = battle.level;
        var center = battle.front().center();
        var forward = battle.front().forward();
        var a = center.relative(forward, -5);
        var b = center.relative(forward, 5);
        checkSpace(a);
        checkSpace(b);
        vanilla = EntityType.PILLAGER.create(level);
        soldier = new Soldier(battle, Side.EDC);
        require(vanilla != null, "Missing vanilla control");
        vanilla.setCustomName(soldier.getCustomName());
        vanilla.setCustomNameVisible(true);
        vanilla.setItemSlot(EquipmentSlot.HEAD, soldier.getItemBySlot(EquipmentSlot.HEAD).copy());
        placeAt(vanilla, a);
        placeAt(soldier, b);
        control.subjects(vanilla, soldier);
    }

    private void checkSpace(BlockPos pos) {
        var level = battle.level;
        require(level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
                && level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                && level.isEmptyBlock(pos) && level.isEmptyBlock(pos.above()), "Unsafe control column");
    }

    private void placeAt(Pillager actor, BlockPos feet) {
        actor.setNoAi(true);
        actor.setCanJoinRaid(false);
        actor.setCanPickUpLoot(false);
        actor.setPersistenceRequired();
        actor.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
        actor.setDropChance(EquipmentSlot.HEAD, 0);
        actor.setDropChance(EquipmentSlot.MAINHAND, 0);
        var pos = Vec3.atBottomCenterOf(feet);
        float yaw = viewer().getYRot() + 180;
        actor.moveTo(pos.x, pos.y, pos.z, yaw, 0);
        actor.setYHeadRot(yaw);
        actor.setYBodyRot(yaw);
        require(battle.level.noCollision(actor.getBoundingBox()) && battle.level.addFreshEntity(actor),
                "Could not place control subject");
    }

    /** One server decision and one lethal source for both victims. No combat commands or AI ticks. */
    private void pairedHit() {
        validate();
        if (!control.ready()) return;
        var source = battle.level.damageSources().generic();
        boolean a = vanilla.hurt(source, 100);
        boolean b = soldier.hurt(source, 100);
        require(a && b, "Control damage refused");
    }

    public boolean tick(Minecraft mc) throws IOException {
        if (placement.isDone()) {
            placement.join();
            if (damage == null && control.ready()) damage = server.submit(this::pairedHit);
        }
        if (damage != null && damage.isDone()) damage.join();
        if (control.tick(mc)) return true;
        if (!closeAsync().isDone()) return true;
        cleanup.join();
        placement.join();
        if (damage != null) damage.join();
        return false;
    }

    public CompletableFuture<Void> closeAsync() {
        if (cleanup == null) cleanup = server.submit(this::discardPair);
        return cleanup;
    }

    private void discardPair() {
        for (Pillager actor : new Pillager[] {vanilla, soldier}) {
            if (actor == null) continue;
            if (!actor.isRemoved()) actor.discard();
            require(actor.isRemoved() && server.overworld().getEntity(actor.getUUID()) == null, "Control subject leaked");
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
