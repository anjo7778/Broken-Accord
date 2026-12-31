package org.brokenaccord.botreload;

import java.util.Objects;
import java.util.Optional;
import org.brokenaccord.botreload.ReloadAdapter.Observation;

/**
 * Requests native reloads for one soldier and one gun, and checks that every round came from the reserve.
 * It never writes ammunition. DEPLETED and FAILED are final: a new kit needs a new controller.
 * Call {@link #update} once per server tick, before consulting {@link #canShoot}. Not thread-safe.
 */
public final class BotReloadController {
    public enum Phase { READY, WAITING, RELOADING, DEPLETED, FAILED }

    public enum Failure {
        NONE,
        /** The adapter could not read the gun, or read impossible values. */
        OBSERVATION_ERROR,
        /** The native reload call threw. */
        REQUEST_ERROR,
        CLOCK_REVERSED,
        /** Different stack, gun id or magazine capacity. */
        GUN_CHANGED,
        /** Rounds appeared that did not come from the reserve. */
        AMMO_CREATED,
        /** Rounds disappeared: a shot while shooting was blocked, or reserve lost without loading. */
        ROUNDS_LOST,
        /** A chambered round left the chamber during a reload. */
        CHAMBER_LOST,
        /** The gun reloaded or gained rounds without a request from this controller. */
        UNREQUESTED_RELOAD,
        /** The operator stayed busy, so no request was made. */
        OPERATOR_BUSY,
        /** Requested, but the native reload state never appeared. */
        NEVER_STARTED,
        /** Rounds moved without the native reload state being seen. */
        NO_NATIVE_STATE,
        /** The native reload ended without loading anything. */
        INTERRUPTED,
        /** The native reload ended with fewer or more rounds moved than expected. */
        WRONG_FILL,
        TIMED_OUT
    }

    /** A verified reload. The observations are from the request and from the first tick after it ended. */
    public record Reload(Observation before, Observation after) {
        public int rounds() { return before.reserve() - after.reserve(); }
        public long ticks() { return after.tick() - before.tick(); }
    }

    /** Provisional limits, not measured against TaCZ. */
    public static final int START_TICKS = 40, TIMEOUT_TICKS = 160;

    private final ReloadAdapter adapter;
    private final int startTicks, timeoutTicks;
    private Phase phase = Phase.READY;
    private Failure failure = Failure.NONE;
    private String detail = "";
    private Observation last, before;
    private Reload lastReload;
    private boolean nativeSeen;
    private long waitingSince;
    private int requests, completed;

    public BotReloadController(ReloadAdapter adapter) { this(adapter, START_TICKS, TIMEOUT_TICKS); }

    /**
     * @param startTicks limit for a busy operator, then again for the native state to appear
     * @param timeoutTicks limit from the request to a finished reload
     */
    public BotReloadController(ReloadAdapter adapter, int startTicks, int timeoutTicks) {
        this.adapter = Objects.requireNonNull(adapter, "adapter");
        if (startTicks < 1 || timeoutTicks < startTicks) throw new IllegalArgumentException("Invalid reload limits");
        this.startTicks = startTicks;
        this.timeoutTicks = timeoutTicks;
    }

    /**
     * Observe once and advance. An empty gun always reloads. A repeated call in one tick does nothing.
     * @param wanted also top up a partly used magazine
     */
    public Phase update(boolean wanted) {
        if (phase == Phase.DEPLETED || phase == Phase.FAILED) return phase;
        Observation now;
        try {
            now = Objects.requireNonNull(adapter.observe(), "observation");
        } catch (RuntimeException | LinkageError error) {
            return fail(Failure.OBSERVATION_ERROR, error.toString());
        }
        if (last != null && now.tick() == last.tick()) return phase;
        Failure fault = last == null ? (now.reloading() ? Failure.UNREQUESTED_RELOAD : Failure.NONE) : fault(now);
        if (fault != Failure.NONE) return fail(fault, now);
        last = now;
        return switch (phase) {
            case READY -> ready(now, wanted);
            case WAITING -> waiting(now);
            case RELOADING -> reloading(now);
            case DEPLETED, FAILED -> phase;
        };
    }

