package org.brokenaccord.smoke;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;
import org.brokenaccord.BrokenAccord;

/** One synchronous preflight inside the verified disposable demo, before the first active tick. */
final class HostedDeployment {
    private final MinecraftServer server;
    private final ServerPlayer player;
    private final Settings workload;

    HostedDeployment(MinecraftServer server, ServerPlayer player, Settings workload) {
        this.server = server;
        this.player = player;
        this.workload = workload;
    }

    private Reply send(View previous, Action action) {
        return BattleMenu.handle(server, player.getUUID(), previous, action, workload);
    }

    private View read() {
        var reply = send(null, Action.READ);
        check(reply.accepted(), "read");
        return reply.view();
    }

    private void rejected(View previous, Action action, String name) {
        var reply = send(previous, action);
        // A previously allowed action must be rejected as stale. A disabled action should explain why.
        check(!reply.accepted() && reply.view().ready() && !reply.message().isBlank()
                && (previous.allows(action) || reply.view().allows(action)
                    ? reply.message().contains("Review the updated preview")
                    : reply.message().equals(previous.reason(action))), name);
    }

    private void command(String command, int expected) {
        var source = player.createCommandSourceStack().withSuppressedOutput();
        try {
            int result = server.getCommands().getDispatcher().execute(command, source);
            check(result == expected, command + " returned " + result);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException error) {
            throw new IllegalStateException("Could not dispatch " + command, error);
        }
    }

    private List<ItemStack> copy() {
        return player.getInventory().items.stream().map(ItemStack::copy).toList();
    }

    private void unchanged(List<ItemStack> snapshot, int weapon, int supply) {
        for (int i = 0; i < snapshot.size(); i++) {
            if (i == weapon || i == supply) continue;
            check(ItemStack.matches(snapshot.get(i), player.getInventory().getItem(i)), "slot_" + i);
        }
    }

