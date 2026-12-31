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
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.brokenaccord.smoke.control.HostedCombatObservation;

/** One actor and one owner in a disposable private world. No scripted damage or health edits. */
public final class HostedCombatScene {
    private record Identity(int id, UUID uuid) {}
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean soldier;
    private final CompletableFuture<Vec3> setup;
    private CompletableFuture<Identity> placed;
    private CompletableFuture<Void> cleanup;
    private volatile boolean confirmed;

    // Server thread only.
    private Battle battle;
    private Pillager subject;
    private ServerPlayer player;
    private Vec3 origin;
    private Double resistance;

    public HostedCombatScene(Minecraft mc) throws IOException {
        server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        String mode = System.getenv("BA_RAGDOLL_COMBAT");
        soldier = "soldier".equals(mode);
        require((soldier || "vanilla".equals(mode)) && Boolean.getBoolean("brokenaccord.clientSmoke")
                && Boolean.getBoolean("brokenaccord.expectCompat") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT")) && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE")) && "false".equals(System.getenv("BA_RAGDOLL_CONTROL"))
                && "false".equals(System.getenv("BA_LATE_OBSERVATION")) && server != null && mc.player != null
                && mc.gameDirectory.toPath().toRealPath().equals(home)
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-isolated-")
                && server.getWorldPath(LevelResource.ROOT).toRealPath().equals(home.resolve("saves/Broken Accord Demo")),
                "Outside private combat trial");
        owner = mc.player.getUUID();
        setup = server.submit(this::start);
    }

    private void checkPlayer() {
        require(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && server.getPlayerCount() == 1 && "Broken Accord Demo".equals(server.getWorldData().getLevelName())
                && server.overworld().getChunkSource().getGenerator() instanceof FlatLevelSource
                && player != null && server.getPlayerList().getPlayer(owner) == player && player.isAlive()
                && server.isSingleplayerOwner(player.getGameProfile()) && player.level() == server.overworld()
                && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "Lost private Survival owner");
    }

    private void command(String line) {
        checkPlayer();
        try {
            require(server.getCommands().getDispatcher().execute(line,
                    player.createCommandSourceStack().withSuppressedOutput()) == 1, "Combat command failed");
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException failure) {
            throw new IllegalStateException("Combat setup unavailable", failure);
        }
    }

    private Vec3 start() {
        player = server.getPlayerList().getPlayer(owner);
        checkPlayer();
        require(BrokenAccord.battle == null && BrokenAccord.lastRound(server.overworld()).isEmpty(),
                "Expected a fresh demo");
        command("ba sector 6");
        command("ba start 0 30 60");
        battle = BrokenAccord.battle;
        command("ba join nato");
        command("ba kit");
        require(battle != null && battle.team(player) == Side.NATO && battle.weapons.available()
                && battle.round.sectors == 1 && battle.profileCounters().get("botsPerSide") == 0,
                "Unexpected combat match");
        origin = player.position();
        // Face across the deployment line, away from the objective's animated marker ring.
        player.teleportTo(server.overworld(), origin.x, origin.y, origin.z, player.getYRot() + 90, 0);
        return origin;
    }

    public boolean configured(Minecraft mc) {
        var feet = setup.getNow(null);
        return feet != null && mc.player != null && mc.player.position().distanceToSqr(feet) < 0.01;
    }

    public void place(HostedCombatObservation observer) {
        require(placed == null, "Duplicate combat subject");
        placed = server.submit(() -> {
            checkPlayer();
            require(battle == BrokenAccord.battle && !battle.closed && player.position().distanceToSqr(origin) < 0.01,
                    "Combat deployment changed");
            var level = server.overworld();
            Vec3 forward = player.getLookAngle().multiply(1, 0, 1).normalize();
            Vec3 feet = origin.add(forward.scale(8));
            BlockPos base = BlockPos.containing(feet);
            AABB lane = new AABB(origin, feet).inflate(2, 0, 2).expandTowards(0, 3, 0);
            require(level.hasChunkAt(base) && level.getBlockState(base.below()).isFaceSturdy(level, base.below(), Direction.UP)
                    && level.noCollision(lane) && level.getEntitiesOfClass(LivingEntity.class, lane.inflate(6),
                    e -> e != player && e.isAlive()).isEmpty(), "Occupied combat lane");
            // Keep the camera at its original position if the crossbow hits. Preserve actual damage.
            var attribute = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
            resistance = attribute.getBaseValue();
            attribute.setBaseValue(1);
            subject = soldier ? new Soldier(battle, Side.EDC) : new Pillager(EntityType.PILLAGER, level);
            subject.moveTo(feet.x, feet.y, feet.z, player.getYRot() + 180, 0);
            subject.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            subject.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
            subject.setPersistenceRequired();
            subject.setCanJoinRaid(false);
            subject.setTarget(player);
            require(!subject.isNoAi() && subject.isAlive() && subject.hasLineOfSight(player)
                    && level.addFreshEntity(subject), "Could not deploy active subject");
            observer.subject(subject);
            BrokenAccord.LOG.info("BA_CLIENT COMBAT_SCENE placed actor={} id={} distance=8 ai=true crossbow=true",
                    soldier ? "soldier" : "vanilla", subject.getId());
            return new Identity(subject.getId(), subject.getUUID());
        });
    }

    // Aim only before the lethal event. Keep the late view fixed on the last visible position.
    public boolean aim(Minecraft mc) {
        require(mc.player != null && mc.player.isAlive() && owner.equals(mc.player.getUUID())
                && mc.getSingleplayerServer() == server && mc.level != null
                && mc.player.position().distanceToSqr(setup.join()) < 0.01, "Lost combat camera");
        Identity id = placed.getNow(null);
        if (confirmed || id == null) return false;
        var actor = mc.level.getEntity(id.id());
        if (!(actor instanceof Pillager bot) || !bot.isAlive()) return false;
        require(bot.getUUID().equals(id.uuid()), "Combat entity ID reused");
        Vec3 delta = bot.getEyePosition().subtract(mc.player.getEyePosition());
        mc.player.setYRot((float)Math.toDegrees(Math.atan2(-delta.x, delta.z)));
        mc.player.setXRot((float)-Math.toDegrees(Math.atan2(delta.y, delta.horizontalDistance())));
        return true;
    }

    public void death(LivingDeathEvent event) {
        if (!server.isSameThread() || subject == null || event.getEntity() != subject) return;
        var source = event.getSource();
        String type = source.typeHolder().unwrapKey().map(key -> key.location().toString()).orElse("unknown");
        confirmed = source.getEntity() == player && source.getDirectEntity() instanceof Projectile bullet
                && bullet.getOwner() == player && bullet.getClass().getName().equals("com.tacz.guns.entity.EntityKineticBullet")
                && (type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor"))
                && player.position().distanceToSqr(origin) < 0.01;
    }

    public CompletableFuture<Void> closeAsync(boolean requireDeath) {
        if (cleanup == null) cleanup = server.submit(() -> {
            boolean natural = subject != null && subject.isRemoved();
            boolean restored = resistance == null;
            boolean ownerValid = false;
            boolean fixed = player != null && origin != null && player.position().distanceToSqr(origin) < 0.01;
            String phase = "release";
            try {
                try {
                    if (resistance != null) {
                        var attribute = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
                        attribute.setBaseValue(resistance);
                        restored = attribute.getBaseValue() == resistance;
                    }
                } finally {
                    try {
                        if (subject != null && !natural) subject.discard();
                    } finally {
                        if (battle != null && battle == BrokenAccord.battle && player != null && player.isAlive()) {
                            command("ba stop");
                        }
                    }
                }
                phase = "owner";
                checkPlayer();
                ownerValid = true;
                phase = "cleanup";
                require(restored && (subject == null || subject.isRemoved()) && BrokenAccord.battle == null
                        && (battle == null || battle.closed), "Combat cleanup incomplete");
                if (requireDeath) {
                    phase = "death";
                    require(confirmed && natural && fixed && battle != null && battle.spawns == 0
                            && battle.deaths == 0 && battle.playerDeaths == 0, "Unverified combat death");
                    BrokenAccord.LOG.info("BA_CLIENT COMBAT_SCENE death id={} tacz=true owner=true fixed=true removed=true", subject.getId());
                }
                phase = "done";
            } finally {
                BrokenAccord.LOG.info("BA_CLIENT COMBAT_CLEAN mode={} phase={} confirmed={} natural={} discarded={} absent={} restored={} stopped={} owner={} fixed={}",
                        requireDeath ? "verify" : "abort", phase, confirmed, natural,
                        subject != null && !natural && subject.isRemoved(), subject == null || subject.isRemoved(),
                        restored, BrokenAccord.battle == null && (battle == null || battle.closed), ownerValid, fixed);
            }
        });
        return cleanup;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
