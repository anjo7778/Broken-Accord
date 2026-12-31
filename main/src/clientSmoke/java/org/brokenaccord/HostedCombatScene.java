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
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.smoke.control.HostedCombatObservation;

/** One observed actor and one owner in a disposable private world. No scripted damage or health edits. */
public final class HostedCombatScene {
    private record Identity(int id, UUID uuid) {}
    private final MinecraftServer server;
    private final UUID owner;
    private final boolean soldier, roster;
    private volatile boolean staged, outgoing;
    private volatile RuntimeException rosterFailure;
    private final CompletableFuture<Vec3> setup;
    private CompletableFuture<Identity> placed;
    private CompletableFuture<Void> cleanup;
    private volatile boolean confirmed;

    // Server thread only.
    private Battle battle;
    private Pillager subject;
    private Soldier ally, rifleman;
    private boolean registered;
    private long ordersAtPlacement;
    private ServerPlayer player;
    private Vec3 origin;
    private Double resistance;

    public HostedCombatScene(Minecraft mc) throws IOException {
        server = mc.getSingleplayerServer();
        var home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        String mode = System.getenv("BA_RAGDOLL_COMBAT");
        soldier = "soldier".equals(mode);
        roster = "roster".equals(mode);
        require((roster || soldier || "vanilla".equals(mode)) && Boolean.getBoolean("brokenaccord.clientSmoke")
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
        if (roster) {
            NeoForge.EVENT_BUS.register(this);
            registered = true;
        }
        command(roster ? "ba sector 3" : "ba sector 6");
        command(roster ? "ba start 1 30 60" : "ba start 0 30 60");
        battle = BrokenAccord.battle;
        command("ba join nato");
        command("ba kit");
        require(battle != null && battle.team(player) == Side.NATO && battle.weapons.available()
                && battle.round.sectors == 1 && battle.profileCounters().get("botsPerSide") == (roster ? 1 : 0)
                && battle.squads == null && battle.lanes == null,
                "Unexpected combat match");
        if (roster) {
            // Place the viewer outside the ring looking along the attack axis at the
            // slot-zero destination. The target keeps its own actual objective orders.
            var direction = battle.front().forward();
            origin = Vec3.atBottomCenterOf(battle.front().center()
                    .relative(direction.getClockWise(), -1).relative(direction, -8));
            player.teleportTo(server.overworld(), origin.x, origin.y, origin.z, direction.toYRot(), 0);
            return origin;
        }
        origin = player.position();
        // Face across the deployment line, away from the objective's animated marker ring.
        player.teleportTo(server.overworld(), origin.x, origin.y, origin.z, player.getYRot() + 90, 0);
        return origin;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void rosterTick(ServerTickEvent.Post event) {
        if (!roster || event.getServer() != server || battle == null || rosterFailure != null) return;
        try {
            checkPlayer();
            require(BrokenAccord.battle == battle && !battle.closed && battle.spawns <= 2 && battle.deaths <= 1
                    && battle.weapons.fallbacks == 0 && battle.weapons.arrows == 0 && battle.targeting.failures == 0,
                    "Changed roster trial");
            if (battle.spawns == 0) return;
            if (!staged) {
                var front = battle.front();
                var level = battle.level;
                var pair = level.getEntitiesOfClass(Soldier.class, new AABB(front.center()).inflate(32),
                        bot -> bot.battle == battle && bot.isAlive());
                require(pair.size() == 2 && battle.ordersIssued == 2 && battle.natoDeployed == 1
                        && battle.edcDeployed == 1 && battle.weapons.shots == 0, "Missing initial pair");
                for (Soldier bot : pair) {
                    require(bot.rifle && !bot.isNoAi(), "Expected active roster rifle");
                    bot.getNavigation().stop();
                    bot.setDeltaMovement(Vec3.ZERO);
                    bot.cooldown = Integer.MAX_VALUE;
                    if (bot.side == Side.NATO) ally = bot;
                    else rifleman = bot;
                }
                var forward = front.forward();
                var pad = front.center().relative(forward, -36);
                var point = front.center().relative(forward.getClockWise(), -1);
                for (var cell : java.util.List.of(pad, point)) {
                    var box = new AABB(cell).expandTowards(0, 1, 0);
                    require(level.hasChunkAt(cell) && level.getBlockState(cell.below()).isFaceSturdy(level,
                            cell.below(), Direction.UP) && level.noCollision(box)
                            && level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive).isEmpty(),
                            "Unsafe combat position");
                }
                require(ally != null && rifleman != null, "Expected one soldier per side");
                ally.moveTo(pad.getX() + 0.5, pad.getY(), pad.getZ() + 0.5, forward.toYRot(), 0);
                rifleman.moveTo(point.getX() + 0.5, point.getY(), point.getZ() + 0.5, forward.getOpposite().toYRot(), 0);
                staged = true;
            }
            // Keep the second shooter out of the camera and the casualty ledger.
            ally.getNavigation().stop();
            require(ally.isAlive() && ally.distanceToSqr(rifleman) > 30 * 30, "Ally entered the lane");
            if (battle.weapons.shots != 0) {
                require(subject == rifleman && battle.weapons.shots == 1 && battle.ordersIssued > ordersAtPlacement,
                        "Unexpected outgoing fire");
                // Allow a real ordered AK-47 shot before the owner returns fire.
                // Hold follow-up shots so the fixed Survival viewer survives the nine windows.
                rifleman.cooldown = Integer.MAX_VALUE;
                outgoing = true;
            }
        } catch (RuntimeException error) {
            rosterFailure = error;
        }
    }

    public boolean configured(Minecraft mc) {
        if (rosterFailure != null) throw rosterFailure;
        var feet = setup.getNow(null);
        return (!roster || staged) && feet != null && mc.player != null && mc.player.position().distanceToSqr(feet) < 0.01;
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
                    && (roster ? !level.getBlockCollisions(player, lane).iterator().hasNext() : level.noCollision(lane))
                    && level.getEntitiesOfClass(LivingEntity.class, lane.inflate(6),
                    e -> e != player && e != rifleman && e.isAlive()).isEmpty(), "Occupied combat lane");
            // Keep the camera at its original position if the opponent hits. Preserve actual damage.
            var attribute = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
            resistance = attribute.getBaseValue();
            attribute.setBaseValue(1);
            if (roster) {
                require(staged && rifleman.battle == battle && rifleman.distanceToSqr(feet) < 0.01
                        && rifleman.hasLineOfSight(player) && battle.weapons.shots == 0
                        && battle.profileCounters().get("liveSoldiers") == 2, "Expected staged EDC rifleman");
                subject = rifleman;
                ordersAtPlacement = battle.ordersIssued;
                observer.subject(subject);
                rifleman.cooldown = 0;
                BrokenAccord.LOG.info("BA_CLIENT COMBAT_SCENE placed actor=roster id={} distance=8 ai=true rifle=true allyHeld=true shotLimit=1", subject.getId());
                return new Identity(subject.getId(), subject.getUUID());
            }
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
        if (rosterFailure != null) throw rosterFailure;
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
        return !roster || outgoing;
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
            if (registered) {
                NeoForge.EVENT_BUS.unregister(this);
                registered = false;
            }
            boolean rosterVerified = roster && rosterFailure == null && outgoing && battle != null
                    && subject == rifleman && ally != null && ally.isAlive() && !ally.isRemoved()
                    && battle.spawns == 2 && battle.deaths == 1 && battle.replacements == 0
                    && battle.profileCounters().get("liveSoldiers") == 1
                    && battle.profileCounters().get("pendingReplacements") == 1 && battle.weapons.shots == 1
                    && battle.ordersIssued > ordersAtPlacement && battle.weapons.fallbacks == 0
                    && battle.targeting.failures == 0 && battle.weapons.arrows == 0;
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
                    require(confirmed && natural && fixed && battle != null && battle.playerDeaths == 0
                            && (roster ? rosterVerified && ally.isRemoved() && battle.arrows.isEmpty()
                            : battle.spawns == 0 && battle.deaths == 0), "Unverified combat death");
                    if (roster) BrokenAccord.LOG.info("BA_CLIENT COMBAT_PAIR id={} shots=1 orders={} deaths=1 pending=1 allyRemoved=true fallbacks=0",
                            subject.getId(), battle.ordersIssued);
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
