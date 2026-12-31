package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class QuickPlayMapsTest {
    @Test void noWorldFallbackAndNoRuleInheritance() {
        var random = new Random(2101);
        var flat = QuickPlayMaps.FLAT;
        assertTrue(QuickPlayMaps.choose(List.of(), flat, random).isEmpty());
        assertSame(flat, QuickPlayMaps.choose(List.of(flat, flat), flat, random).orElseThrow());
        assertEquals(new BattleMenu.Settings(8, 30, 120), flat.rules());
    }

    @Test void neverReuseAnExistingSaveOrAcceptAnOccupiedReservation(@TempDir Path saves) throws IOException {
        var first = QuickPlaySession.prepare(QuickPlayMaps.FLAT, saves, 42L);
        assertTrue(first.unused());
        var old = Files.createDirectory(saves.resolve(first.folder()));
        var marker = Files.writeString(old.resolve("level.dat"), "keep");
        assertFalse(first.unused());

        var next = QuickPlaySession.prepare(QuickPlayMaps.FLAT, saves, 57L);
        assertTrue(next.unused());
        assertNotEquals(first.folder(), next.folder());
        assertEquals(57L, next.seed());
        assertEquals("keep", Files.readString(marker));
        assertEquals(saves, saves.resolve(next.folder()).normalize().getParent());
    }

    @Test void skipOnlyThePreviousIndex() {
        var ids = List.of(1, 2, 3);
        for (int previous : ids) {
            var remaining = ids.stream().filter(id -> id != previous).toList();
            for (int draw = 0; draw < remaining.size(); draw++) {
                final int index = draw;
                var random = new Random(0) {
                    @Override public int nextInt(int bound) {
                        assertEquals(2, bound);
                        return index;
                    }
                };
                assertEquals(remaining.get(index), QuickPlayMaps.pick(ids, previous, random).orElseThrow());
            }
        }
        assertEquals(1, QuickPlayMaps.pick(List.of(1, 2), 2, new Random(0)).orElseThrow().intValue());
    }
}
