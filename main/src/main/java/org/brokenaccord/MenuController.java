package org.brokenaccord;

import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import org.brokenaccord.BattleMenu.*;

/** Server-side policy for the private-world UI. Command and menu paths share the same battle. */
final class MenuController {
    private final BrokenAccord game;
    private UUID revision = UUID.randomUUID();
    private Settings settings = Settings.DEFAULT;
    private Result result;
    private Reinforcements finalTickets;

    Side home() {
        return quickMap != null && quickMap.homeFaction() == Role.NATO ? Side.NATO : Side.EDC;
    }

    private static Reinforcements counters(Round round) {
        return new Reinforcements(round.attacker() == Side.NATO ? Role.NATO : Role.EDC,
                round.tickets(), round.sectorBonus(), round.overtimeSeconds());
    }

    private Reinforcements counters(Battle active) {
        if (active != null) return counters(active.round);
        if (result != null) return finalTickets;
        return new Reinforcements(home() == Side.NATO ? Role.EDC : Role.NATO, settings.tickets(), 0, 0);
    }
    static final String QUICK_NATO = "Play Breakthrough assigns NATO. Choose Custom Games for other sides or spectating.";
    private QuickPlayMaps quickMap;
    private List<Sector> quickRoute = List.of();

    boolean bindQuick(ServerPlayer player, QuickPlayMaps map) {
        if (quickMap != null || BrokenAccord.battle != null || !game.plan.isEmpty() || game.field != null
                || result != null || !map.rules().problem().isEmpty()) return false;
        quickRoute = game.preview(player);
        quickMap = map;
        settings = map.rules();
        invalidate();
        BrokenAccord.LOG.info("BA_QUICK BOUND map={} sectors={} bots={} tickets={} seconds={}",
                map.id(), quickRoute.size(), settings.botsPerSide(), settings.tickets(), settings.secondsPerSector());
        return true;
    }

    boolean quickPlay() { return quickMap != null; }
    List<Sector> quickRoute() { return quickRoute; }
    boolean permits(Side side) { return !quickPlay() || side == Side.NATO; }
    boolean allowsStart(ServerPlayer player, int bots, int tickets, int seconds) {
        if (quickMap == null) return true;
        var server = player.serverLevel().getServer();
        return server.isSingleplayer() && !server.isPublished() && server.isSingleplayerOwner(player.getGameProfile())
                && player.isAlive() && !player.isRemoved()
                && player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SURVIVAL
                && player.level() == server.overworld() && quickMap.rules().equals(new Settings(bots, tickets, seconds));
    }

    MenuController(BrokenAccord game) { this.game = game; }
    void invalidate() { revision = UUID.randomUUID(); }
    void reset() {
        quickMap = null;
        quickRoute = List.of();
        result = null;
        finalTickets = null;
        settings = Settings.DEFAULT;
        invalidate();
    }
    void started(int bots, int tickets, int seconds) {
        finalTickets = null;
        settings = new Settings(bots, tickets, seconds);
        result = null;
        invalidate();
    }

    void ended(Battle battle) {
        Round round = battle.round;
        Side winner = round.winner();
        finalTickets = winner == null ? null : counters(round);
        result = winner == null ? null : new Result(winner == Side.NATO ? Role.NATO : Role.EDC, round.state(),
                winner == round.attacker() ? round.sectors : round.index(), round.sectors,
                battle.elapsedSeconds(), battle.deaths, battle.replacements);
        invalidate();
    }

    private static Role role(Battle battle, ServerPlayer player) {
        if (battle == null) return Role.NONE;
        Side side = battle.team(player);
        if (side != null) return side == Side.NATO ? Role.NATO : Role.EDC;
        return battle.watchers.contains(player.getUUID()) ? Role.SPECTATE : Role.NONE;
    }

    private static Objective objective(Battle battle, ServerPlayer player) {
        Round round = battle.round;
        Vec3 offset = Vec3.atBottomCenterOf(battle.front().center()).subtract(player.position());
        return new Objective(round.index() + 1, round.sectors, round.progress() / (double) Round.HOLD,
                round.tickets(), round.seconds(), round.state(), Rifleman.bearing(offset.x, offset.z),
                (int)Math.ceil(offset.length()), battle.front().contains(player));
    }

