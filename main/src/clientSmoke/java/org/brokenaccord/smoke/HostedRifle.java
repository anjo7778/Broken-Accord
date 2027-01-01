package org.brokenaccord.smoke;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.client.PlayerLoadouts;

/** Independent expectations for the stock hosted TaCZ pack. Never derive an expected ID from the issuing code. */
enum HostedRifle {
    M4A1(Role.NATO, "tacz:m4a1", "tacz:556x45"),
    MK18(Role.NATO, "tacz:mk18", "tacz:556x45"),
    HK416D(Role.NATO, "tacz:hk416d", "tacz:556x45"),
    AK47(Role.EDC, "tacz:ak47", "tacz:762x39"),
    AK74M(Role.EDC, "tacz:ak74m", "tacz:545x39"),
    AK12(Role.EDC, "tacz:ak12", "tacz:545x39");

    final Role role;
    final String id, reserve;
    final PlayerKit pick;

    HostedRifle(Role role, String id, String reserve) {
        this.role = role;
        this.id = id;
        this.reserve = reserve;
        pick = PlayerKit.valueOf(name());
    }

    static List<PlayerKit> offered(Role role) {
        List<PlayerKit> expected = switch (role) {
            case NATO -> List.of(PlayerKit.M4A1, PlayerKit.MK18, PlayerKit.HK416D);
            case EDC -> List.of(PlayerKit.AK47, PlayerKit.AK74M, PlayerKit.AK12);
            default -> throw new IllegalArgumentException("No weapons for " + role);
        };
        require(PlayerLoadouts.choices(role).equals(expected), "stock weapon list changed");
        return expected;
    }

    static void choose(Minecraft mc, AbstractWidget options, Role side, PlayerKit target) {
        var expected = offered(side);
        int index = expected.indexOf(target);
        require(options.getClass().getSimpleName().equals("BattleList")
                && mc.screen.children().stream().filter(c -> c.getClass().getSimpleName().equals("BattleList")).count() == 1
                && index > 0 && mc.screen.getFocused() == options, "expected one weapons list");
        try {
            var field = options.getClass().getDeclaredField("rows");
            var cursor = options.getClass().getDeclaredMethod("cursor");
            require(field.trySetAccessible() && cursor.trySetAccessible(), "cannot observe editor");
            var rows = (List<?>) field.get(options);
            require(rows.size() == expected.size() && Integer.valueOf(0).equals(cursor.invoke(options)),
                    "wrong stock menu or initial focus");
            for (int i = 0; i < rows.size(); i++) {
                var row = rows.get(i);
                var label = row.getClass().getDeclaredMethod("label");
                var on = row.getClass().getDeclaredMethod("selected");
                require(label.trySetAccessible() && on.trySetAccessible()
                        && ((Component)label.invoke(row)).getString().equals(expected.get(i).label())
                        && Boolean.valueOf(i == 0).equals(on.invoke(row)), "wrong weapon row " + i);
            }
            // Inspect the last row and return without changing the draft.
            int last = expected.size() - 1;
            require(options.visible && options.active && options.isFocused()
                    && mc.screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0) && mc.screen.getFocused() == options
                    && Integer.valueOf(last).equals(cursor.invoke(options)), "End missed the final rifle");
            chosen(mc, expected.getFirst());
            for (int i = last - 1; i >= 0; --i) {
                require(mc.screen.keyPressed(GLFW.GLFW_KEY_UP, 0, 0) && mc.screen.getFocused() == options
                        && Integer.valueOf(i).equals(cursor.invoke(options)), "Up missed rifle row " + i);
                chosen(mc, expected.getFirst());
            }
            for (int i = 1; i <= index; i++)
                require(mc.screen.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0) && mc.screen.getFocused() == options
                        && Integer.valueOf(i).equals(cursor.invoke(options)), "failed to reach weapon row " + i);
            require(mc.screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Enter did not choose " + target);
            chosen(mc, target);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot observe weapon list", error);
        }
    }

    static void chosen(Minecraft mc, PlayerKit target) {
        try {
            var choice = mc.screen.getClass().getDeclaredMethod("chosen");
            require(choice.trySetAccessible() && choice.invoke(mc.screen) == target, "wrong editor draft");
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot observe weapon draft", error);
        }
    }

    void weapon(ItemStack stack) {
        try {
            var guns = Class.forName("com.tacz.guns.api.item.IGun");
            Object gun = guns.getMethod("getIGunOrNull", ItemStack.class).invoke(null, stack);
            require(gun != null && stack.getCount() == 1
                    && id.equals(guns.getMethod("getGunId", ItemStack.class).invoke(gun, stack).toString())
                    && Integer.valueOf(29).equals(guns.getMethod("getCurrentAmmoCount", ItemStack.class).invoke(gun, stack))
                    && Boolean.TRUE.equals(guns.getMethod("hasBulletInBarrel", ItemStack.class).invoke(gun, stack)),
                    "wrong weapon or initial load for " + id);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot inspect weapon", error);
        }
    }

    String verify(Player player) {
        var main = player.getMainHandItem();
        weapon(main);
        var items = player.getInventory().items.stream().filter(i -> !i.isEmpty()).toList();
        require(items.size() == 2 && items.contains(main), "unexpected items at deployment");
        var stack = items.get(0) == main ? items.get(1) : items.get(0);
        try {
            var rounds = Class.forName("com.tacz.guns.api.item.IAmmo");
            var ammo = rounds.getMethod("getIAmmoOrNull", ItemStack.class).invoke(null, stack);
            require(ammo != null && stack.getCount() == 30
                    && reserve.equals(rounds.getMethod("getAmmoId", ItemStack.class).invoke(ammo, stack).toString()),
                    "wrong automatic reserve for " + id);
            return id;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot inspect reserve", error);
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
