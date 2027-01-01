package org.brokenaccord;

import java.util.Arrays;
import java.util.Objects;

/** One server-second sample covers every point in the active sector. */
final class Round {
    static final int HOLD = 12;
    static final int QUICK_TICKETS = 300;
    // Provisional values for hosted balance checks.
    private static final int TRANSFER_TICKETS = 5;
    private static final int CONTACT_GRACE = 5;
    final int sectors;
    private final int timeLimit;
    private final Side attacker, defender;
    private final boolean overtimeEnabled;
    private final int[] widths;
    private final int[] progress;
    private final boolean[] held;
    private int index, tickets, seconds, bonusSeconds, grace;
    private Side winner;
    private String state = "Deploy";

    // Existing Custom Games and scripted controls retain their selected limit and clock.
    Round(int sectors, int tickets, int seconds) {
        this(sectors, tickets, seconds, Side.EDC, false);
    }

    Round(int sectors, int tickets, int seconds, Side home, boolean overtimeEnabled) {
        this(singlePoints(sectors), tickets, seconds, home, overtimeEnabled);
    }

    private static int[] singlePoints(int sectors) {
        if (sectors < 1) throw new IllegalArgumentException("Missing sector");
        int[] result = new int[sectors];
        Arrays.fill(result, 1);
        return result;
    }

    Round(int[] objectives, int tickets, int seconds, Side home, boolean overtimeEnabled) {
        if (objectives.length < 1 || tickets < 1 || seconds < 1) throw new IllegalArgumentException();
        widths = objectives.clone();
        int max = 0;
        for (int count : widths) {
            if (count < 1) throw new IllegalArgumentException("Empty sector");
            max = Math.max(max, count);
        }
        sectors = widths.length;
        progress = new int[max];
        held = new boolean[max];
        this.tickets = tickets;
        this.timeLimit = this.seconds = seconds;
        this.defender = Objects.requireNonNull(home);
        this.attacker = home == Side.NATO ? Side.EDC : Side.NATO;
        this.overtimeEnabled = overtimeEnabled;
    }

    // Call once for a confirmed casualty. No cost for a downed or rescued fighter.
    void death(Side side) {
        if (winner == null && side == attacker && --tickets == 0) end(defender, "No reinforcements");
    }

    void advance(int nato, int edc) {
        if (winner != null) return;
        if (widths[index] != 1 || nato < 0 || edc < 0) throw new IllegalArgumentException("Single point required");
        sample(0, nato, edc);
        settle();
    }

    void advance(int[] nato, int[] edc) {
        if (winner != null) return;
        if (nato.length != widths[index] || edc.length != widths[index]) throw new IllegalArgumentException("Incomplete sector");
        for (int p = 0; p < widths[index]; p++)
            if (nato[p] < 0 || edc[p] < 0) throw new IllegalArgumentException("Negative occupancy");
        for (int p = 0; p < widths[index]; p++) sample(p, nato[p], edc[p]);
        settle();
    }

    private boolean contested, pushing, countering;
    private void sample(int point, int nato, int edc) {
        if (point == 0) contested = pushing = countering = false;
        int attack = attacker == Side.NATO ? nato : edc;
        int defense = defender == Side.NATO ? nato : edc;
        if (attack > 0 && !held[point]) pushing = true;
        if (attack > 0 && defense > 0) {
            contested = true;
            return;
        }
        if (defense > 0 && held[point]) countering = true;
        int change = attack > 0 && !held[point] ? Math.min(3, attack)
                : defense > 0 && held[point] ? -Math.min(3, defense)
                : held[point] ? 1 : -1;
        progress[point] = Math.clamp(progress[point] + change, 0, HOLD);
        if (progress[point] == HOLD) held[point] = true;
        else if (progress[point] == 0) held[point] = false;
    }

    private void settle() {
        if (bonusSeconds > 0) bonusSeconds--;
        if (seconds > 0) seconds--;
        boolean complete = true;
        for (int i = 0; i < widths[index]; i++) complete &= held[i];
        if (complete) {
            if (index + 1 == sectors) {
                end(attacker, "All sectors taken");
                return;
            }
            index++;
            Arrays.fill(progress, 0);
            Arrays.fill(held, false);
            seconds = timeLimit;
            grace = 0;
            tickets += TRANSFER_TICKETS;
            bonusSeconds = 5;
            state = "Advance";
            return;
        }
        state = contested ? "Contested" : countering ? "Recapturing" : pushing ? "Capturing" : defender + " control";
        if (seconds > 0) return;
        if (overtimeEnabled && pushing && tickets > 0) grace = CONTACT_GRACE;
        else if (grace > 0) grace--;
        if (grace == 0) end(defender, "Time expired");
    }

    private void end(Side side, String reason) {
        winner = side;
        state = reason;
        grace = bonusSeconds = 0;
    }

    Side attacker() { return attacker; }
    Side defender() { return defender; }
    int overtimeSeconds() { return grace; }
    int sectorBonus() { return bonusSeconds > 0 ? TRANSFER_TICKETS : 0; }
    int points() { return widths[index]; }
    Side owner(int point) { return held[Objects.checkIndex(point, points())] ? attacker : defender; }
    int progress(int point) { return progress[Objects.checkIndex(point, points())]; }
    String state() { return state; }
    int index() { return index; }
    int tickets() { return tickets; }
    int progress() { return progress(0); }
    int seconds() { return seconds; }
    Side winner() { return winner; }

    String advanceNotice(Side fighter, String coordinates) {
        String notice = attacker + " took sector " + index + " (+" + TRANSFER_TICKETS + " tickets). Sector "
                + (index + 1) + "/" + sectors + " at " + coordinates + ".";
        if (fighter == null) return notice;
        return notice + (fighter == attacker ? " Advance" : " Fall back")
                + " on foot or choose Redeploy in the battle menu.";
    }

    String status() {
        return (winner == null ? "" : winner + " wins | ") + state + " | Sector " + (index+1)
                + "/" + sectors + " | " + progress() * 100 / HOLD + "% | " + attacker + " " + tickets
                + " tickets | " + defender + " unlimited | " + (grace > 0 ? "Overtime " + grace : seconds) + "s";
    }
}
