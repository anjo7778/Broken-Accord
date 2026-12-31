package org.brokenaccord;

/** Breakthrough scoring is independent of Minecraft. Advance once per server second. */
final class Round {
    static final int HOLD = 12;
    private static final int TRANSFER_TICKETS = 5;
    final int sectors;
    private final int timeLimit;
    private int index, tickets, seconds, progress;
    private Side winner;
    private String state = "Deploy";

    Round(int sectors, int tickets, int seconds) {
        if (sectors < 1 || tickets < 1 || seconds < 1) throw new IllegalArgumentException();
        this.sectors = sectors;
        this.tickets = tickets;
        this.timeLimit = this.seconds = seconds;
    }

    void death(Side side) {
        if (winner == null && side == Side.NATO && --tickets == 0) end(Side.EDC, "No reinforcements");
    }

    void advance(int nato, int edc) {
        if (winner != null) return;
        seconds--;
        if (nato > 0 && edc > 0) state = "Contested";
        else if (nato > 0) {
            state = "Capturing";
            progress += Math.min(3, nato);
        } else {
            // EDC retains the sector even when both sides are outside the circle.
            state = "EDC control";
            progress = Math.max(0, progress - 1);
        }
        if (progress >= HOLD) {
            progress = HOLD;
            if (index + 1 == sectors) end(Side.NATO, "All sectors taken");
            else {
                index++;
                progress = 0;
                seconds = timeLimit;
                tickets += TRANSFER_TICKETS;
                state = "Advance";
            }
        } else if (seconds == 0) end(Side.EDC, "Time expired");
    }

    private void end(Side side, String reason) {
        winner = side;
        state = reason;
    }

    String state() { return state; }
    int index() { return index; }
    int tickets() { return tickets; }
    int progress() { return progress; }
    int seconds() { return seconds; }
    Side winner() { return winner; }
    /** Called immediately after a transfer. Only a living fighter can use Redeploy. */
    String advanceNotice(Side fighter, String coordinates) {
        String notice = "NATO took sector " + index + " (+" + TRANSFER_TICKETS + " tickets). Sector "
                + (index + 1) + "/" + sectors + " at " + coordinates + ".";
        if (fighter == null) return notice;
        return notice + (fighter == Side.NATO ? " Advance" : " Fall back")
                + " on foot or choose Redeploy in the battle menu.";
    }

    String status() {
        return (winner == null ? "" : winner + " wins | ") + state + " | Sector " + (index+1)
                + "/" + sectors + " | " + progress * 100 / HOLD + "% | NATO " + tickets + " tickets | " + seconds + "s";
    }
}
