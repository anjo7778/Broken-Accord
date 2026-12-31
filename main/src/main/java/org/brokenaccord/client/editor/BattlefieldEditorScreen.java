package org.brokenaccord.client.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview.Status;
import org.brokenaccord.client.editor.BattlefieldDraft.Field;
import org.brokenaccord.client.editor.EditorGateway.*;

import static org.brokenaccord.client.editor.BattlefieldDraft.Field.*;

/** Optional V0.2 screen. Construction and opening never submit a request. */
public final class BattlefieldEditorScreen extends Screen {
    private enum Page {
        PLAN("Plan"), SECTOR("Sector"), BOUNDS("Bounds"), NATO("NATO"), EDC("EDC"), REVIEW("Review");
        final String label;
        Page(String label) { this.label = label; }
    }

    private enum Confirm {
        REMOVE("Remove sector", "Remove this sector from the draft? Later sectors will move up one place."),
        LOAD("Load preset", "Replace this draft with the selected preset? Unsaved edits will be lost."),
        APPLY("Apply plan", "Replace the server setup plan with this draft? This does not deploy anyone."),
        EXIT("Discard draft", "Leave the editor? Unsaved draft changes will be lost.");

        final String button, question;
        Confirm(String button, String question) { this.button = button; this.question = question; }
    }

    private static final int TEXT = 0xFFF3EDE0, MUTED = 0xFFC1C7CB, AMBER = 0xFFFFB32C;
    private static final int PANEL = 0xFF1B1E21, LINE = 0xFF4A5157;
    private record Label(String text, int x, int y, int width, int color) {}

    private final Screen parent;
    private final EditorGateway gateway;
    private final BattlefieldDraft draft;
    private final BattlefieldPlan original;
    private final List<Label> labels = new ArrayList<>();
    private final List<Runnable> availability = new ArrayList<>();
    private Page page = Page.PLAN;
    private Confirm confirm;
    private BattlefieldMap map;
    private String notice = "";
    private int issue, presetIndex;
    private int left, top, span, body, form, footer;
    private Button counter;

    public BattlefieldEditorScreen(Screen parent, BattlefieldPlan plan) {
        this(parent, plan, EditorGateway.OFFLINE);
    }

    public BattlefieldEditorScreen(Screen parent, BattlefieldPlan plan, EditorGateway gateway) {
        super(Component.literal("Battlefield draft"));
        this.parent = parent;
        this.gateway = Objects.requireNonNull(gateway);
        original = Objects.requireNonNull(plan);
        draft = new BattlefieldDraft(plan, gateway.access());
    }

    @Override protected void init() {
        labels.clear();
        availability.clear();
        counter = null;
        span = Math.min(600, width - 24);
        left = (width - span) / 2;
        top = Math.max(8, (height - 300) / 2);
        body = top + 62;
        footer = height - top - 20;
        form = Math.min(308, span - Math.max(104, span / 3) - 6);
        if (width < 320 || height < 240) {
            button(Math.max(0, width / 2 - 48), height / 2 + 8, 96, "Back", this::close);
            return;
        }
        if (confirm != null) {
            button(left, footer, (span - 4) / 2, "Cancel", this::cancel);
            button(left + (span + 4) / 2, footer, (span - 4) / 2, confirm.button, this::confirmed);
            return;
        }
        int index = 0;
        for (Page target : Page.values()) {
            int x = left + index * span / 6;
            int w = left + (++index) * span / 6 - x - 2;
            Button tab = button(x, top + 16, w, target.label, () -> change(target));
            enable(tab, () -> draft.editable() && page != target && (draft.size() > 0
                    || target == Page.PLAN || target == Page.BOUNDS || target == Page.REVIEW));
        }
        enable(button(left, top + 39, 42, "Prev", () -> select(-1)),
                () -> draft.editable() && draft.selected() > 0);
        enable(button(left + span - 42, top + 39, 42, "Next", () -> select(1)),
                () -> draft.editable() && draft.selected() + 1 < draft.size());

        switch (page) {
            case PLAN -> planForm();
            case SECTOR -> sectorForm();
            case BOUNDS -> boundsForm();
            case NATO, EDC -> gridForm();
            case REVIEW -> review();
        }

        counter = button(left + span - 48, footer - 26, 48, "", () -> {
            issue = (issue + 1) % draft.issues().size();
            notice = "";
            announce(status());
            update();
        });
        counter.setTooltip(Tooltip.create(Component.literal("Next validation issue")));
        button(left, footer, 50, "Back", this::onClose);
        if (page == Page.REVIEW) {
            int start = left + 54;
            int i = 0;
            for (Action action : Action.values()) {
                int x = start + i * (span - 54) / 4;
                int w = start + (++i) * (span - 54) / 4 - x - 2;
                String label = switch (action) {
                    case PREVIEW -> "Preview";
                    case APPLY -> "Apply";
                    case SAVE -> "Save";
                    case LOAD -> "Load";
                };
                Button b = button(x, footer, w, label, () -> request(action));
                String reason = draft.blocked(action, preset());
                b.active = reason.isEmpty();
                if (!b.active) b.setTooltip(Tooltip.create(Component.literal(reason)));
            }
        } else {
            Button undo = button(left + 54, footer, 100, "Reset input", () -> {
                draft.resetInputs();
                changed();
                rebuildWidgets();
            });
            undo.setTooltip(Tooltip.create(Component.literal("Restore incomplete fields to the last readable values.")));
            enable(undo, () -> !draft.inputError().isEmpty());
            label("Local edits only", left + 160, footer + 6, span - 160, MUTED);
        }
        update();
    }

