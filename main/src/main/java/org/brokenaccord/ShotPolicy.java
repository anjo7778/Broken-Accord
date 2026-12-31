package org.brokenaccord;

/** Per-soldier TaCZ state. A busy operator has a working rifle. */
final class ShotPolicy {
    enum Action { FIRED, WAIT, RESUPPLY, DRAW, BOLT, FALLBACK }
    private int faults;
    int faults() { return faults; }

    Action accept(String result) {
        switch (result) {
            case "SUCCESS":
                faults = 0;
                return Action.FIRED;
            case "NO_AMMO":
                faults = 0;
                return Action.RESUPPLY;
            case "IS_DRAWING", "COOL_DOWN", "IS_RELOADING", "IS_BOLTING", "IS_MELEE",
                    "IS_SPRINTING", "OVERHEATED", "FORGE_EVENT_CANCEL":
                return Action.WAIT;
            case "NOT_DRAW":
                return Action.DRAW;
            case "NEED_BOLT":
                return Action.BOLT;
            default:
                return ++faults >= 12 ? Action.FALLBACK : Action.WAIT;
        }
    }
}