    private View snapshot(ServerPlayer p) {
        Battle match = BrokenAccord.battle;
        Role role = role(match, p);
        boolean playing = role == Role.NATO || role == Role.EDC;
        boolean active = match != null;
        boolean alive = p.isAlive() && !p.isRemoved();
        boolean fighter = alive && !p.isCreative() && !p.isSpectator();
        int free = (int)p.getInventory().items.stream().filter(stack -> stack.isEmpty()).count();
        var disabled = new EnumMap<Action, String>(Action.class);
        boolean sameLevel = game.field == null || game.field == p.level();
        if (!active) {
            disabled.put(Action.END, "No battle is running.");
            disabled.put(Action.LEAVE, "You have not deployed.");
        } else if (role == Role.NONE) disabled.put(Action.LEAVE, "You have not deployed.");
        if (!active || !playing || !fighter || !sameLevel) {
            disabled.put(Action.REDEPLOY, "Join a faction in the battle dimension while alive.");
            disabled.put(Action.SUPPLY, "No active rifleman.");
        } else if (!match.rifleman.pending(p.getUUID())) {
            disabled.put(Action.SUPPLY, "No pending kit.");
        } else if (free < 2) disabled.put(Action.SUPPLY, "Free two inventory slots.");
        if (!fighter || playing) {
            String reason = playing ? "Leave your current side before switching." : "Use Survival or Adventure to fight.";
            disabled.put(Action.NATO, reason);
            disabled.put(Action.EDC, reason);
        }
        if (playing) disabled.put(Action.SPECTATE, "Leave your faction before watching.");
        if (quickPlay()) {
            disabled.put(Action.EDC, QUICK_NATO);
            disabled.put(Action.SPECTATE, QUICK_NATO);
            disabled.put(Action.LEAVE, "End the match or leave the world to exit Quick Play.");
        }
        if (quickPlay() && result != null && !active) {
            for (Action action : List.of(Action.NATO, Action.EDC, Action.SPECTATE))
                disabled.put(action, "Choose Next Match to load a fresh battlefield.");
        }
        String blocked = !sameLevel ? "Return to the dimension containing your sector plan."
                : !alive ? "Respawn before deploying."
                : active && match.rifleman.arriving(p.getUUID()) ? BattleMenu.RESPAWN_PENDING
                : !active && p.level().getDifficulty() == Difficulty.PEACEFUL ? "Choose Easy, Normal or Hard to deploy soldiers."
                : active && (match.closed || match.round.winner() != null) ? "The round is ending." : "";
        if (!blocked.isEmpty()) {
            for (Action action : List.of(Action.NATO, Action.EDC, Action.SPECTATE, Action.REDEPLOY, Action.SUPPLY))
                disabled.put(action, blocked);
        }
        var route = game.preview(p).stream().map(sector -> new Point(sector.center().getX(),
                sector.center().getY(), sector.center().getZ(), sector.forward().getName(), sector.radius())).toList();
        boolean guns = active ? match.weapons.available() : ModList.get().isLoaded("tacz");
        var requested = PlayerKitStore.local().snapshot().available(guns);
        var choices = new PlayerKit.Selection(PlayerGunPack.effective(requested.nato()),
                PlayerGunPack.effective(requested.edc()));
        if (ModList.get().isLoaded("tacz")) {
            String missing = "No rifle available. Check your gun pack.";
            if (choices.nato() == PlayerKit.BOW) disabled.putIfAbsent(Action.NATO, missing);
            if (choices.edc() == PlayerKit.BOW) disabled.putIfAbsent(Action.EDC, missing);
        }
        return new View(revision, p.level().dimension().location().toString(), active ? Stage.ACTIVE : result == null ? Stage.SETUP : Stage.RESULT,
                settings, route, role, choices.nato().description(), choices.edc().description(),
                ModList.get().isLoaded("activeragdoll"), p.isSpectator(), free,
                active && sameLevel ? objective(match, p) : null, result, disabled, blocked, guns, choices,
                counters(active ? match : null));
    }

    Reply handle(ServerPlayer p, View previous, Action action, Settings requested) {
        View live = snapshot(p);
        if (action == Action.READ) return new Reply(true, live, live.message());
        if (action == null || !live.matches(previous))
            return new Reply(false, live, "Battle, location or deployment conditions changed. Review the updated preview.");
        if (!live.allows(action)) return new Reply(false, live, live.reason(action));
        if (quickPlay() && action == Action.NATO && !quickMap.rules().equals(requested))
            return new Reply(false, live, "Quick Play uses this battlefield's automatic rules.");

        // The menu and HUD already show deployment and objective state. Keep the supply
        // message with the issued slot, without echoing every command acknowledgement.
        var source = p.createCommandSourceStack().withSuppressedOutput();
        Battle match = BrokenAccord.battle;
        boolean start = match == null;
        if (start && (requested == null || !requested.problem().isEmpty()))
            return new Reply(false, live, requested == null ? "Select battle settings." : requested.problem());
        Side side = action == Action.NATO ? Side.NATO : action == Action.EDC ? Side.EDC : null;
        if (start) {
            String problem = game.start(p, requested.botsPerSide(), requested.tickets(), requested.secondsPerSector());
            if (!problem.isEmpty()) return new Reply(false, live, problem);
            match = BrokenAccord.battle;
        }
        boolean accepted = true;
        String notice = "";
        switch (action) {
            case NATO, EDC -> {
                if (game.play(source, p, side, live.playerKits().get(side == Side.NATO ? Role.NATO : Role.EDC)) == 0) {
                    if (start) game.stop();
                    accepted = false;
                    notice = "Deployment failed. Check the spawn area and try again.";
                } else if (match.rifleman.pending(p.getUUID())) notice = live.freeSlots() < 2
                        ? "Deployed. Free two slots to collect your kit."
                        : "Deployed. Check your kit and retry supply.";
            }
            case SPECTATE -> {
                if (p.isSpectator()) {
                    // start() already centered the spectator on a newly created front.
                    if (!start) match.spectate(p);
                } else {
                    match.watchers.add(p.getUUID());
                    notice = "Watching with the HUD. Your current game mode is unchanged.";
                }
            }
            case REDEPLOY -> {
                accepted = match.deploy(p);
                if (!accepted) notice = "Spawn blocked. Try again when there is space.";
            }
            case SUPPLY -> {
                var supply = match.supply(p, false);
                notice = supply.message();
                accepted = supply.issued();
            }
            case LEAVE -> match.leave(p.getUUID());
            case END -> game.stop();
            default -> throw new IllegalStateException("Unhandled menu action");
        }
        if (quickMap != null && accepted && start)
            BrokenAccord.LOG.info("BA_QUICK DEPLOY map={} action={} bots={} tickets={} seconds={}",
                    quickMap.id(), action, settings.botsPerSide(), settings.tickets(), settings.secondsPerSector());
        invalidate();
        return new Reply(accepted, snapshot(p), notice);
    }
}