    void enter(Point anchor, boolean mods) {
        var level = server.overworld();
        check(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                && player.level() == level && server.isSingleplayerOwner(player.getGameProfile()), "owner");
        var before = copy();
        var inv = player.getInventory();
        int selected = inv.selected;
        // No terrain edits. The flat demo has no support at this height, even at the lowest spawn candidate.
        player.teleportTo(level, anchor.x() + 0.5, anchor.y() + 12, anchor.z() + 0.5, 0, 0);
        var sky = read();
        var blocked = send(sky, Action.NATO);
        check(sky.allows(Action.NATO) && !blocked.accepted() && blocked.message().contains("No clear NATO spawn")
                && blocked.view().stage() == Stage.SETUP && blocked.view().revision().equals(sky.revision()),
                "unsupported_spawn");
        command("ba play", 0);
        command("ba play edc", 0);
        command("ba demo", 0);
        check(sky.equals(read()), "failed_start_mutated_setup");
        player.teleportTo(level, anchor.x() + 0.5, anchor.y(), anchor.z() + 0.5, 0, 0);
        // An explicit start needs an authored plan even when automatic deployment would succeed.
        command("ba start 4 31 120", 0);
        rejected(sky, Action.NATO, "moved_preview");
        var empty = read();
        check(empty.stage() == Stage.SETUP && empty.freeSlots() >= 4 && !empty.route().equals(sky.route())
                && BrokenAccord.profileCounters(level).isEmpty() && BrokenAccord.lastRound(level).isEmpty(),
                "preflight_state");
        unchanged(before, -1, -1);

        var filled = new ArrayList<Integer>();
        var filler = new ItemStack[before.size()];
        int a, b;
        try {
            // Only occupy empty main-inventory slots. No tick, pickup or item drop between actions.
            for (int i = 0; i < before.size(); i++) if (before.get(i).isEmpty()) {
                filled.add(i);
                filler[i] = new ItemStack(Items.STONE);
                inv.setItem(i, filler[i]);
            }
            a = filled.get(0);
            b = filled.get(1);
            var packed = copy();
            rejected(empty, Action.NATO, "stale_space");
            var full = read();
            unchanged(packed, -1, -1);
            var joined = send(full, Action.NATO);
            check(full.freeSlots() == 0 && joined.accepted() && joined.view().role() == Role.NATO
                    && joined.view().settings().equals(workload) && joined.view().freeSlots() == 0
                    && joined.view().reason(Action.SUPPLY).contains("two inventory slots"), "full");
            rejected(full, Action.NATO, "duplicate_deploy");
            rejected(joined.view(), Action.SUPPLY, "zero_slots");
            command("ba supply", 0);
            command("ba kit", 0);
            unchanged(packed, -1, -1);

            inv.setItem(a, ItemStack.EMPTY);
            var one = read();
            check(one.freeSlots() == 1 && !one.allows(Action.SUPPLY), "one_slot");
            rejected(one, Action.SUPPLY, "partial_kit");
            command("ba supply", 0);
            command("ba kit", 0);
            check(inv.getItem(a).isEmpty(), "partial_write");
            unchanged(packed, a, -1);

            inv.setItem(b, ItemStack.EMPTY);
            rejected(one, Action.SUPPLY, "stale_supply");
            check(inv.getItem(a).isEmpty() && inv.getItem(b).isEmpty(), "stale_write");
            var two = read();
            check(two.freeSlots() == 2 && two.allows(Action.SUPPLY), "two_slots");
            var issued = send(two, Action.SUPPLY);
            check(issued.accepted() && issued.view().freeSlots() == 0
                    && !issued.view().allows(Action.SUPPLY), "supply");
            unchanged(packed, a, b);
        } finally {
            for (int slot : filled) if (inv.getItem(slot) == filler[slot]) inv.setItem(slot, ItemStack.EMPTY);
            inv.setChanged();
            player.containerMenu.broadcastChanges();
        }

        ItemStack first = inv.getItem(a), second = inv.getItem(b);
        ItemStack weapon = first.getCount() == 1 ? first : second;
        ItemStack ammo = weapon == first ? second : first;
        check(weapon.getCount() == 1 && ammo.getCount() == (mods ? 30 : 32)
                && (mods ? tacz(weapon) && tacz(ammo) : weapon.is(Items.BOW) && ammo.is(Items.ARROW)), "kit");
        unchanged(before, a, b);

        var supplied = read();
        var after = copy();
        Long match = BrokenAccord.profileCounters(level).get("matchId");
        check(supplied.freeSlots() == empty.freeSlots() - 2, "kit_slots");
        rejected(supplied, Action.SUPPLY, "repeat_supply");
        var left = send(supplied, Action.LEAVE);
        check(left.accepted() && left.view().role() == Role.NONE && left.view().stage() == Stage.ACTIVE
                && left.view().allows(Action.NATO), "leave");
        var back = send(left.view(), Action.NATO);
        check(back.accepted() && back.view().role() == Role.NATO && !back.view().allows(Action.SUPPLY)
                && back.view().freeSlots() == supplied.freeSlots() && back.view().objective().tickets() == workload.tickets(),
                "rejoin");
        check(match != null && match.equals(BrokenAccord.profileCounters(level).get("matchId"))
                && inv.selected == selected, "same_match");
        unchanged(after, -1, -1);
        command("ba supply", 0);
        command("ba play edc", 0);
        check(read().role() == Role.NATO, "unauthorized_switch");
        command("ba leave", 1);
        command("ba play edc", 1);
        var defender = read();
        check(defender.role() == Role.EDC && !defender.allows(Action.SUPPLY), "defend");
        unchanged(after, -1, -1);
        command("ba leave", 1);
        command("ba play", 1);
        var attacker = read();
        check(attacker.role() == Role.NATO && !attacker.allows(Action.SUPPLY)
                && attacker.objective().tickets() == workload.tickets() && attacker.route().equals(back.view().route())
                && match.equals(BrokenAccord.profileCounters(level).get("matchId")) && inv.selected == selected,
                "attack");
        unchanged(after, -1, -1);
        LogUtils.getLogger().info("BA_CLIENT COMMANDS PASS blockedStarts=3 missingPlan=1 supplyDenied=5 directSwitchDenied=1 sides=NATO,EDC,NATO kits=1");
        LogUtils.getLogger().info("BA_CLIENT PREFLIGHT PASS scripted=true blocked=1 moved=1 duplicateDeploy=1 slots=0,1,2 kits=1 rejoined=true");
    }

    private static boolean tacz(ItemStack stack) {
        return "tacz".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace());
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("Deployment check failed at " + label);
    }
}
