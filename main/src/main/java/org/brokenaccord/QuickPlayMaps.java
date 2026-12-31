package org.brokenaccord;

import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/** Built-in recipes only. Save names and the user's world list are never map candidates. */
public enum QuickPlayMaps {
    // The two-sector flat Quick Demo is the only layout with hosted gameplay evidence so far.
    FLAT("flat", "Training Ground", BattleMenu.Settings.DEFAULT);

    private final String id;
    private final String title;
    private final BattleMenu.Settings rules;

    QuickPlayMaps(String id, String title, BattleMenu.Settings rules) {
        this.id = id;
        this.title = title;
        this.rules = rules;
    }

    public String id() { return id; }
    public String title() { return title; }
    public BattleMenu.Settings rules() { return rules; }

    /** Pass only recipes whose world preset is available. An empty selection must stay empty. */
    public static Optional<QuickPlayMaps> choose(List<QuickPlayMaps> available, QuickPlayMaps previous,
                                                 RandomGenerator random) {
        List<QuickPlayMaps> distinct = available.stream().distinct().toList();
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
