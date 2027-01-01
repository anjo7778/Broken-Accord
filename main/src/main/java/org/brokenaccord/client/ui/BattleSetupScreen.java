package org.brokenaccord.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;

/** Local settings only. This screen never sends an intent. */
public final class BattleSetupScreen extends BattleScreen {
    private final BattleDraft draft;
    private BattleStepper bots;
    private BattleStepper tickets;
    private BattleStepper seconds;
    private BattleTextBox details;
    private BattleButton next;
    private int column;

    public BattleSetupScreen(Screen parent) { this(parent, new BattleDraft()); }

    BattleSetupScreen(Screen parent, BattleDraft draft) {
        super(BattleTheme.text("setup.title", "Battle setup: Breakthrough"), parent);
        this.draft = draft;
    }

    @Override protected Backdrop backdrop() { return Backdrop.SCENE; }
    @Override protected int step() { return 0; }

    @Override protected void layout() {
        int x = left + 8;
        // Narrow windows give the number rows half the width, so their labels stay readable.
        column = column(right - left < 400 ? 50 : 42);
        bots = addRenderableWidget(new BattleStepper(x, contentTop, column,
                BattleTheme.text("setup.bots", "Bots per side"), 1, org.brokenaccord.BattleMenu.MAX_BOTS_PER_SIDE, 1, 4,
                value -> edit(new Settings(value, draft.settings.tickets(), draft.settings.secondsPerSector()))));
        tickets = addRenderableWidget(new BattleStepper(x, contentTop + 23, column,
                BattleTheme.text("setup.tickets", "NATO tickets"), 1, 1000, 1, 10,
                value -> edit(new Settings(draft.settings.botsPerSide(), value, draft.settings.secondsPerSector()))));
        Component perSector = BattleTheme.text("setup.seconds", "Seconds per sector");
        // The row's own limit for a label that stands still. The short form keeps the unit.
        if (font.width(perSector) > column - 66) perSector = BattleTheme.text("setup.seconds_short", "Sector seconds");
        seconds = addRenderableWidget(new BattleStepper(x, contentTop + 46, column, perSector, 10, 3600, 10, 60,
                value -> edit(new Settings(draft.settings.botsPerSide(), draft.settings.tickets(), value))));
        details = addRenderableWidget(new BattleTextBox(x, contentTop + 72, column, contentBottom - contentTop - 72));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
        footer(1, 3, BattleTheme.text("refresh", "Refresh"), () -> {
            BattleFeed.request();
            BattlePreview.refresh();
            update();
        });
        next = footer(2, 3, BattleTheme.text("setup.next", "Choose side"),
                () -> go(new BattleDeployScreen(this, draft))).primary();
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        BattleDetails.map(g, font, view(), left + 8 + column + 8, contentTop, right - 8, contentBottom);
    }

    private void edit(Settings settings) {
        String oldProblem = draft.settings.problem();
        if (!oldProblem.isEmpty() && !oldProblem.equals(settings.problem())
                && oldProblem.equals(notice().getString())) say(Component.empty());
        draft.edit(settings);
        update();
    }

    @Override protected void update() {
        View view = view();
        boolean active = view.stage() == Stage.ACTIVE;
        Settings settings = draft.shown(view);
        boolean locked = active || !view.ready();
        bots.show(settings.botsPerSide(), locked);
        tickets.show(settings.tickets(), locked);
        seconds.show(settings.secondsPerSector(), locked);
        next.reason(BattleFeed.busy() ? BattleTheme.text("checking", "Checking the current battle.")
                : !view.ready() ? Component.literal(view.message())
                : active || settings.problem().isEmpty() ? null : Component.literal(settings.problem()));

        MutableComponent text = Component.empty();
        if (!view.ready()) {
            details.text(text.append(view.message()).append("\n\n")
                    .append(BattleTheme.text("setup.unavailable", "Back keeps your world as it is.")));
            return;
        }
        if (active) text.append(BattleTheme.text("setup.active", "A battle is already running. Its settings are fixed.")).append("\n\n");
        else if (!settings.problem().isEmpty()) text.append(settings.problem()).append("\n\n");
        // Peaceful difficulty and similar blockers arrive as the view message.
        if (!view.message().isEmpty()) text.append(view.message()).append("\n\n");
        text.append(BattleTheme.text("setup.rules", "NATO attacks each sector in order. EDC wins if tickets or time run out."))
                .append("\n\n").append(BattleTheme.text("setup.your_weapons", "Your weapon: %s for NATO, %s for EDC", view.natoWeapon(), view.edcWeapon()))
                .append("\n").append(view.ragdoll()
                        ? BattleTheme.text("setup.ragdoll", "Ragdoll mod detected.")
                        : BattleTheme.text("setup.no_ragdoll", "Ragdoll mod not installed. Standard deaths are used."))
                // The map shows the same route. The written version serves narration and exact positions.
                .append("\n\n").append(BattleDetails.route(view));
        details.text(text);
    }
}
