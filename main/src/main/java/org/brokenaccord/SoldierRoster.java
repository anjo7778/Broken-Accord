package org.brokenaccord;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.Level;

/** One-way integrated-server publication. No game objects are followed across threads. */
public final class SoldierRoster {
    public static final boolean ENABLED = Boolean.getBoolean("brokenaccord.gait");
    public static final boolean SKINS = Boolean.getBoolean("brokenaccord.skins");
    public static final boolean LABELS = Boolean.getBoolean("brokenaccord.enemyLabels");
    public static final boolean PUBLISH = ENABLED || SKINS || LABELS;
    record Viewer(UUID uuid, int id, BattleMenu.Role role, boolean pending) {}
    public record NameDecision(BattleMenu.Role viewing, BattleMenu.Role subject, boolean depthOnly) {}
    private static final NameDecision UNKNOWN = new NameDecision(BattleMenu.Role.NONE, BattleMenu.Role.NONE, false);
    // A dead slot retains only immutable presentation data until the next spawn attempt.
    record Fallen(UUID uuid, int id, Side side) {}
    /** Immutable appearance metadata. A retired entry never authorizes gameplay. */
    public record Member(int id, BattleMenu.Role faction, long match, int generation, boolean fallen) {}
    private record Snapshot(long match, int generation, int spawns, WeakReference<MinecraftServer> server,
                            ResourceKey<Level> dimension, Map<UUID, Member> ids, Map<UUID, Member> fallen, Viewer viewer) {}
    private static volatile Snapshot current;

    private SoldierRoster() {}

    // Only Battle.roster calls this, before adding players. A replacement always increments spawns.
    static void update(long match, int generation, ServerLevel level, int spawns, List<LivingEntity> live, List<Fallen> casualties,
                       Viewer viewer) {
        Snapshot previous = current;
        if (previous != null && previous.match == match && previous.generation == generation
                && previous.spawns == spawns && previous.server.refersTo(level.getServer())
                && previous.dimension.equals(level.dimension())
                && previous.ids.size() == live.size() && previous.fallen.size() == casualties.size()) {
            // The player can die, change roles or be replaced while every bot remains the same.
            if (!java.util.Objects.equals(previous.viewer, viewer))
                current = new Snapshot(match, generation, spawns, previous.server, previous.dimension, previous.ids, previous.fallen, viewer);
            return;
        }
        var ids = new HashMap<UUID, Member>();
        for (var actor : live) {
            if (!(actor instanceof Soldier bot)) continue;
            ids.put(bot.getUUID(), new Member(bot.getId(), role(bot.side), match, generation, false));
        }
        var retired = new HashMap<UUID, Member>();
        for (var fallen : casualties)
            retired.put(fallen.uuid, new Member(fallen.id, role(fallen.side), match, generation, true));
        current = new Snapshot(match, generation, spawns, new WeakReference<>(level.getServer()),
                level.dimension(), Map.copyOf(ids), Map.copyOf(retired), viewer);
    }

    private static BattleMenu.Role role(Side side) {
        return switch (side) {
            case NATO -> BattleMenu.Role.NATO;
            case EDC -> BattleMenu.Role.EDC;
        };
    }

    static void clear(long match) {
        Snapshot previous = current;
        if (previous != null && previous.match == match) current = null;
    }

    /** Server thread. Reuse both immutable maps, including on non-AI ticks. */
    static void refreshViewer(long match, ServerLevel level, Viewer viewer) {
        Snapshot row = current;
        if (row == null || row.match != match || !row.server.refersTo(level.getServer())
                || !row.dimension.equals(level.dimension()) || java.util.Objects.equals(row.viewer, viewer)) return;
        current = new Snapshot(row.match, row.generation, row.spawns, row.server, row.dimension, row.ids, row.fallen, viewer);
    }

    /** Read viewer and live actor from the same publication. Never authorize gameplay from this result. */
    public static NameDecision nameDecision(MinecraftServer local, LivingEntity player, Pillager actor) {
        Snapshot row = current;
        if (!LABELS || local == null || player == null || actor == null || row == null || !row.server.refersTo(local)
                || player.level() != actor.level() || !row.dimension.equals(player.level().dimension())
                || !player.isAlive() || player.isRemoved()) return UNKNOWN;
        Member member = row.ids.get(actor.getUUID());
        BattleMenu.Role subject = actor.isAlive() && !actor.isRemoved() && member != null && member.id == actor.getId()
                ? member.faction : BattleMenu.Role.NONE;
        return decide(row.viewer, player.getUUID(), player.getId(), player.isSpectator(), subject);
    }

    static NameDecision decide(Viewer viewer, UUID uuid, int id, boolean spectator, BattleMenu.Role subject) {
        if (viewer == null || !uuid.equals(viewer.uuid) || spectator != (viewer.role == BattleMenu.Role.SPECTATE))
            return new NameDecision(BattleMenu.Role.NONE, subject, false);
        // A dead or arriving owner's last team can only narrow visibility. It never grants a live role.
        // Respawn may reuse a numeric ID or publish a new one before the deferred teleport.
        boolean live = !viewer.pending && viewer.id == id;
        boolean enemy = viewer.role == BattleMenu.Role.NATO && subject == BattleMenu.Role.EDC
                || viewer.role == BattleMenu.Role.EDC && subject == BattleMenu.Role.NATO;
        return new NameDecision(live ? viewer.role : BattleMenu.Role.NONE, subject, enemy);
    }

    public static boolean contains(MinecraftServer local, Pillager actor) {
        return faction(local, actor) != BattleMenu.Role.NONE;
    }

    /** The published live roster only. Do not infer faction from a name, gear or a retired body. */
    public static BattleMenu.Role faction(MinecraftServer local, Pillager actor) {
        return actor != null && actor.isAlive() ? resolve(local, actor, false) : BattleMenu.Role.NONE;
    }

    /** Renderer only. A casualty may have died before its first client draw. */
    public static BattleMenu.Role appearance(MinecraftServer local, Pillager actor) {
        return SKINS ? resolve(local, actor, true) : BattleMenu.Role.NONE;
    }

    private static BattleMenu.Role resolve(MinecraftServer local, Pillager actor, boolean includeFallen) {
        Member member = lookup(local, actor, includeFallen);
        return member == null ? BattleMenu.Role.NONE : member.faction;
    }

    public static Member appearanceMember(MinecraftServer local, Pillager actor) {
        return SKINS ? lookup(local, actor, true) : null;
    }

    private static Member lookup(MinecraftServer local, Pillager actor, boolean includeFallen) {
        Snapshot snapshot = current;
        if (local == null || actor == null || snapshot == null || !snapshot.server.refersTo(local)
                || !snapshot.dimension.equals(actor.level().dimension()) || actor.isRemoved()) return null;
        Member member = snapshot.ids.get(actor.getUUID());
        if (member == null && includeFallen) member = snapshot.fallen.get(actor.getUUID());
        return member != null && member.id == actor.getId() ? member : null;
    }
}