    private Button button(int x, int y, int w, String title, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(title), b -> action.run())
                .bounds(x, y, w, 20).build());
    }

    private void enable(Button b, BooleanSupplier condition) {
        availability.add(() -> b.active = condition.getAsBoolean());
    }

    private void label(String text, int x, int y, int w, int color) {
        labels.add(new Label(text, x, y, w, color));
    }

    private void hint(String text, int offset) {
        label(text, left, body + offset, form, MUTED);
    }

    private Team team() { return page == Page.EDC ? Team.EDC : Team.NATO; }

    private void field(Field field, int offset, int slot, int count) {
        int x = left + slot * (form + 4) / count;
        int w = left + (slot + 1) * (form + 4) / count - 4 - x;
        int y = body + offset;
        label(field.label, x, y, w, MUTED);
        EditBox box = addRenderableWidget(new EditBox(font, x, y + 10, w, 18, Component.literal(field.label)));
        String help = switch (field) {
            case PLAN, NAME -> "Use 1 to 64 characters without control or formatting codes.";
            case RADIUS -> "3 to 10 blocks. Leave space between capture zones.";
            case GAP -> "1 to 32 blocks from the capture edge to row one.";
            case RIGHT -> "From -32 to 32. Positive goes right when facing the NATO advance.";
            case UP -> "From -16 to 16 relative to the sector center.";
            case COLUMNS -> "Choose an odd width from 1 to " + org.brokenaccord.DeploymentLayout.MAX_COLUMNS + ".";
            case ROWS -> "1 to 9 rows extending away from the objective.";
            case MIN_Y, MAX_Y, Y -> "Whole block height from -2048 to 2047. World limits may be tighter.";
            default -> "Whole block coordinate from -29999984 to 29999984.";
        };
        box.setTooltip(Tooltip.create(Component.literal(help)));
        box.setMaxLength(field == PLAN || field == NAME ? 128 : 16);
        box.setValue(draft.value(field, team()));
        box.setResponder(value -> {
            draft.edit(field, value, team());
            changed();
        });
    }

    private void planForm() {
        field(PLAN, 1, 0, 1);
        int half = (form - 4) / 2;
        enable(button(left, body + 34, half, "Add after", () -> {
            draft.add();
            change(Page.SECTOR);
        }), () -> draft.editable() && draft.size() < BattlefieldPlan.MAX_SECTORS);
        enable(button(left + half + 4, body + 34, half, "Remove", () -> ask(Confirm.REMOVE)),
                () -> draft.editable() && draft.size() > 0);
        enable(button(left, body + 58, half, "Earlier", () -> move(-1)),
                () -> draft.editable() && draft.selected() > 0);
        enable(button(left + half + 4, body + 58, half, "Later", () -> move(1)),
                () -> draft.editable() && draft.selected() + 1 < draft.size());
        hint("Capture order  /  12 maximum", 85);
    }

    private void sectorForm() {
        field(NAME, 1, 0, 1);
        field(X, 34, 0, 3);
        field(Y, 34, 1, 3);
        field(Z, 34, 2, 3);
        field(RADIUS, 67, 0, 3);
        int x = left + (form + 4) / 3;
        label("NATO advance", x, body + 67, left + form - x, MUTED);
        enable(button(x, body + 77, left + form - x, draft.sector().facing().name(), () -> {
            draft.rotate();
            change(page);
        }), draft::editable);
    }

    private void boundsForm() {
        field(MIN_X, 1, 0, 3);
        field(MIN_Y, 1, 1, 3);
        field(MIN_Z, 1, 2, 3);
        field(MAX_X, 34, 0, 3);
        field(MAX_Y, 34, 1, 3);
        field(MAX_Z, 34, 2, 3);
        hint("Both corners are inclusive.", 70);
        hint("Allow 4 above and below center.", 83);
    }

    private void gridForm() {
        field(GAP, 1, 0, 3);
        field(RIGHT, 1, 1, 3);
        field(UP, 1, 2, 3);
        field(COLUMNS, 34, 0, 2);
        field(ROWS, 34, 1, 2);
        hint(page == Page.NATO ? "Behind the capture edge" : "Ahead of the capture edge", 70);
        hint("2 apart. Use NATO's right.", 83);
    }

    private void review() {
        if (draft.preview().isPresent()) {
            SectorReport report = draft.preview().get().reports().get(draft.selected());
            feedback("NATO", report.nato(), 2);
            feedback("EDC", report.edc(), 29);
        } else {
            hint("Terrain unchecked", 2);
            hint("Preview checks all sectors.", 16);
        }
        List<Preset> presets = draft.access().presets();
        hint("Preset  /  click to cycle", 58);
        String title = presets.isEmpty() ? "No presets" : (presetIndex + 1) + "/" + presets.size()
                + "  " + presets.get(presetIndex).name();
        Button cycle = button(left, body + 72, form, title, () -> {
            presetIndex = (presetIndex + 1) % presets.size();
            rebuildWidgets();
        });
        cycle.active = !draft.busy() && presets.size() > 1 && draft.access().allowed().contains(Action.LOAD);
    }

    private void feedback(String team, Grid grid, int offset) {
        int needed = grid.bots() + (grid.player() ? 1 : 0);
        label(team + "  " + grid.capacity() + "  /  need " + needed, left, body + offset, form,
                grid.capacity() == Status.CLEAR ? TEXT : AMBER);
        hint(grid.count(Status.CLEAR) + " clear " + grid.count(Status.BLOCKED) + " blocked "
                + grid.count(Status.UNKNOWN) + " unknown", offset + 11);
    }

    private Optional<UUID> preset() {
        List<Preset> presets = draft.access().presets();
        return presets.isEmpty() ? Optional.empty() : Optional.of(presets.get(presetIndex).id());
    }

    private void changed() {
        issue = 0;
        notice = "";
        update();
    }

    private void update() {
        availability.forEach(Runnable::run);
        map = draft.valid() ? new BattlefieldMap(draft) : null;
        if (counter == null) return;
        int count = draft.issues().size();
        if (issue >= count) issue = 0;
        counter.visible = count > 1 && draft.inputError().isEmpty();
        counter.setMessage(Component.literal((issue + 1) + "/" + count));
    }

    private void change(Page target) {
        if (!draft.editable()) return;
        page = target;
        notice = "";
        issue = 0;
        rebuildWidgets();
    }

    private void select(int delta) {
        draft.select(draft.selected() + delta);
        change(page);
    }

    private void move(int delta) {
        draft.move(delta);
        change(page);
    }

    private void ask(Confirm choice) {
        confirm = choice;
        rebuildWidgets();
        announce(choice.question);
    }

    private void cancel() {
        confirm = null;
        rebuildWidgets();
    }

    private void confirmed() {
        Confirm choice = confirm;
        if (refreshAccess() && (choice == Confirm.LOAD || choice == Confirm.APPLY)) return;
        confirm = null;
        switch (choice) {
            case REMOVE -> { draft.remove(); change(Page.PLAN); }
            case LOAD -> submit(Action.LOAD);
            case APPLY -> submit(Action.APPLY);
            case EXIT -> close();
        }
    }

    private void request(Action action) {
        if (refreshAccess() || !draft.blocked(action, preset()).isEmpty()) return;
        switch (action) {
            case LOAD -> ask(Confirm.LOAD);
            case APPLY -> ask(Confirm.APPLY);
            default -> submit(action);
        }
    }

    private void submit(Action action) {
        if (!draft.blocked(action, preset()).isEmpty()) {
            rebuildWidgets();
            return;
        }
        Request request = draft.begin(action, preset());
        notice = "";
        rebuildWidgets();
        Minecraft client = Minecraft.getInstance();
        try {
            gateway.submit(request).whenComplete((reply, failure) -> client.execute(() -> {
                if (client.screen == this) complete(request, failure == null ? reply : null);
            }));
        } catch (RuntimeException unavailable) {
            complete(request, null);
        }
    }

    private void complete(Request request, Reply reply) {
        refreshAccess();
        String message = draft.finish(request, reply == null ? new Notice("Request failed. Check server state.") : reply);
        if (draft.busy()) return;
        notice = message == null ? "" : message;
        issue = 0;
        rebuildWidgets();
        announce(status());
    }

    private boolean refreshAccess() {
        Access current = gateway.access();
        if (draft.access().equals(current)) return false;
        draft.refresh(current);
        presetIndex = 0;
        if (confirm == Confirm.LOAD || confirm == Confirm.APPLY) confirm = null;
        notice = "Server state changed. Preview again before applying.";
        if (page == Page.REVIEW) rebuildWidgets();
        return true;
    }

    @Override public void tick() { refreshAccess(); }

    @Override public void removed() {
        draft.detach();
        confirm = null;
    }

    @Override public void onClose() {
        if (confirm != null) cancel();
        else if (width >= 320 && height >= 240 && (!draft.inputError().isEmpty() || !original.equals(draft.plan())))
            ask(Confirm.EXIT);
        else close();
    }

    private void close() { Minecraft.getInstance().setScreen(parent); }

    private void announce(String text) {
        Minecraft.getInstance().getNarrator().sayNow(Component.literal(text));
    }

    private String status() {
        if (draft.busy()) return "Waiting for the server. Leaving will not cancel a submitted request.";
        if (!draft.inputError().isEmpty()) return draft.inputError();
        if (!draft.valid()) {
            Issue problem = draft.issues().get(issue);
            String location = problem.index() < 0 ? "Plan" : "Sector " + (problem.index() + 1);
            return location + " / " + problem.field() + "  " + problem.message();
        }
        if (!notice.isBlank()) return notice;
        if (page == Page.REVIEW) {
            if (draft.preview().isPresent()) {
                String reason = draft.blocked(Action.APPLY, preset());
                return reason.isEmpty() ? "All sectors have capacity. Apply requires confirmation." : reason;
            }
            String reason = draft.blocked(Action.PREVIEW, preset());
            if (!reason.isEmpty()) return reason;
        }
        return draft.preview().isPresent() ? "Server preview available in Review."
                : "Geometry valid. Terrain and world limits unchecked.";
    }

    private String selection() {
        if (draft.size() == 0) return "No sectors";
        return "Sector " + (draft.selected() + 1) + "/" + draft.size() + "   " + draft.sector().name();
    }

    private void line(GuiGraphics g, String text, int x, int y, int w, int color) {
        g.drawString(font, font.plainSubstrByWidth(text, w), x, y, color, false);
    }

    @Override public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0xCC0B0D0F);
        if (width < 320 || height < 240) {
            g.drawCenteredString(font, "Enlarge window or lower GUI scale", width / 2, height / 2 - 10, TEXT);
            return;
        }
        g.fill(left - 6, top - 5, left + span + 6, footer + 25, PANEL);
        g.renderOutline(left - 6, top - 5, span + 12, footer - top + 30, LINE);
        line(g, title.getString(), left, top + 2, 110, AMBER);
        line(g, draft.plan().dimension(), left + 114, top + 2, span - 114, MUTED);
        if (confirm != null) {
            String subject = switch (confirm) {
                case LOAD -> draft.access().presets().get(presetIndex).name();
                case REMOVE -> selection();
                default -> draft.plan().name();
            };
            line(g, subject, left, top + 32, span, AMBER);
            int y = body;
            for (var part : font.split(Component.literal(confirm.question), span)) {
                g.drawString(font, part, left, y, TEXT, false);
                y += 11;
            }
            return;
        }
        int tab = page.ordinal();
        g.fill(left + tab * span / 6, top + 36, left + (tab + 1) * span / 6 - 2, top + 37, AMBER);
        line(g, selection(), left + 48, top + 45, span - 96, TEXT);
        for (Label label : labels) line(g, label.text(), label.x(), label.y(), label.width(), label.color());
        int x = left + form + 6, w = span - form - 6;
        if (map != null) map.draw(g, font, x, body, w, footer - 31 - body);
        else {
            g.fill(x, body, x + w, footer - 31, 0xFF101619);
            line(g, "Map unavailable", x + 5, body + 10, w - 10, AMBER);
            line(g, "Check the draft", x + 5, body + 23, w - 10, MUTED);
        }
        var lines = font.split(Component.literal(status()), span - (counter.visible ? 52 : 0));
        for (int i = 0; i < Math.min(2, lines.size()); i++)
            g.drawString(font, lines.get(i), left, footer - 26 + i * 11, draft.valid() ? TEXT : AMBER, false);
    }
}
