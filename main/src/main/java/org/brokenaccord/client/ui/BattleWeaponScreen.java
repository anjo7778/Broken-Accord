package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.View;

/** Large turning view of the player's real saved weapon for each side. Looking at one never changes the selected side. */
final class BattleWeaponScreen extends BattleScreen {
    private Role shown;
    /** Both are null in Quick Play, where only the player's own side exists. */
    private BattleButton nato;
    private BattleButton edc;
    private BattleTextBox details;
    private BattleTurntable model;
    private int stageLeft;
    private int stageBottom;

    BattleWeaponScreen(Screen parent, Role side) {
        super(BattleTheme.text("weapon.title", "Primary weapon"), parent);
        shown = side == Role.EDC ? Role.EDC : Role.NATO;
    }

    @Override protected Backdrop backdrop() { return Backdrop.STUDIO; }
    @Override protected int step() { return 2; }
    /** Follows the page underneath, so a look from the death screen does not stop the battle. */
    @Override public boolean isPauseScreen() { return parent == null || parent.isPauseScreen(); }

    @Override protected void layout() {
        int x = left + 8;
        if (BattleUi.quickPlay()) {
            nato = edc = null;
            stageLeft = x;
        } else {
            int column = column(right - left < 400 ? 36 : 28);
            nato = button(x, contentTop, column, BattleTheme.role(Role.NATO), () -> look(Role.NATO)).mark(Role.NATO);
            edc = button(x, contentTop + 23, column, BattleTheme.role(Role.EDC), () -> look(Role.EDC)).mark(Role.EDC);
            stageLeft = x + column + 8;
        }
        stageBottom = contentBottom - Math.max(46, (contentBottom - contentTop) * 26 / 100);
        model = addRenderableWidget(new BattleTurntable(stageLeft, contentTop + 18, right - 8 - stageLeft,
                stageBottom - contentTop - 18, BattleTheme.text("weapon.view", "Weapon view"),
                BattleWeaponModel.REST_YAW, BattleWeaponModel.REST_PITCH, true, this::weapon).copy(model));
        details = addRenderableWidget(new BattleTextBox(stageLeft, stageBottom + 3,
                Math.min(520, right - 8 - stageLeft), contentBottom - stageBottom - 3));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
        footer(1, 3, BattleTheme.text("weapon.reset", "Reset view"), model::reset);
    }

    private void look(Role side) {
        shown = side;
        model.reset();
        update();
    }

    @Override protected void update() {
        if (nato != null) {
            nato.selected(shown == Role.NATO);
            edc.selected(shown == Role.EDC);
        }
        View view = view();
        model.visible = !BattlePreview.missing(shown);
        MutableComponent text = Component.empty();
        if (!view.ready()) {
            details.text(text.append(view.message()));
            return;
        }
        if (BattlePreview.label(shown, view).isBlank()) {
            details.text(text.append(BattleTheme.text("weapon.none", "No weapon is reported for this side.")));
            return;
        }
        if (!BattleLoadout.rifle(view.playerKits().get(shown))) {
            details.text(text.append(BattleLoadout.noRifle()));
            return;
        }
        if (!model.visible) text.append(BattleDeployScreen.noModel()).append("\n");
        text.append(BattleTheme.text("weapon.yours", "Your saved weapon for %s. Change it in your loadout.", BattleTheme.role(shown)));
        text.append("\n").append(BattleTheme.text("weapon.no_stats",
                "Damage, range and magazine size are not reported by the battle, so they are not shown."));
        details.text(text);
    }

    private void weapon(GuiGraphics g, float yaw, float pitch) {
        BattleWeaponModel.draw(g, BattlePreview.weapon(shown), stageLeft, contentTop + 18, right - 8, stageBottom, yaw, pitch);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        String name = BattlePreview.label(shown, view());
        if (name.isBlank()) return;
        int end = right - 8;
        g.fill(stageLeft, contentTop, end, contentTop + 17, BattleTheme.BACKING);
        g.fill(stageLeft, contentTop, stageLeft + 2, contentTop + 17, BattleTheme.color(shown));
        BattleTheme.mark(g, shown, stageLeft + 7, contentTop + 4);
        BattleTheme.large(g, font, Component.literal(name), stageLeft + 22, contentTop + 5, 1,
                end - stageLeft - 28, BattleTheme.TEXT);
    }
}
