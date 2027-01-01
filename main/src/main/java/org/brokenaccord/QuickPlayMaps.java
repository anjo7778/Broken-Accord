package org.brokenaccord;

import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/** Built-in recipes only. Save names and the user's world list are never map candidates. */
public enum QuickPlayMaps {
    // The two-sector flat Quick Demo is the only layout with hosted gameplay evidence so far.
    FLAT("flat", "Training Ground", new BattleMenu.Settings(8, Round.QUICK_TICKETS, 120), BattleMenu.Role.EDC);

    private final String id;
    private final String title;
    private final BattleMenu.Settings rules;
    private final BattleMenu.Role home;

    QuickPlayMaps(String id, String title, BattleMenu.Settings rules, BattleMenu.Role home) {
        if (home != BattleMenu.Role.NATO && home != BattleMenu.Role.EDC)
            throw new IllegalArgumentException("A battlefield requires a home faction");
        this.home = home;
        this.id = id;
        this.title = title;
        this.rules = rules;
    }

    public String id() { return id; }
    public String title() { return title; }
    public BattleMenu.Settings rules() { return rules; }
    public BattleMenu.Role homeFaction() { return home; }

    /** Pass only recipes whose world preset is available. An empty selection must stay empty. */
    public static Optional<QuickPlayMaps> choose(List<QuickPlayMaps> available, QuickPlayMaps previous,
                                                 RandomGenerator random) {
        return rotate(available, previous, QuickPlayMaps::homeFaction, random);
    }

    // The previous map can have left the catalogue. Its home still determines the preferred pool.
    static <T> Optional<T> rotate(List<T> available, T previous,
                                  java.util.function.Function<T, BattleMenu.Role> home, RandomGenerator random) {
        List<T> distinct = available.stream().distinct().toList();
        if (previous != null) {
            var last = home.apply(previous);
            var other = distinct.stream().filter(candidate -> home.apply(candidate) != last).toList();
            if (!other.isEmpty()) return pick(other, null, random);
        }
        return pick(distinct, previous, random);
    }

    static <T> Optional<T> pick(List<T> distinct, T previous, RandomGenerator random) {
        if (distinct.isEmpty()) return Optional.empty();
        if (distinct.size() == 1) return Optional.of(distinct.getFirst());
        int skip = previous == null ? -1 : distinct.indexOf(previous);
        int choice = random.nextInt(distinct.size() - (skip < 0 ? 0 : 1));
        if (skip >= 0 && choice >= skip) choice++;
        return Optional.of(distinct.get(choice));
    }
}
