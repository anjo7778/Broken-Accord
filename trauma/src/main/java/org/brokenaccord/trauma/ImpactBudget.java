package org.brokenaccord.trauma;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Single writer, per match. Counts are droplets, not events. */
final class ImpactBudget {
    record Limits(boolean enabled, int intensity, int lifetime, int perTick, int perSecond, int maxActive) {}
    record Hit(UUID projectile, UUID victim) {}
    private record Entry(int tick, Hit hit, int count) {}
    enum Decision { DUPLICATE, LIMIT, EMIT }
    record Result(Decision decision, int count) {}

    private final ArrayDeque<Entry> recent = new ArrayDeque<>();
    private final Set<Hit> seen = new HashSet<>();
    private int tick, thisTick, thisSecond;

    // Check both registry keys. TaCZ's two portions have different damage keys, one direct projectile.
    static boolean supports(String projectile, String damage) {
        return switch (projectile) {
            case "minecraft:arrow" -> damage.equals("minecraft:arrow");
            case "tacz:bullet" -> damage.equals("tacz:bullet") || damage.equals("tacz:bullet_ignore_armor");
            default -> false;
        };
    }

    void advance(int now) {
        if (tick != now) {
            tick = now;
            thisTick = 0;
        }
        while (!recent.isEmpty() && now - recent.getFirst().tick >= 20) {
            Entry old = recent.removeFirst();
            seen.remove(old.hit);
            thisSecond -= old.count;
        }
    }

    static boolean eligible(float amount, boolean opposing, Limits limits) {
        return limits.enabled && opposing && Float.isFinite(amount) && amount > 0;
    }

    Result admit(int now, Hit hit, Limits limits) {
        advance(now);
        if (seen.contains(hit)) return new Result(Decision.DUPLICATE, 0);
        int count = Math.min(limits.intensity, Math.min(limits.perTick - thisTick, limits.perSecond - thisSecond));
        if (count <= 0) return new Result(Decision.LIMIT, 0);
        // Only admitted hits consume memory. A rejected split cannot free capacity in the same tick.
        seen.add(hit);
        recent.addLast(new Entry(now, hit, count));
        thisTick += count;
        thisSecond += count;
        return new Result(Decision.EMIT, count);
    }

    int tracked() { return recent.size(); }

    static int visibleCount(Limits limits, int requested, int delay, int spawned, int active) {
        if (!limits.enabled || delay < 0 || delay >= limits.lifetime) return 0;
        return Math.max(0, Math.min(requested, Math.min(limits.perTick - spawned, limits.maxActive - active)));
    }
}
