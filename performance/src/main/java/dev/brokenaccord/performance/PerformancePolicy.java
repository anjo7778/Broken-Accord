package dev.brokenaccord.performance;

/** Explicit opt-in. No hardware probing or global JVM changes. */
record PerformancePolicy(int workers, boolean adaptive, boolean grid, int candidates, int frameHz) {
    PerformancePolicy {
        if (workers < 0 || workers > 4 || candidates < 1 || candidates > 3 || frameHz < 30 || frameHz > 360)
            throw new IllegalArgumentException("Performance bounds");
    }

    static PerformancePolicy configured() {
        boolean desktop = "5800x".equalsIgnoreCase(System.getProperty("brokenaccord.profile"));
        int cpus = Runtime.getRuntime().availableProcessors();
        int limit = Math.clamp(cpus - (desktop ? 2 : 1), 1, desktop ? 2 : 4);
        return new PerformancePolicy(Math.clamp(Integer.getInteger("brokenaccord.workers", limit), 0, 4),
                Boolean.getBoolean("brokenaccord.adaptive"), Boolean.getBoolean("brokenaccord.grid"),
                Math.clamp(Integer.getInteger("brokenaccord.candidates", 1), 1, 3),
                Math.clamp(Integer.getInteger("brokenaccord.frameHz", desktop ? 164 : 60), 30, 360));
    }

    int parts(int size, int busy, boolean underPressure) {
        int cap = Math.min(workers, (size + 63) / 64);
        if (!adaptive || workers == 0) return cap;
        if (underPressure) return 1;
        return Math.min(cap, Math.max(1, workers - busy));
    }
}
