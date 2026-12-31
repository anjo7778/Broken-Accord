package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.View;

/** Large view of the weapon each side is issued. Looking at one never changes the selected side. */
final class BattleWeaponScreen extends BattleScreen {
    private Role shown;
    private BattleButton nato;
    private BattleButton edc;
    private BattleTextBox details;
    private int stageLeft;
    private int stageBottom;

    BattleWeaponScreen(Screen parent, Role side) {
        super(BattleTheme.text("weapon.title", "Primary weapon"), parent);
        shown = side == Role.EDC ? Role.EDC : Role.NATO;
    }

    @Override protected boolean scene() { return true; }

    @Override protected void layout() {
        int x = left + 8;
        int column = column(36);
        nato = button(x, contentTop, column, BattleTheme.role(Role.NATO), () -> look(Role.NATO)).mark(Role.NATO);
        edc = button(x, contentTop + 23, column, BattleTheme.role(Role.EDC), () -> look(Role.EDC)).mark(Role.EDC);
        stageLeft = x + column + 8;
        stageBottom = contentTop + (contentBottom - contentTop) * 55 / 100;
        details = addRenderableWidget(new BattleTextBox(stageLeft, stageBottom + 4,
                right - 8 - stageLeft, contentBottom - stageBottom - 4));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
    }

    private void look(Role side) {
        shown = side;
        update();
    }

    private String weapon() {
        View view = view();
        return shown == Role.EDC ? view.edcWeapon() : view.natoWeapon();
    }

    @Override protected void update() {
        nato.selected(shown == Role.NATO);
        edc.selected(shown == Role.EDC);
        View view = view();
        MutableComponent text = Component.empty();
        if (!view.ready()) {
            details.text(text.append(view.message()));
            return;
        }
        if (weapon().isBlank()) text.append(BattleTheme.text("weapon.none", "No weapon is reported for this side."));
        else text.append(BattleTheme.text("weapon.issued", "Issued to every %s. No alternatives are available yet.", BattleTheme.role(shown)))
                .append("\n").append(BattleTheme.text("deploy.fallback", "The kit falls back to a bow if a gun cannot be created."));
        text.append("\n\n").append(BattleTheme.text("weapon.stats",
                "Damage, range and magazine size are not reported by the battle, so they are not shown. The picture is an illustration."));
        details.text(text);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        int end = right - 8;
        String weapon = weapon();
        BattleTheme.stage(g, stageLeft, contentTop, end, stageBottom);
        g.fill(stageLeft + 1, contentTop + 1, end - 1, contentTop + 19, 0xD01B1E21);
        BattleTheme.mark(g, shown, stageLeft + 6, contentTop + 5);
        if (weapon.isBlank()) return;
        BattleTheme.large(g, font, Component.literal(weapon), stageLeft + 22, contentTop + 6, 1,
                end - stageLeft - 28, BattleTheme.TEXT);
        g.drawManaged(() -> BattleArt.weapon(g, weapon, stageLeft + 12, contentTop + 25, end - 12, stageBottom - 6));
    }
}
