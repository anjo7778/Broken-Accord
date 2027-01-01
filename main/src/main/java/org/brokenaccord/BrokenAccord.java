package org.brokenaccord;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import java.util.*;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameRules;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.*;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import static net.minecraft.commands.Commands.*;

@Mod("brokenaccord")
public final class BrokenAccord {
    static final Logger LOG = LogUtils.getLogger();
    static Battle battle;
    private static MenuController menu;
    private static RoundSummary lastRound;
    private static java.lang.ref.WeakReference<ServerLevel> lastLevel = new java.lang.ref.WeakReference<>(null);
    static MenuController menu() { return menu; }
    final List<Sector> plan = new ArrayList<>();
    ServerLevel field;
    private String result = "No battle yet.";

    public BrokenAccord() {
        menu = new MenuController(this);
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::tick);
        bus.addListener(this::damage);
        bus.addListener(EventPriority.LOWEST, this::death);
        bus.addListener(this::respawn);
        bus.addListener(this::logout);
        bus.addListener(this::stopServer);
    }

    /** Immutable active-match snapshot. Post-tick observers use LOWEST priority to see this tick's changes. */
    public static Map<String, Long> profileCounters(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Read battle counters on the server thread");
        Battle current = battle;
        if (current == null || current.closed || current.level != level) return Map.of();
        return current.profileCounters();
    }

    /** Server observations after teardown. NONE means manual stop. Counts cover all fronts. */
    public record RoundSummary(long matchId, BattleMenu.Role winner, int natoDeployed, int edcDeployed,
                               int playerDeaths, int playerCombatDeaths, int remainingSoldiers, int remainingArrows,
                               int soldierFallbacks, int arrowsFired, int rifleShots, int targetingFailures,
                               int natoPlayerSeconds, int edcPlayerSeconds, int spectatorSeconds, int watcherSeconds) {}

    public static Optional<RoundSummary> lastRound(ServerLevel level) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Read results on the server thread");
        return battle == null && lastLevel.get() == level ? Optional.ofNullable(lastRound) : Optional.empty();
    }

    private void finishRound() {
        lastRound = battle.summary();
        lastLevel = new java.lang.ref.WeakReference<>(battle.level);
        menu.ended(battle);
        battle = null;
    }

    private void tick(ServerTickEvent.Post event) {
        if (battle == null || battle.level.getServer() != event.getServer()) return;
        if (event.getServer().isSingleplayer() && event.getServer().isPublished()) {
            battle.close("Battle stopped because the world was opened to LAN.");
        } else {
            int before = battle.round.index();
            battle.tick();
            if (before != battle.round.index()) menu.invalidate();
        }
        if (battle.closed) {
            result = battle.status();
            finishRound();
        }
    }

    private void damage(LivingIncomingDamageEvent event) {
        Entity actor = event.getSource().getEntity();
        Entity victim = event.getEntity();
        if (actor instanceof Soldier soldier && (soldier.battle != battle || soldier.battle.closed
                || soldier.battle.team(victim) == null)) {
            event.setCanceled(true);
            return;
        }
        if (battle == null) return;
        Side from = battle.team(actor), to = battle.team(victim);
        if (from != null && from == to && actor != victim) {
            event.setCanceled(true);
            if (battle.shotProbe != null && actor instanceof Soldier && victim instanceof Soldier)
                battle.shotProbe.friendlyContact();
        } else if (actor instanceof Soldier && to != null && from != null) battle.hits++;
    }

    private void death(LivingDeathEvent event) {
        if (battle != null && battle.quick && event.getEntity() instanceof Soldier bot && bot.battle == battle)
            battle.observeLoss(bot, bot.side, false);
        if (battle != null && !battle.closed && event.getEntity() instanceof Soldier casualty
                && casualty.battle == battle && event.getSource().getEntity() instanceof Soldier attacker
                && attacker.battle == battle && casualty.side != attacker.side) {
            if (attacker.side == Side.NATO) battle.natoKills++;
            else battle.edcKills++;
        }
        if (battle != null && event.getEntity() instanceof ServerPlayer player && player.level() == battle.level
                && battle.team(player) != null && !player.isCreative() && !player.isSpectator()) {
            menu.invalidate();
            if (battle.quick) {
                Side side = battle.team(player);
                battle.observeLoss(player, side, event.getSource().getEntity() instanceof Soldier attacker
                        && attacker.battle == battle && attacker.side != side);
                return;
            }
            battle.playerDeaths++;
            if (event.getSource().getEntity() instanceof Soldier attacker && attacker.battle == battle
                    && attacker.side != battle.team(player)) battle.playerCombatDeaths++;
            battle.round.death(battle.team(player));
        }
    }

    private void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (battle == null || event.isEndConquered() || !(event.getEntity() instanceof ServerPlayer player)
                || battle.team(player) == null || !menu.permits(battle.team(player))
                || battle.round.winner() != null) return;
        menu.invalidate();
        // PlayerRespawnEvent fires inside PlayerList.respawn, before the connection has
        // necessarily switched to the replacement. Queue behind the current packet task.
        Battle match = battle;
        match.traceRespawn("event", player, "queued");
        var server = player.serverLevel().getServer();
        boolean keep = match.level.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY);
        PlayerKit requested = savedKit(player, match.team(player));
        long generation = match.rifleman.beginRespawn(player.getUUID(), keep, requested);
        server.tell(new net.minecraft.server.TickTask(server.getTickCount(), () -> {
            if (server.isPublished() || battle != match || match.closed || match.round.winner() != null
                    || !match.rifleman.finishRespawn(player.getUUID(), generation)) return;
            menu.invalidate();
            if (server.getPlayerList().getPlayer(player.getUUID()) != player || player.isRemoved()
                    || !player.isAlive() || match.team(player) == null || !menu.permits(match.team(player))) return;
            redeployAfterDeath(match, player);
        }));
    }

    private void redeployAfterDeath(Battle match, ServerPlayer player) {
        boolean deployed = match.deploy(player);
        match.traceRespawn("deferred", player, Boolean.toString(deployed));
        if (!deployed) {
            player.sendSystemMessage(Component.literal("Check your dimension and spawn space. Use /ba deploy, then /ba supply if needed."));
            return;
        }
        player.sendSystemMessage(Component.literal("Rejoined " + match.team(player) + "."));
        if (match.rifleman.pending(player.getUUID()))
            player.sendSystemMessage(Component.literal(match.supply(player, false).message()));
    }

    private void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        menu.invalidate();
        if (battle != null) battle.leave(event.getEntity().getUUID());
    }

    private void stopServer(ServerStoppingEvent event) {
        reset();
        result = "No battle yet.";
    }

    void stop() {
        if (battle == null) return;
        battle.close("Stopped by player");
        result = "Stopped. " + battle.status();
        finishRound();
    }

    private void reset() {
        menu.reset();
        lastRound = null;
        lastLevel.clear();
        if (battle != null) battle.close("Battle stopped");
        battle = null;
        plan.clear();
        field = null;
    }

    private void commands(RegisterCommandsEvent event) {
        var play = literal("play").executes(c -> play(c.getSource(), c.getSource().getPlayerOrException(), Side.NATO));
        for (Side side : Side.values()) play.then(literal(side.name().toLowerCase(Locale.ROOT))
                .executes(c -> play(c.getSource(), c.getSource().getPlayerOrException(), side)));
        var join = literal("join");
        for (Side side : Side.values()) join.then(literal(side.name().toLowerCase(Locale.ROOT))
                .executes(c -> join(c.getSource(), c.getSource().getPlayerOrException(), side)));
        event.getDispatcher().register(literal("ba")
                .requires(s -> s.getServer().isSingleplayer() && !s.getServer().isPublished()
                        && s.getEntity() instanceof ServerPlayer p && s.getServer().isSingleplayerOwner(p.getGameProfile()))
                .executes(c -> ok(c.getSource(), "/ba play [nato|edc] | supply | status | join nato/edc | watch | spectate | deploy | leave | stop | reset. Setup with cheats: sector, start, demo, kit"))
                .then(literal("status").executes(c -> ok(c.getSource(), battle == null
                        ? result + " Planned sectors: " + plan.size() : battle.status())))
                .then(play)
                .then(join)
                .then(literal("supply").executes(c -> kit(c.getSource(), c.getSource().getPlayerOrException(), false)))
                .then(literal("spectate").executes(c -> {
                    if (menu.quickPlay()) return fail(c.getSource(), MenuController.QUICK_NATO);
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    if (battle == null || p.level() != battle.level)
                        return fail(c.getSource(), "Start a battle in this dimension first.");
                    if (!p.isSpectator()) return fail(c.getSource(), "Switch to /gamemode spectator first. For HUD only use /ba watch.");
                    battle.spectate(p);
                    return ok(c.getSource(), "Following the active sector. Fly freely or use /ba spectate to recenter. /ba leave stops following.");
                }))
                .then(literal("watch").executes(c -> {
                    if (menu.quickPlay()) return fail(c.getSource(), MenuController.QUICK_NATO);
                    ServerPlayer p = c.getSource().getPlayerOrException();
                    if (battle == null || p.level() != battle.level || battle.team(p) != null)
                        return fail(c.getSource(), "Leave any faction and stand in the battle dimension.");
                    battle.leave(p.getUUID());
                    battle.watchers.add(p.getUUID());
                    return ok(c.getSource(), "Watching. Your game mode is unchanged. Use /ba leave to hide the HUD.");
                }))
                .then(literal("deploy").executes(c -> battle != null && battle.deploy(c.getSource().getPlayerOrException())
                        ? ok(c.getSource(), "Deployed.") : fail(c.getSource(), "Join first. Check the dimension and spawn terrain.")))
                .then(literal("leave").executes(c -> {
                    if (menu.quickPlay()) return fail(c.getSource(), "Use /ba stop to end the match or leave the world.");
                    if (battle != null) battle.leave(c.getSource().getPlayerOrException().getUUID());
                    return ok(c.getSource(), "Left battle.");
                }))
                .then(literal("kit").requires(s -> s.hasPermission(2))
                        .executes(c -> kit(c.getSource(), c.getSource().getPlayerOrException(), true)))
                .then(literal("sector").requires(s -> s.hasPermission(2))
                        .then(argument("radius", IntegerArgumentType.integer(3, 10)).executes(c ->
                                sector(c.getSource(), c.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(c, "radius")))))
                .then(literal("demo").requires(s -> s.hasPermission(2)).executes(c -> {
                    var p = c.getSource().getPlayerOrException();
                    if (battle != null || !plan.isEmpty()) return fail(c.getSource(), "Use /ba reset before a demo.");
                    return startCommand(c.getSource(), p, 8, 30, 120);
                }))
                .then(literal("start").requires(s -> s.hasPermission(2))
                        .then(argument("bots", IntegerArgumentType.integer(0, BattleMenu.MAX_BOTS_PER_SIDE))
                        .then(argument("tickets", IntegerArgumentType.integer(1, 1000))
                        .then(argument("seconds", IntegerArgumentType.integer(10, 3600))
                                .executes(c -> {
                                    if (plan.isEmpty()) return fail(c.getSource(), "Define sectors first with /ba sector.");
                                    return startCommand(c.getSource(), c.getSource().getPlayerOrException(),
                                            IntegerArgumentType.getInteger(c, "bots"), IntegerArgumentType.getInteger(c, "tickets"),
                                            IntegerArgumentType.getInteger(c, "seconds"));
                                })))))
                .then(literal("stop").executes(c -> {
                    if (battle == null) return fail(c.getSource(), "No battle.");
                    stop();
                    return ok(c.getSource(), "Stopped. Sectors retained.");
                }))
                .then(literal("reset").executes(c -> {
                    if (menu.quickPlay()) return fail(c.getSource(), "Leave Quick Play before editing a battlefield.");
                    reset();
                    result = "Reset.";
                    return ok(c.getSource(), "Battle and sector plan cleared.");
                })));
    }

    List<Sector> preview(ServerPlayer p) {
        if (!plan.isEmpty()) return List.copyOf(plan);
        if (menu.quickPlay()) return menu.quickRoute();
        return List.of(new Sector(p.blockPosition(), p.getDirection(), 6),
                new Sector(p.blockPosition().relative(p.getDirection(), 32), p.getDirection(), 6));
    }

    private static PlayerKit savedKit(ServerPlayer player, Side side) {
        var server = player.serverLevel().getServer();
        if (!server.isSingleplayer() || server.isPublished()
                || !server.isSingleplayerOwner(player.getGameProfile())) return null;
        return PlayerKitStore.local().snapshot().get(side == Side.NATO ? BattleMenu.Role.NATO : BattleMenu.Role.EDC);
    }

    int play(CommandSourceStack source, ServerPlayer p, Side side) {
        return play(source, p, side, savedKit(p, side));
    }

    int play(CommandSourceStack source, ServerPlayer p, Side side, PlayerKit requested) {
        if (!menu.permits(side)) return fail(source, MenuController.QUICK_NATO);
        if (!p.isAlive() || p.isCreative() || p.isSpectator())
            return fail(source, "Play in Survival or Adventure. For observation use /ba demo.");
        if (battle == null) {
            if (startCommand(source, p, 8, 30, 120) == 0) return 0;
        }
        if (battle.level != p.level()) return fail(source, "Return to the active battle dimension.");
        if (battle.team(p) != null && battle.team(p) != side) return fail(source, "Use /ba leave before changing sides.");
        if (battle.team(p) == null && join(source, p, side) == 0) return 0;
        battle.rifleman.enlist(p.getUUID(), requested);
        if (battle.rifleman.pending(p.getUUID())) p.sendSystemMessage(Component.literal(battle.supply(p, false).message()));
        return ok(source, side == battle.round.attacker()
                ? "Advance with " + side + ". Capture the marked sector."
                : "Hold the marked sector with " + side + ".");
    }

    private int sector(CommandSourceStack source, ServerPlayer p, int radius) {
        if (menu.quickPlay()) return fail(source, "Quick Play uses a fixed route.");
        if (battle != null || plan.size() >= 12 || (field != null && field != p.level()))
            return fail(source, "Stop the battle first. Use up to 12 sectors in one dimension.");
        field = p.serverLevel();
        BlockPos center = p.blockPosition();
        plan.add(new Sector(center, p.getDirection(), radius));
        menu.reset();
        return ok(source, "Sector " + plan.size() + " at " + center.toShortString() + " toward " + p.getDirection());
    }

    private int startCommand(CommandSourceStack source, ServerPlayer p, int bots, int tickets, int seconds) {
        if (menu.quickPlay()) return fail(source, "Confirm your weapon on the deployment screen.");
        String problem = start(p, bots, tickets, seconds);
        if (!problem.isEmpty()) return fail(source, problem);
        return ok(source, battle.round.attacker() + " attacks. " + battle.round.status());
    }

    // Only confirmed actions enter here. A failed check must not pin an automatic route or open a round.
    String start(ServerPlayer player, int bots, int tickets, int seconds) {
        if (!menu.allowsStart(player, bots, tickets, seconds))
            return "Quick Play requires the selected battlefield's preset in its private world.";
        // Commands allow a zero-bot practice round. The interactive setup requires at least one.
        if (bots < 0 || bots > BattleMenu.MAX_BOTS_PER_SIDE)
            return "Choose 0 to " + BattleMenu.MAX_BOTS_PER_SIDE + " bots per side.";
        boolean squads = bots > 0 && Boolean.getBoolean("brokenaccord.squadOrders");
        if (squads && bots > org.brokenaccord.squadcontroller.SquadController.MAX_MEMBERS)
            return "Squad orders support up to " + org.brokenaccord.squadcontroller.SquadController.MAX_MEMBERS
                    + " soldiers per side. Disable squad orders for a larger battle.";
        if (battle != null) return "Stop the current battle first.";
        var level = player.serverLevel();
        if (field != null && field != level) return "Return to the planned dimension or use /ba reset.";
        var route = preview(player);
        if (bots > 0) {
            if (level.getDifficulty() == Difficulty.PEACEFUL) return "Choose Easy, Normal or Hard for AI soldiers.";
            for (Side side : Side.values()) {
                if (route.getFirst().spawnOwner(level, side != menu.home(), bots, null) == null)
                    return "No clear " + side + " spawn. " + (plan.isEmpty()
                            ? "Choose a flatter area." : "Clear the first sector's spawn area or use /ba reset.");
            }
        }
        Battle next = new Battle(level, route, bots, tickets, seconds, menu.home(), menu.quickPlay());
        if (squads)
            next.squads = new org.brokenaccord.squadruntime.SquadRuntime(level);
        if (plan.isEmpty()) plan.addAll(route);
        field = level;
        battle = next;
        menu.started(bots, tickets, seconds);
        if (!menu.quickPlay()) {
            if (player.isSpectator()) battle.spectate(player);
            else battle.watchers.add(player.getUUID());
        }
        return "";
    }

    private int join(CommandSourceStack source, ServerPlayer p, Side team) {
        if (!menu.permits(team)) return fail(source, MenuController.QUICK_NATO);
        if (battle == null || p.level() != battle.level || p.isSpectator() || p.isCreative() || !p.isAlive())
            return fail(source, "Join in Survival or Adventure in the active dimension.");
        if (battle.team(p) != null) return fail(source, "Already enlisted. Use /ba deploy or /ba leave.");
        battle.leave(p.getUUID());
        battle.players.put(p.getUUID(), team);
        if (!battle.deploy(p)) {
            battle.leave(p.getUUID());
            if (!menu.quickPlay()) battle.watchers.add(p.getUUID());
            return fail(source, "Spawn obstructed. Clear space and rejoin.");
        }
        menu.invalidate();
        return ok(source, "Joined " + team + ".");
    }

    private int kit(CommandSourceStack source, ServerPlayer p, boolean override) {
        if (override && menu.quickPlay()) return fail(source, "Use Edit Loadout to choose your next NATO weapon.");
        if (battle == null || battle.team(p) == null) return fail(source, "Join a faction first.");
        var result = battle.supply(p, override);
        return result.issued() ? ok(source, result.message()) : fail(source, result.message());
    }

    private int ok(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }
    private int fail(CommandSourceStack source, String text) {
        source.sendFailure(Component.literal(text));
        return 0;
    }
}
