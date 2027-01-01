package org.brokenaccord;

import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Shared immutable data only. No client class references on a GameTest server. */
public final class BattleMenu {
    private BattleMenu() {}
    public static final int MAX_BOTS_PER_SIDE = DeploymentLayout.MAX_BOTS_PER_SIDE;
    public static final String RESPAWN_PENDING = "Respawn deployment pending.";
    public enum Role { NONE, NATO, EDC, SPECTATE }
    public enum Action { READ, NATO, EDC, SPECTATE, REDEPLOY, SUPPLY, LEAVE, END }
    public enum Stage { UNAVAILABLE, SETUP, ACTIVE, RESULT }

    public record Settings(int botsPerSide, int tickets, int secondsPerSector) {
        public static final Settings DEFAULT = new Settings(8, 30, 120);
        public String problem() {
            if (botsPerSide < 1 || botsPerSide > MAX_BOTS_PER_SIDE)
                return "Choose 1 to " + MAX_BOTS_PER_SIDE + " bots per side.";
            if (tickets < 1 || tickets > 1000) return "Choose 1 to 1000 tickets.";
            if (secondsPerSector < 10 || secondsPerSector > 3600) return "Choose 10 to 3600 seconds per sector.";
            return "";
        }
    }

    public record Point(int x, int y, int z, String facing, int radius) {}
    public record Objective(int sector, int count, double progress, int tickets, int seconds,
                            String state, String direction, int distance, boolean inside) {}
    public record Result(Role winner, String reason, int sectorsTaken, int sectors,
                         int elapsedSeconds, int botDeaths, int replacements) {}

    /** Finite tickets belong to the attack role. A defender has no numeric counter. */
    public record Reinforcements(Role attacker, int tickets, int sectorBonus, int overtimeSeconds) {
        public Reinforcements {
            if ((attacker != Role.NATO && attacker != Role.EDC) || tickets < 0 || sectorBonus < 0
                    || overtimeSeconds < 0 || (tickets == 0 && overtimeSeconds != 0))
                throw new IllegalArgumentException("Invalid Breakthrough reinforcement state");
        }
        public Role defender() { return attacker == Role.NATO ? Role.EDC : Role.NATO; }
        public boolean unlimited(Role faction) { return faction == defender(); }
        public boolean overtime() { return overtimeSeconds > 0; }
    }

    /** A different world, deployment, sector or plan invalidates the prior preview. */
    public record View(UUID revision, String dimension, Stage stage, Settings settings, List<Point> route, Role role,
                       String natoWeapon, String edcWeapon, boolean ragdoll, boolean spectatorCamera,
                       int freeSlots, Objective objective, Result result, Map<Action,String> reasons,
                       String message, boolean rifleKits, PlayerKit.Selection playerKits,
                       Reinforcements reinforcements) {
        public View(UUID revision, String dimension, Stage stage, Settings settings, List<Point> route, Role role,
                    String natoWeapon, String edcWeapon, boolean ragdoll, boolean spectatorCamera,
                    int freeSlots, Objective objective, Result result, Map<Action,String> reasons, String message,
                    boolean rifleKits, PlayerKit.Selection playerKits) {
            this(revision, dimension, stage, settings, route, role, natoWeapon, edcWeapon, ragdoll,
                    spectatorCamera, freeSlots, objective, result, reasons, message, rifleKits, playerKits,
                    new Reinforcements(Role.NATO, objective == null ? settings.tickets() : objective.tickets(), 0, 0));
        }
        /** Older callers report capability only and get the faction defaults. */
        public View(UUID revision, String dimension, Stage stage, Settings settings, List<Point> route, Role role,
                    String natoWeapon, String edcWeapon, boolean ragdoll, boolean spectatorCamera,
                    int freeSlots, Objective objective, Result result, Map<Action,String> reasons, String message,
                    boolean rifleKits) {
            this(revision, dimension, stage, settings, route, role, natoWeapon, edcWeapon, ragdoll,
                    spectatorCamera, freeSlots, objective, result, reasons, message, rifleKits,
                    new PlayerKit.Selection(null, null));
        }

        /** Legacy display-only views cannot opt into a modded item by changing their text. */
        public View(UUID revision, String dimension, Stage stage, Settings settings, List<Point> route, Role role,
                    String natoWeapon, String edcWeapon, boolean ragdoll, boolean spectatorCamera,
                    int freeSlots, Objective objective, Result result, Map<Action,String> reasons, String message) {
            this(revision, dimension, stage, settings, route, role, natoWeapon, edcWeapon, ragdoll,
                    spectatorCamera, freeSlots, objective, result, reasons, message, false);
        }
        public View {
            Objects.requireNonNull(reinforcements);
            playerKits = Objects.requireNonNull(playerKits).available(rifleKits);
            route = List.copyOf(route);
            reasons = Map.copyOf(reasons);
        }
        boolean matches(View previous) {
            return ready() && previous != null && revision.equals(previous.revision())
                    && dimension.equals(previous.dimension()) && stage == previous.stage() && role == previous.role()
                    && route.equals(previous.route()) && spectatorCamera == previous.spectatorCamera()
                    && reinforcements.attacker() == previous.reinforcements().attacker()
                    && rifleKits == previous.rifleKits() && playerKits.equals(previous.playerKits())
                    && (freeSlots >= 2) == (previous.freeSlots() >= 2);
        }
        public boolean ready() { return stage != Stage.UNAVAILABLE; }
        public String reason(Action action) { return ready() ? reasons.getOrDefault(action, "") : message; }
        public boolean allows(Action action) { return ready() && reason(action).isEmpty(); }
    }
    public record Reply(boolean accepted, View view, String message) {}

    public static Reply unavailable(String message) {
        return new Reply(false, new View(null, "", Stage.UNAVAILABLE, Settings.DEFAULT, List.of(), Role.NONE,
                "", "", false, false, 0, null, null, Map.of(), message), message);
    }

    /** Only invoked by the local bridge on the integrated server's executor. */
    public static Reply handle(MinecraftServer server, UUID owner, View previous, Action action, Settings settings) {
        if (!server.isSameThread()) throw new IllegalStateException("Battle actions require the server thread");
        if (!server.isSingleplayer() || server.isPublished() || !server.isRunning())
            return unavailable("Open a private single-player world.");
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || !server.isSingleplayerOwner(player.getGameProfile()))
            return unavailable("Wait for your character to enter the world.");
        return BrokenAccord.menu().handle(player, previous, action, settings);
    }
}
