package dev.brokenaccord.performance;

/** Client-side budget for optional visuals only. Never gates actor ticks, base models or hitboxes. */
public final class CosmeticBudget {
    public enum Effect { RAGDOLL, DEBRIS }
    private final Thread owner = Thread.currentThread();
    private final int targetHz, maxRagdolls, maxDebris;
    private long previous;
    private int previousHz, frame = -1;
    private int pressure, slow, healthy, ragdolls, debris;

    public CosmeticBudget(int hz, int maxRagdolls, int maxDebris) {
        if (hz < 30 || hz > 360 || maxRagdolls < 0 || maxRagdolls > 128 || maxDebris < 0 || maxDebris > 4096)
            throw new IllegalArgumentException("Invalid cosmetic budget");
        this.targetHz = hz;
        this.maxRagdolls = maxRagdolls;
        this.maxDebris = maxDebris;
    }

    public static CosmeticBudget configured() {
        return new CosmeticBudget(PerformancePolicy.configured().frameHz(),
                Math.clamp(Integer.getInteger("brokenaccord.ragdolls", 12), 0, 128),
                Math.clamp(Integer.getInteger("brokenaccord.debris", 96), 0, 4096));
    }

    private void check() {
        if (owner != Thread.currentThread()) throw new IllegalStateException("Render thread required");
    }

    public void beginFrame(long now) {
        beginFrame(now, 0);
    }

    /** Supply the active FPS limit, or zero when uncapped or unknown. Never alters the renderer's cap. */
    public void beginFrame(long now, int frameLimit) {
        check();
        if (frameLimit < 0) throw new IllegalArgumentException("Negative frame limit");
        int hz = frameLimit == 0 ? targetHz : Math.min(frameLimit, targetHz);
        frame++;
        ragdolls = debris = 0;
        long elapsed = now - previous;
        // A boundary between two frame limits belongs to neither timing streak.
        if (hz == previousHz && elapsed > 0 && elapsed < 500_000_000L) {
            long targetNanos = 1_000_000_000L / hz;
            if (elapsed > targetNanos * 11 / 10) {
                healthy = 0;
                if (++slow >= 8) { pressure = Math.min(3, pressure + 1); slow = 0; }
            } else {
                slow = 0;
                if (++healthy >= 120) { pressure = Math.max(0, pressure - 1); healthy = 0; }
            }
        } else {
            slow = healthy = 0;
        }
        previous = now;
        previousHz = hz;
    }

    /** Return a visual update interval in frames. Zero skips only an optional visual layer. */
    public int animationInterval(double distance, boolean inFrustum, boolean important) {
        check();
        if (important) return 1;
        if (!inFrustum || !Double.isFinite(distance) || distance < 0 || distance > 128) return 0;
        if (distance <= 24) return 1;
        return Math.min(8, (distance <= 64 ? 2 : 4) << pressure);
    }

    /** Stagger secondary updates without retaining actors. Repeated queries in one frame agree. */
    public boolean animationDue(int entityId, double distance, boolean inFrustum, boolean important) {
        int interval = animationInterval(distance, inFrustum, important);
        return interval > 0 && Math.floorMod(frame, interval) == Math.floorMod(entityId, interval);
    }

    /** Caller visits nearby effects first and supplies its own frustum result. */
    public boolean admit(Effect effect, double distance, boolean inFrustum) {
        check();
        if (!inFrustum || !Double.isFinite(distance) || distance < 0) return false;
        if (effect == Effect.RAGDOLL) {
            if (distance > 96 - pressure * 12 || ragdolls >= (maxRagdolls >> pressure)) return false;
            ragdolls++;
        } else {
            if (distance > 64 - pressure * 8 || debris >= (maxDebris >> pressure)) return false;
            debris++;
        }
        return true;
    }
}
