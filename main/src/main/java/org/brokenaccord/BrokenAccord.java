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
    private final List<Sector> plan = new ArrayList<>();
    private ServerLevel field;
    private String result = "No battle yet.";

    public BrokenAccord() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::tick);
        bus.addListener(this::damage);
        bus.addListener(EventPriority.LOWEST, this::death);
        bus.addListener(this::respawn);
        bus.addListener(this::logout);
        bus.addListener(this::stopServer);
    }

    private void tick(ServerTickEvent.Post event) {
        if (battle == null || battle.level.getServer() != event.getServer()) return;
        battle.tick();
        if (battle.closed) {
            result = battle.status();
            battle = null;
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
        if (from != null && from == to && actor != victim) event.setCanceled(true);
        else if (actor instanceof Soldier && to != null && from != null) battle.hits++;
    }

    private void death(LivingDeathEvent event) {
        if (battle != null && event.getEntity() instanceof ServerPlayer player && player.level() == battle.level
                && battle.team(player) != null && !player.isCreative() && !player.isSpectator()) {
            battle.round.death(battle.team(player));
        }
    }

    private void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (battle != null && !event.isEndConquered() && event.getEntity() instanceof ServerPlayer player
                && battle.team(player) != null && !battle.deploy(player))
            player.sendSystemMessage(Component.literal("Return to the battle dimension and use /ba deploy."));
    }

    private void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (battle != null) battle.players.remove(event.getEntity().getUUID());
    }

    private void stopServer(ServerStoppingEvent event) {
        reset();
        result = "No battle yet.";
    }

    private void reset() {
        if (battle != null) battle.close("Battle stopped");
        battle = null;
        plan.clear();
        field = null;
    }

    private void commands(RegisterCommandsEvent event) {
        var join = literal("join");
        for (Side side : Side.values()) join.then(literal(side.name().toLowerCase(Locale.ROOT))
                .executes(c -> join(c.getSource(), c.getSource().getPlayerOrException(), side)));
        event.getDispatcher().register(literal("ba")
                .executes(c -> ok(c.getSource(), "/ba status | join nato/edc | deploy | leave. Operators: sector <radius>, start <bots> <tickets> <seconds>, demo, kit, stop, reset"))
                .then(literal("status").executes(c -> ok(c.getSource(), battle == null
                        ? result + " Planned sectors: " + plan.size() : battle.status())))
                .then(join)
                .then(literal("deploy").executes(c -> battle != null && battle.deploy(c.getSource().getPlayerOrException())
                        ? ok(c.getSource(), "Deployed.") : fail(c.getSource(), "Join first. Check the dimension and spawn terrain.")))
                .then(literal("leave").executes(c -> {
                    if (battle != null) battle.players.remove(c.getSource().getPlayerOrException().getUUID());
                    return ok(c.getSource(), "Left battle.");
                }))
                .then(literal("kit").requires(s -> s.hasPermission(2))
                        .executes(c -> kit(c.getSource(), c.getSource().getPlayerOrException())))
                .then(literal("sector").requires(s -> s.hasPermission(2))
                        .then(argument("radius", IntegerArgumentType.integer(3, 10)).executes(c ->
                                sector(c.getSource(), c.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(c, "radius")))))
                .then(literal("demo").requires(s -> s.hasPermission(2)).executes(c -> {
                    var p = c.getSource().getPlayerOrException();
                    if (battle != null || !plan.isEmpty()) return fail(c.getSource(), "Use /ba reset before a demo.");
                    for (int i = 0; i < 3; i++) plan.add(new Sector(p.blockPosition().relative(p.getDirection(), i * 32), p.getDirection(), 6));
                    field = p.serverLevel();
                    return start(c.getSource(), 4, 30, 120);
                }))
                .then(literal("start").requires(s -> s.hasPermission(2))
                        .then(argument("bots", IntegerArgumentType.integer(0, 24))
                        .then(argument("tickets", IntegerArgumentType.integer(1, 1000))
                        .then(argument("seconds", IntegerArgumentType.integer(10, 3600))
                                .executes(c -> start(c.getSource(), IntegerArgumentType.getInteger(c, "bots"),
                                        IntegerArgumentType.getInteger(c, "tickets"), IntegerArgumentType.getInteger(c, "seconds")))))))
                .then(literal("stop").requires(s -> s.hasPermission(2)).executes(c -> {
                    if (battle == null) return fail(c.getSource(), "No battle.");
                    battle.close("Stopped by operator");
                    result = "Stopped. " + battle.status();
                    battle = null;
                    return ok(c.getSource(), "Stopped. Sectors retained.");
                }))
                .then(literal("reset").requires(s -> s.hasPermission(2)).executes(c -> {
                    reset();
                    result = "Reset.";
                    return ok(c.getSource(), "Battle and sector plan cleared.");
                })));
    }

    private int sector(CommandSourceStack source, ServerPlayer p, int radius) {
        if (battle != null || plan.size() >= 12 || (field != null && field != p.level()))
            return fail(source, "Stop the battle first. Use up to 12 sectors in one dimension.");
        field = p.serverLevel();
        BlockPos center = p.blockPosition();
        plan.add(new Sector(center, p.getDirection(), radius));
        return ok(source, "Sector " + plan.size() + " at " + center.toShortString() + " toward " + p.getDirection());
    }

    private int start(CommandSourceStack source, int bots, int tickets, int seconds) {
        if (battle != null || plan.isEmpty()) return fail(source, "Stop any battle and define sectors first.");
        if (bots > 0 && field.getDifficulty() == Difficulty.PEACEFUL) return fail(source, "Bots require non-Peaceful difficulty.");
        battle = new Battle(field, plan, bots, tickets, seconds);
        return ok(source, "NATO attacks. /ba join nato or /ba join edc. " + battle.status());
    }

    private int join(CommandSourceStack source, ServerPlayer p, Side team) {
        if (battle == null || p.level() != battle.level || p.isSpectator() || p.isCreative() || !p.isAlive())
            return fail(source, "Join in Survival or Adventure in the active dimension.");
        if (battle.team(p) != null) return fail(source, "Already enlisted. Use /ba deploy or /ba leave.");
        battle.players.put(p.getUUID(), team);
        return ok(source, "Joined " + team + (battle.deploy(p) ? "." : ". Spawn obstructed. Use /ba deploy later."));
    }

    private int kit(CommandSourceStack source, ServerPlayer p) {
        if (battle == null || battle.team(p) == null) return fail(source, "Join a faction first.");
        if (p.getInventory().items.stream().filter(stack -> stack.isEmpty()).count() < 2)
            return fail(source, "Free two inventory slots.");
        Weapons.Kit kit = battle.weapons.kit(battle.team(p));
        p.getInventory().add(kit.weapon());
        p.getInventory().add(kit.supply());
        return ok(source, kit.rifle() ? "Rifle and ammunition issued." : "Bow and arrows issued.");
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
