package org.brokenaccord.lanesampling;

import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.firelane.Point3;
import org.brokenaccord.lanesampling.AllySnapshot.Kind;
import org.brokenaccord.lanesampling.AllySnapshot.Presence;

/**
 * The only class here that touches Minecraft. Reads known allies on the server thread and changes nothing.
 * Jupiter has no game classes, so this needs a hosted check.
 */
public final class EntitySnapshots {
    private EntitySnapshots() {}

    public static AllySnapshot bot(LivingEntity bot, String side) {
        return read(bot, Kind.BOT, side, new Point3(bot.xo, bot.yo, bot.zo), null);
    }

    /** Takes a UUID, not an entity, because respawning replaces the player object. */
    public static AllySnapshot player(ServerLevel level, UUID id, String side) {
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(id);
        if (player == null) return AllySnapshot.offline(id, side, world(level), level.getGameTime());
        return read(player, Kind.PLAYER, side, null, point(player.getKnownMovement()));
    }

    public static String world(Level level) { return level.dimension().location().toString(); }

    public static Point3 point(Vec3 vec) { return new Point3(vec.x, vec.y, vec.z); }

    private static AllySnapshot read(LivingEntity entity, Kind kind, String side, Point3 previous, Point3 known) {
        AABB box = entity.getBoundingBox();
        return new AllySnapshot(entity.getUUID(), kind, side, world(entity.level()), entity.level().getGameTime(),
                presence(entity), point(entity.position()), point(entity.getEyePosition()),
                new Point3(box.minX, box.minY, box.minZ), new Point3(box.maxX, box.maxY, box.maxZ), previous, known);
    }

    private static Presence presence(LivingEntity entity) {
        // Death first: a player left on the death screen is also removed, and must not hold the side's fire.
        if (entity.isDeadOrDying()) return Presence.DEAD;
        if (entity.isRemoved()) return Presence.REMOVED;
        return entity.isSpectator() ? Presence.SPECTATOR : Presence.ACTIVE;
    }
}
