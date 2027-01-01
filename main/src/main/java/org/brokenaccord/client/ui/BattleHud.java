package org.brokenaccord.client.ui;

import java.util.Locale;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Objective;
import org.brokenaccord.BattleMenu.Reinforcements;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;

/** Compact battle panel. Polls four times a second in battle and every two seconds otherwise. */
final class BattleHud {
    private BattleHud() {}

    private static final long NOTICE_MILLIS = 6_000;
    private static final long SECTOR_MILLIS = 5_000;

    private static int ticks;
    private static int seen = -1;
    private static int sector;
    private static long sectorUntil;
    private static Role played = Role.NONE;
    private static boolean resultReady;
    private static Component notice = Component.empty();
    private static long noticeUntil;

    static void clear() {
        ticks = 0;
        seen = -1;
        sector = 0;
        sectorUntil = 0;
        played = Role.NONE;
        resultReady = false;
        notice = Component.empty();
    }

    static void notice(Component message) {
        notice = message;
        noticeUntil = Util.getMillis() + NOTICE_MILLIS;
    }

    static void tick() {
        Minecraft mc = Minecraft.getInstance();
        BattleFeed.tick();
        BattlePreview.tick();
        if (mc.player == null || mc.getSingleplayerServer() == null) return;
        int interval = BattleFeed.view().stage() == Stage.ACTIVE ? 5 : 40;
        if (!mc.isPaused() && ++ticks >= interval) {
            ticks = 0;
            BattleFeed.request();
        }
        if (seen != BattleFeed.version()) {
            seen = BattleFeed.version();
            observe(BattleFeed.view());
        }
        if (resultReady && mc.screen == null && mc.player.isAlive()) {
            resultReady = false;
            Role role = played;
            played = Role.NONE;
            mc.setScreen(new BattleResultScreen(null, role));
        }
    }

    private static void observe(View view) {
        switch (view.stage()) {
            case ACTIVE -> {
                played = view.role();
                resultReady = false;
                Objective objective = view.objective();
                if (objective == null) return;
                if (sector != 0 && objective.sector() != sector) sectorUntil = Util.getMillis() + SECTOR_MILLIS;
                sector = objective.sector();
            }
            case RESULT -> {
                // Results open once, and only for a round this player fought in or watched.
                if (played != Role.NONE) resultReady = true;
                sector = 0;
            }
            case SETUP -> {
                sector = 0;
                played = Role.NONE;
                resultReady = false;
            }
            // A character change is brief. Keep the round until the next real view.
            case UNAVAILABLE -> { }
        }
    }

    static double fraction(Objective objective) {
        double progress = objective.progress();
        return Double.isNaN(progress) ? 0 : Mth.clamp(progress, 0, 1);
    }

    static Component direction(Objective objective) {
        return objective.inside() ? BattleTheme.text("hud.inside", "In the sector")
                : BattleTheme.text("hud.direction", "%s, %s blocks", objective.direction(), objective.distance());
    }

