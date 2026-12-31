package org.brokenaccord;

public final class RoundTest {
    private static int assertions;
    static void check(boolean success, String description) {
        if (!success) throw new AssertionError(description);
        assertions++;
    }

    public static void main(String[] args) {
        Round round = new Round(2, 8, 60);
        round.advance(8, 0);
        check(round.progress() == 3 && round.state().equals("Capturing"), "capture speed capped");
        round.advance(2, 3);
        check(round.progress() == 3 && round.state().equals("Contested"), "contested point frozen");
        round.advance(0, 2);
        check(round.progress() == 2 && round.state().equals("EDC control"), "defenders reverse progress");
        round.advance(0, 0);
        check(round.progress() == 1 && round.state().equals("EDC control"), "vacant point decays under EDC control");
        round.death(Side.EDC);
        check(round.tickets() == 8, "unlimited defenders");
        round.death(Side.NATO);
        check(round.tickets() == 7, "one ticket per attacker death");
        for (int i = 0; i < 11; i++) round.advance(1, 0);
        String next = "NATO took sector 1 (+5 tickets). Sector 2/2 at 12, 64, -4.";
        check(round.index() == 1 && round.progress() == 0 && round.state().equals("Advance")
                && round.advanceNotice(null, "12, 64, -4").equals(next)
                && round.advanceNotice(Side.NATO, "12, 64, -4").equals(next + " Advance on foot or choose Redeploy in the battle menu.")
                && round.advanceNotice(Side.EDC, "12, 64, -4").equals(next + " Fall back on foot or choose Redeploy in the battle menu."),
                "next sector unlocked with instructions for each side and a neutral observer update");
        check(round.tickets() == 12 && round.seconds() == 60, "reinforcements and fresh clock");
        for (int i = 0; i < 4; i++) round.advance(3, 0);
        check(round.winner() == Side.NATO && round.progress() == Round.HOLD, "last point taken");
        String finish = round.status();
        round.death(Side.NATO);
        round.advance(0, 1);
        check(round.status().equals(finish), "terminal state frozen");
        Round empty = new Round(1, 1, 10);
        empty.death(Side.NATO);
        empty.death(Side.NATO);
        check(empty.winner() == Side.EDC && empty.tickets() == 0, "depletion ends once");
        Round timeout = new Round(1, 3, 1);
        timeout.advance(1, 1);
        check(timeout.winner() == Side.EDC, "defense by clock");
        Round buzzer = new Round(1, 4, 4);
        for (int i = 0; i < 4; i++) buzzer.advance(4, 0);
        check(buzzer.winner() == Side.NATO, "final-second capture takes priority");
        System.out.println("Broken Accord rules passed " + assertions + " checks.");
    }
}