    /** False from the reload decision until the reload is verified, and after depletion or failure. */
    public boolean canShoot() { return phase == Phase.READY && last != null && last.loaded() > 0; }

    public Phase phase() { return phase; }
    public Failure failure() { return failure; }
    /** Readable reason for a failure, otherwise empty. */
    public String detail() { return detail; }
    /** Native requests made. Each reload cycle makes at most one. */
    public int requests() { return requests; }
    /** Reloads that passed every check. */
    public int completed() { return completed; }
    public Optional<Reload> lastReload() { return Optional.ofNullable(lastReload); }

    private Failure fault(Observation now) {
        if (now.tick() < last.tick()) return Failure.CLOCK_REVERSED;
        if (now.gun() != last.gun() || !now.gunId().equals(last.gunId()) || now.capacity() != last.capacity()) {
            return Failure.GUN_CHANGED;
        }
        if (phase == Phase.RELOADING) {
            if (now.total() > before.total()) return Failure.AMMO_CREATED;
            if (now.total() < before.total() || now.loaded() < before.loaded()) return Failure.ROUNDS_LOST;
            return now.chamber() < before.chamber() ? Failure.CHAMBER_LOST : Failure.NONE;
        }
        // Outside a cycle, only a permitted shot may change the count.
        if (now.total() > last.total() || now.reserve() > last.reserve()) return Failure.AMMO_CREATED;
        if (now.reloading() || now.loaded() > last.loaded()) return Failure.UNREQUESTED_RELOAD;
        boolean lost = now.reserve() < last.reserve() || (phase == Phase.WAITING && now.loaded() < last.loaded());
        return lost ? Failure.ROUNDS_LOST : Failure.NONE;
    }

    private Phase ready(Observation now, boolean wanted) {
        boolean empty = now.loaded() == 0;
        if (empty && now.reserve() == 0) return phase = Phase.DEPLETED;
        if (!empty && !(wanted && now.reserve() > 0 && now.magazine() < now.capacity())) return phase;
        phase = Phase.WAITING;
        waitingSince = now.tick();
        return waiting(now);
    }

    private Phase waiting(Observation now) {
        if (!now.acceptsReload()) {
            return now.tick() - waitingSince >= startTicks ? fail(Failure.OPERATOR_BUSY, now) : phase;
        }
        before = now;
        nativeSeen = false;
        phase = Phase.RELOADING;
        requests++;
        try {
            adapter.requestReload();
        } catch (RuntimeException | LinkageError error) {
            return fail(Failure.REQUEST_ERROR, error.toString());
        }
        return phase;
    }

    private Phase reloading(Observation now) {
        long elapsed = now.tick() - before.tick();
        if (elapsed > timeoutTicks) return fail(Failure.TIMED_OUT, now);
        if (now.reloading()) {
            nativeSeen = true;
            return phase;
        }
        int moved = now.loaded() - before.loaded();
        if (!nativeSeen) {
            if (moved != 0) return fail(Failure.NO_NATIVE_STATE, now);
            return elapsed >= startTicks ? fail(Failure.NEVER_STARTED, now) : phase;
        }
        if (moved == 0) return fail(Failure.INTERRUPTED, now);
        // An empty gun chambers one of these rounds, so it ends one short of a full magazine.
        if (moved != Math.min(before.reserve(), before.capacity() - before.magazine())) {
            return fail(Failure.WRONG_FILL, now);
        }
        lastReload = new Reload(before, now);
        completed++;
        return phase = Phase.READY;
    }

    private Phase fail(Failure reason, Observation now) {
        Observation from = phase == Phase.RELOADING ? before : last;
        return fail(reason, now.gunId() + " " + (from == null ? "" : from.ammunition() + " -> ") + now.ammunition());
    }

    private Phase fail(Failure reason, String message) {
        failure = reason;
        detail = reason + " while " + phase + ": " + message;
        return phase = Phase.FAILED;
    }
}
