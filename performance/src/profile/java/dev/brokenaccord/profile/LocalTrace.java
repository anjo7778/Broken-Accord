package dev.brokenaccord.profile;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.server.level.ServerLevel;

/** Read optional fallback counters only at the two measured window boundaries. */
final class LocalTrace {
    private static final List<String> PROVIDER = List.of("searches", "rosterEntries", "distances",
            "predicates", "blockedNearest", "selected", "resizes", "boundPasses", "boundSearches");

    private final ServerLevel level;
    private final com.sun.management.ThreadMXBean bean;
    private final long initialAllocation;
    private final Method stats;
    private final Map<String, Long> before;

    static LocalTrace begin(ServerLevel level, Method query) {
        String requested = System.getenv("BA_PROFILE_LOCAL_SEARCH");
        if (requested == null || requested.equals("off")) return null;
        if (query == null || !Boolean.getBoolean("brokenaccord.localTiming")
                || !Boolean.getBoolean("brokenaccord.activity"))
            throw new IllegalStateException("Missing local search provider or activity timings");
        return new LocalTrace(level, query);
    }

    private LocalTrace(ServerLevel level, Method query) {
        this.level = level;
        try {
            stats = query.getDeclaringClass().getMethod("localStats", ServerLevel.class);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Missing local search counters", e);
        }
        before = read();
        var platform = ManagementFactory.getThreadMXBean();
        bean = platform instanceof com.sun.management.ThreadMXBean counter
                && counter.isThreadAllocatedMemorySupported() && counter.isThreadAllocatedMemoryEnabled()
                ? counter : null;
        initialAllocation = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Long> read() {
        try {
            return Map.copyOf((Map<String, Long>)stats.invoke(null, level));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot read local search counters", e);
        }
    }

    private static long delta(String key, Map<String, Long> start, Map<String, Long> end) {
        long first = start.getOrDefault(key, -1L), last = end.getOrDefault(key, -1L);
        return first >= 0 && last >= first ? last - first : -1L;
    }

    Map<String, Object> finish(Map<String, Long> firstBattle, Map<String, Long> lastBattle) {
        long current = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
        var out = new LinkedHashMap<String, Object>();
        if (initialAllocation >= 0 && current >= initialAllocation)
            out.put("serverAllocatedBytes", current - initialAllocation);
        var after = read();
        out.put("mode", Boolean.getBoolean("brokenaccord.localSearch") ? "nearest" : "control");
        out.put("warmupBindings", before.getOrDefault("bindings", -1L));
        out.put("warmupSetupNanos", firstBattle.getOrDefault("localSetupNanos", -1L));
        out.put("bindings", delta("bindings", before, after));
        for (String key : PROVIDER) out.put(key, delta(key, before, after));
        for (String key : List.of("localDistances", "localPredicates"))
            out.put(key, delta(key, firstBattle, lastBattle));
        for (String key : List.of("localSearchNanos", "localSetupNanos"))
            out.put(key, delta(key, firstBattle, lastBattle));
        return out;
    }
}
