package org.brokenaccord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.brokenaccord.BattleMenu.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class PlayerKitTest {
    @TempDir Path directory;

    @Test void defaultRiflesAndBowFallbackAreFactionBound() {
        assertEquals(List.of(PlayerKit.M4A1, PlayerKit.MK18, PlayerKit.HK416D),
                PlayerKit.choices(Role.NATO, true));
        assertEquals(List.of(PlayerKit.AK47, PlayerKit.AK74M, PlayerKit.AK12),
                PlayerKit.choices(Role.EDC, true));
        for (var role : List.of(Role.NONE, Role.SPECTATE)) {
            assertTrue(PlayerKit.choices(role, true).isEmpty());
            assertNull(PlayerKit.resolve(role, PlayerKit.BOW, true));
        }
        var crossed = new PlayerKit.Selection(PlayerKit.AK47, PlayerKit.M4A1);
        assertEquals(PlayerKit.M4A1, crossed.nato());
        assertEquals(PlayerKit.AK47, crossed.edc());
        var fallback = crossed.available(false);
        assertEquals(PlayerKit.BOW, fallback.nato());
        assertEquals(PlayerKit.BOW, fallback.edc());
        assertEquals(PlayerKit.AK47, crossed.available(true).edc());
    }

    @Test void rifleSelectionSurvivesRestartAndTemporaryStandaloneFallback() {
        Path file = directory.resolve("weapons");
        var store = new PlayerKitStore(file);
        for (var role : List.of(Role.NATO, Role.EDC)) {
            var other = role == Role.NATO ? Role.EDC : Role.NATO;
            assertTrue(PlayerKit.choices(role, false).isEmpty());
            for (var pick : PlayerKit.choices(role, true)) {
                PlayerKit unchanged = store.snapshot().get(other);
                assertTrue(store.save(role, pick));
                store = new PlayerKitStore(file);
                assertEquals(unchanged, store.snapshot().get(other));
                assertEquals(PlayerKit.BOW, store.snapshot().available(false).get(role));
                assertEquals(pick, store.snapshot().available(true).get(role));
                if (pick != PlayerKit.BOW) {
                    assertFalse(store.save(other, pick));
                    assertEquals(PlayerKit.resolve(other, null, true), PlayerKit.resolve(other, pick, true));
                }
            }
        }
    }

    @Test void gunDeterminesRounds() {
        assertEquals("556x45", PlayerKit.M4A1.ammoPath);
        assertEquals("556x45", PlayerKit.MK18.ammoPath);
        assertEquals("556x45", PlayerKit.HK416D.ammoPath);
        assertEquals("762x39", PlayerKit.AK47.ammoPath);
        assertEquals("545x39", PlayerKit.AK74M.ammoPath);
        assertEquals("545x39", PlayerKit.AK12.ammoPath);
        assertEquals("", PlayerKit.BOW.ammoPath);
    }

    @Test void saveIsExplicitAndIndependentAcrossRestart() throws Exception {
        Path file = directory.resolve("prefs");
        var store = new PlayerKitStore(file);
        assertFalse(store.save(Role.SPECTATE, PlayerKit.M4A1));
        assertFalse(store.save(Role.NATO, PlayerKit.AK47));
        assertFalse(store.save(Role.EDC, null));
        assertFalse(Files.exists(file));
        assertFalse(store.save(Role.NATO, PlayerKit.BOW));
        assertFalse(store.save(Role.EDC, PlayerKit.BOW));
        Files.writeString(file, "NATO=BOW\nEDC=BOW\n");
        assertEquals(new PlayerKit.Selection(PlayerKit.M4A1, PlayerKit.AK47), new PlayerKitStore(file).snapshot());
        assertEquals("NATO=BOW\nEDC=BOW\n", Files.readString(file));
        assertTrue(store.save(Role.NATO, PlayerKit.MK18));
        var again = new PlayerKitStore(file);
        assertEquals(new PlayerKit.Selection(PlayerKit.MK18, PlayerKit.AK47), again.snapshot());
        assertTrue(again.save(Role.EDC, PlayerKit.AK12));
        assertTrue(again.save(Role.NATO, PlayerKit.M4A1));
        assertEquals(new PlayerKit.Selection(PlayerKit.M4A1, PlayerKit.AK12), new PlayerKitStore(file).snapshot());
    }

    @Test void invalidValuesNeverAuthorizeForeignGearOrRewriteOnRead() throws Exception {
        Path file = directory.resolve("prefs");
        String invalid = "NATO=AK47\nEDC=unknown:weapon\n";
        Files.writeString(file, invalid);
        var store = new PlayerKitStore(file);
        assertEquals(new PlayerKit.Selection(PlayerKit.M4A1, PlayerKit.AK47), store.snapshot());
        assertEquals(invalid, Files.readString(file));
    }

    @Test void blockedWriteCannotCommitTheDraft() throws Exception {
        Path file = directory.resolve("prefs");
        var store = new PlayerKitStore(file);
        var before = store.snapshot();
        Files.createDirectory(file);
        assertFalse(store.save(Role.NATO, PlayerKit.MK18));
        assertSame(before, store.snapshot());
        assertTrue(Files.isDirectory(file));
    }
}
