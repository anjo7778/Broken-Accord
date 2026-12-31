package org.brokenaccord.locomotion;

/** Who poses the arms and torso. */
public enum UpperBody {
    /** Empty hands: arms swing opposite the legs. */
    SWING,
    /** Two-handed low carry with slight sway. The hands are not fitted to a particular weapon. */
    CARRY,
    /**
     * Another system such as TaCZ poses the upper body. Arm weight is zero on the same update, and
     * torso motion fades to exactly zero. The legs keep walking.
     */
    EXTERNAL
}
