package org.brokenaccord;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** Read-only match membership for optional effects during server damage callbacks. */
public final class BattleEffects {
    private BattleEffects() {}

    /** Zero outside the active field or off its server thread. No roster or counters allocated. */
    public static long matchId(ServerLevel level) {
        if (level == null || !level.getServer().isSameThread()) return 0L;
        Battle match = BrokenAccord.battle;
        return match != null && !match.closed && match.level == level ? match.matchId() : 0L;
    }

    /** Query on the server thread. A lethal hit may already have reduced the victim to zero health. */
    public static boolean opposing(Entity attacker, Entity victim) {
        if (attacker == null || victim == null || attacker == victim
                || !(victim.level() instanceof ServerLevel level) || attacker.level() != level
                || !level.getServer().isSameThread()) return false;
        Battle match = BrokenAccord.battle;
        if (match == null || match.closed || match.level != level
                || !eligible(attacker, match) || !eligible(victim, match)) return false;
        Side from = match.team(attacker);
        Side to = match.team(victim);
        return from != null && to != null && from != to;
    }

    private static boolean eligible(Entity entity, Battle match) {
        // Reject stale handles, but keep the still-registered body at lethal damage Post.
        if (entity.isRemoved() || match.level.getEntity(entity.getUUID()) != entity) return false;
        if (entity instanceof ServerPlayer player) {
            var id = player.getUUID();
            return !player.isSpectator() && !player.isCreative()
                    && !match.watchers.contains(id) && !match.rifleman.arriving(id)
                    && player.connection != null && player.connection.player == player
                    && match.level.getServer().getPlayerList().getPlayer(id) == player;
        }
        return entity instanceof Soldier;
    }
}
