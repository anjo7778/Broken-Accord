package org.brokenaccord;

import java.util.*;
import org.brokenaccord.BattleMenu.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class BattleMenuTest {
    @Test void rejectsOutOfRangeSetupBeforeCreatingAMatch() {
        assertEquals("", Settings.DEFAULT.problem());
        assertEquals("", new Settings(1, 1, 10).problem());
        assertEquals("", new Settings(32, 1000, 3600).problem());
        assertEquals(8, Settings.DEFAULT.botsPerSide());
        assertEquals("", new Settings(33, 30, 120).problem());
        assertEquals("", new Settings(256, 30, 120).problem());
        for (Settings invalid : List.of(new Settings(0, 30, 120), new Settings(257, 30, 120),
                new Settings(8, 0, 120), new Settings(8, 1001, 120),
                new Settings(8, 30, 9), new Settings(8, 30, 3601))) {
            assertFalse(invalid.problem().isBlank());
        }
    }

    @Test void cannotDeployFromTitleOrOfflinePreview() {
        Reply reply = BattleMenu.unavailable("Choose a world");
        assertFalse(reply.accepted());
        assertFalse(reply.view().ready());
        for (var action : Action.values()) assertFalse(reply.view().allows(action));
    }

    @Test void changingCameraOrKitAvailabilityRequiresFreshConfirmation() {
        UUID session = UUID.randomUUID();
        View preview = setup(session, true, 2);
        assertFalse(setup(session, false, 2).matches(preview));
        assertFalse(setup(session, true, 1).matches(preview));
        assertTrue(setup(session, true, 3).matches(preview));
    }

    @Test void typedLoadoutChangesRequireFreshConfirmationEvenWithIdenticalLabels() {
        var previous = setup(UUID.randomUUID(), true, 2);
        var changed = new View(previous.revision(), previous.dimension(), previous.stage(), previous.settings(),
                previous.route(), previous.role(), previous.natoWeapon(), previous.edcWeapon(), previous.ragdoll(),
                previous.spectatorCamera(), previous.freeSlots(), null, null, previous.reasons(), "", true);
        assertFalse(previous.rifleKits());
        assertTrue(changed.rifleKits());
        assertFalse(changed.matches(previous));
        assertFalse(previous.matches(changed));
        assertTrue(changed.matches(changed));
    }

    private static View setup(UUID session, boolean camera, int free) {
        return new View(session, "minecraft:overworld", Stage.SETUP, Settings.DEFAULT, List.of(), Role.NONE,
                "Bow", "Bow", false, camera, free, null, null, Map.of(), "");
    }

    @Test void previewIsImmutableAndCannotAuthorizeAnotherSession() {
        var points = new ArrayList<>(List.of(new Point(10, 65, -10, "north", 6)));
        var reasons = new EnumMap<Action,String>(Action.class);
        reasons.put(Action.REDEPLOY, "No battle");
        View original = new View(UUID.randomUUID(), "minecraft:overworld", Stage.SETUP, Settings.DEFAULT, points, Role.NONE,
                "Bow", "Bow", false, false, 2, null, null, reasons, "");
        points.clear();
        reasons.clear();
        assertFalse(original.allows(Action.REDEPLOY));
        assertEquals(1, original.route().size());
        assertThrows(UnsupportedOperationException.class, original.route()::clear);
        assertThrows(UnsupportedOperationException.class, original.reasons()::clear);
        assertTrue(original.matches(original));
        assertFalse(original.matches(null));
        View different = new View(UUID.randomUUID(), original.dimension(), original.stage(), original.settings(), original.route(),
                original.role(), "Bow", "Bow", false, false, 2, null, null, original.reasons(), "");
        assertFalse(original.matches(different));
    }
}
