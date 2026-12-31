package org.brokenaccord.botreload;

import java.util.Objects;

/** One soldier's real gun, as seen on the server thread. Main supplies the TaCZ implementation. */
public interface ReloadAdapter {
    /** Read the current state. Must not change anything, and must throw when a value cannot be read. */
    Observation observe();

    /** Ask the native operator to reload once. Must not edit the gun, the reserve or the reload state. */
    void requestReload();

    /**
     * @param tick game time, so skipped updates still count toward the timeouts
     * @param gun the held stack object itself, compared by reference because a replacement has the same id
     * @param gunId TaCZ gun id
     * @param capacity magazine size with current attachments, excluding the chamber
     * @param magazine rounds in the magazine, excluding the chamber
     * @param chamber 0 or 1
     * @param reserve matching loose rounds in the store that the native reload itself consumes
     * @param reloading TaCZ's own server-side reload state
     * @param acceptsReload no draw, shot cooldown, bolt or other action would make TaCZ ignore a request
     */
    record Observation(long tick, Object gun, String gunId, int capacity, int magazine, int chamber,
                       int reserve, boolean reloading, boolean acceptsReload) {
        public Observation {
            Objects.requireNonNull(gun, "gun");
            if (gunId == null || gunId.isBlank()) throw new IllegalArgumentException("Missing gun id");
            if (capacity < 1 || magazine < 0 || magazine > capacity || chamber < 0 || chamber > 1 || reserve < 0) {
                throw new IllegalArgumentException("Impossible ammunition: capacity=" + capacity + " magazine="
                        + magazine + " chamber=" + chamber + " reserve=" + reserve);
            }
        }

        /** Rounds that can be fired without reloading. */
        public int loaded() { return magazine + chamber; }

        /** Every round this soldier owns. A reload must not change it. */
        public long total() { return (long) loaded() + reserve; }

        String ammunition() {
            return magazine + "+" + chamber + "/" + reserve + " at tick " + tick;
        }
    }
}
