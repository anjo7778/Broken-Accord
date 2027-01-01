package org.brokenaccord;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.brokenaccord.BattleMenu.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class PlayerKitDeploymentTest {
    @Test void lateSupplyUsesTheConfirmedKitAndOnlyTheNextLifeCanSwitch() {
        var soldier = new Rifleman();
        UUID player = UUID.randomUUID();
        soldier.enlist(player, PlayerKit.M4A1);
        soldier.enlist(player, PlayerKit.BOW);
        assertEquals(PlayerKit.M4A1, soldier.selected(player));
        assertNull(soldier.selected(UUID.randomUUID()));
        soldier.issued(player);
        long kept = soldier.beginRespawn(player, true, PlayerKit.BOW);
        assertTrue(soldier.finishRespawn(player, kept));
        assertFalse(soldier.pending(player));
        assertEquals(PlayerKit.M4A1, soldier.selected(player));
        long renewed = soldier.beginRespawn(player, false, PlayerKit.BOW);
        assertFalse(soldier.pending(player));
        assertTrue(soldier.finishRespawn(player, renewed));
        assertTrue(soldier.pending(player));
        assertEquals(PlayerKit.BOW, soldier.selected(player));
        soldier.issued(player);
        assertFalse(soldier.pending(player));
    }

    @Test void savedRifleChangeRequiresFreshDeploymentAndNewLife() {
        var id = UUID.randomUUID();
        var initial = view(id, new PlayerKit.Selection(PlayerKit.MK18, PlayerKit.AK74M), true);
        var changed = view(id, new PlayerKit.Selection(PlayerKit.HK416D, PlayerKit.AK12), true);
        assertFalse(changed.matches(initial));
        for (var role : List.of(Role.NATO, Role.EDC)) {
            var life = new Rifleman();
            var first = initial.playerKits().get(role);
            var second = changed.playerKits().get(role);
            life.enlist(id, first);
            life.enlist(id, second);
            assertEquals(first, life.selected(id));
            life.issued(id);
            long generation = life.beginRespawn(id, false, second);
            assertTrue(life.finishRespawn(id, generation));
            assertEquals(second, life.selected(id));
            assertTrue(life.pending(id));
        }
    }

    @Test void staleTypedSelectionIsRejectedEvenWithMatchingText() {
        var id = UUID.randomUUID();
        var original = view(id, new PlayerKit.Selection(PlayerKit.M4A1, PlayerKit.AK47), true);
        var changed = view(id, new PlayerKit.Selection(PlayerKit.BOW, PlayerKit.AK47), true);
        assertFalse(changed.matches(original));
        assertTrue(changed.matches(changed));
        var standalone = view(id, original.playerKits(), false);
        assertEquals(PlayerKit.BOW, standalone.playerKits().nato());
        assertEquals(PlayerKit.BOW, standalone.playerKits().edc());
        assertNull(standalone.playerKits().get(Role.SPECTATE));
    }

    private static View view(UUID id, PlayerKit.Selection kits, boolean rifles) {
        return new View(id, "minecraft:overworld", Stage.SETUP, Settings.DEFAULT, List.of(), Role.NONE,
                "same", "same", false, false, 2, null, null, Map.of(), "", rifles, kits);
    }
}