    static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;
        Font font = mc.font;
        int x = 6;
        int y = 6;
        int width = Math.min(176, g.guiWidth() / 2 - 8);
        View view = BattleFeed.view();
        if (BattleOptions.hud && view.stage() == Stage.ACTIVE && view.role() != Role.NONE) {
            y = view.objective() == null ? missing(g, font, view, x, y, width) : panel(g, font, view, x, y, width);
        }
        if (Util.getMillis() < noticeUntil && !notice.getString().isEmpty()) {
            var lines = font.split(notice, width - 10);
            g.fill(x, y, x + width, y + 6 + lines.size() * 10, BattleTheme.PANEL);
            for (int i = 0; i < lines.size(); i++)
                g.drawString(font, lines.get(i), x + 5, y + 4 + i * 10, BattleTheme.AMBER, false);
        }
    }

    private static int missing(GuiGraphics g, Font font, View view, int x, int y, int width) {
        Component reason = view.message().isEmpty()
                ? BattleTheme.text("pause.no_objective", "The objective is not available here.") : Component.literal(view.message());
        var lines = font.split(reason, width - 10);
        int bottom = y + 18 + lines.size() * 10;
        g.fill(x, y, x + width, bottom, BattleTheme.PANEL);
        BattleTheme.mark(g, view.role(), x + 5, y + 4);
        g.drawString(font, BattleTheme.role(view.role()), x + 20, y + 5, BattleTheme.color(view.role()), false);
        for (int i = 0; i < lines.size(); i++)
            g.drawString(font, lines.get(i), x + 5, y + 16 + i * 10, BattleTheme.TEXT, false);
        return bottom + 3;
    }

    private static int panel(GuiGraphics g, Font font, View view, int x, int y, int width) {
        Objective objective = view.objective();
        Reinforcements forces = view.reinforcements();
        int right = x + width;
        int height = 68;
        int bottom = y + height;
        long now = Util.getMillis();
        boolean moved = now < sectorUntil;
        boolean contested = objective.state() != null && objective.state().toLowerCase(Locale.ROOT).contains("contest");
        g.fill(x, y, right, bottom, BattleTheme.PANEL);
        if (moved) g.renderOutline(x, y, width, height, BattleTheme.AMBER);

        BattleTheme.mark(g, view.role(), x + 5, y + 4);
        // The sector clock stands at zero during overtime, so the labeled overtime seconds take its place.
        boolean overtime = forces.overtime();
        Component time = overtime ? BattleTheme.text("hud.overtime", "Overtime %s", forces.overtimeSeconds())
                : Component.literal(BattleTheme.clock(objective.seconds()));
        row(g, font, task(font, view.role(), forces, right - 5 - font.width(time) - 6 - (x + 20)), time,
                x + 20, right - 5, y + 5, BattleTheme.color(view.role()), overtime ? BattleTheme.AMBER : BattleTheme.TEXT);
        Component name = BattleTheme.sector(objective.sector(), objective.count());
        row(g, font, moved ? BattleTheme.text("hud.next", "New objective: %s", name)
                        : BattleTheme.text("hud.sector", "%s %s/%s", name, objective.sector(), objective.count()),
                Component.empty(), x + 5, right - 5, y + 17, moved ? BattleTheme.AMBER : BattleTheme.TEXT, BattleTheme.TEXT);
        forces(g, font, forces, view.role(), x + 5, right - 5, y + 29);

        int barLeft = x + 5;
        int barRight = right - 5;
        int barTop = y + 42;
        g.fill(barLeft, barTop, barRight, barTop + 6, 0xFF0D0F10);
        int filled = barLeft + (int) Math.round((barRight - barLeft) * fraction(objective));
        // Progress is always the attackers' hold on the sector.
        g.fill(barLeft, barTop, filled, barTop + 6, BattleTheme.color(forces.attacker()));
        if (contested) {
            // Stripes carry the meaning without relying on color or movement.
            for (int stripe = barLeft + 2; stripe < barRight; stripe += 6)
                g.fill(stripe, barTop, Math.min(stripe + 2, barRight), barTop + 6, BattleTheme.AMBER);
            if (BattleOptions.reducedMotion || now / 500 % 2 == 0)
                g.renderOutline(barLeft - 1, barTop - 1, barRight - barLeft + 2, 8, BattleTheme.AMBER);
        }

        boolean kit = view.allows(Action.SUPPLY);
        Component state = kit ? BattleTheme.text("hud.kit", "Kit ready: press %s", BattleUi.MENU_KEY.getTranslatedKeyMessage())
                : Component.literal(objective.state() == null ? "" : objective.state());
        row(g, font, state, direction(objective), x + 5, right - 5, y + 54,
                kit || contested ? BattleTheme.AMBER : BattleTheme.TEXT, BattleTheme.TEXT);
        return bottom + 3;
    }

    private static String label(Role faction) { return BattleLoadout.faction(faction).label; }

    /**
     * What the player's side does in this round. When room is short only the faction's name is dropped, because its
     * mark and color still stand beside the word. Observers read who attacks.
     */
    private static Component task(Font font, Role role, Reinforcements forces, int room) {
        boolean watching = role != Role.NATO && role != Role.EDC;
        boolean attacks = watching || role == forces.attacker();
        String faction = label(watching ? forces.attacker() : role);
        Component full = attacks ? BattleTheme.text("round.attacks", "%s attacks", faction)
                : BattleTheme.text("round.defends", "%s defends", faction);
        if (watching) {
            Component labeled = Component.empty().append(BattleTheme.role(role)).append(": ").append(full);
            return font.width(labeled) <= room ? labeled : full;
        }
        return font.width(full) <= room ? full
                : attacks ? BattleTheme.text("round.attack", "Attack") : BattleTheme.text("round.defend", "Defend");
    }

    /** Attackers' tickets on the left, defenders on the right, and a line under the player's own side. */
    private static void forces(GuiGraphics g, Font font, Reinforcements forces, Role own, int left, int right, int y) {
        Role attacker = forces.attacker();
        Role defender = forces.defender();
        String attack = label(attacker) + " " + forces.tickets();
        int attackEnd = left + font.width(attack);
        g.drawString(font, attack, left, y, BattleTheme.color(attacker), false);
        if (own == attacker) g.fill(left, y + 9, attackEnd - 1, y + 10, BattleTheme.color(attacker));
        if (forces.sectorBonus() > 0) {
            String bonus = "+" + forces.sectorBonus();
            g.drawString(font, bonus, attackEnd + 4, y, BattleTheme.AMBER, false);
            attackEnd += 4 + font.width(bonus);
        }

        Component defend = Component.literal(label(defender) + " ").append(BattleTheme.text("round.unlimited", "Unlimited"));
        if (font.width(defend) > right - attackEnd - 6)
            defend = Component.literal(label(defender) + " ").append(BattleTheme.text("round.unlimited_short", "\u221E"));
        int defendLeft = right - font.width(defend);
        g.drawString(font, defend, defendLeft, y, BattleTheme.color(defender), false);
        if (own == defender) g.fill(defendLeft, y + 9, right - 1, y + 10, BattleTheme.color(defender));
    }

    /** The right value always fits. The left label is shortened when space runs out. */
    private static void row(GuiGraphics g, Font font, Component start, Component end, int left, int right, int y,
                            int color, int endColor) {
        int endWidth = font.width(end);
        int room = Math.max(0, right - endWidth - 6 - left);
        String label = start.getString();
        if (font.width(label) > room)
            label = font.plainSubstrByWidth(label, Math.max(0, room - font.width("..."))) + "...";
        g.drawString(font, label, left, y, color, false);
        g.drawString(font, end, right - endWidth, y, endColor, false);
    }
}
