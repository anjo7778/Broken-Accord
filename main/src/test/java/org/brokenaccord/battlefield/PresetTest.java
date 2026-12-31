package org.brokenaccord.battlefield;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PresetTest {
    private final BattlefieldPlan demo = BattlefieldPlan.checkpointToVillage(
            "minecraft:overworld", new Point(-8, 64, 12), Facing.SOUTH);

    @Test void v1PreservesOrderNamesBoundsAndAsymmetricGrids() {
        var sector = new Sector("Brücke 北", new Point(-8, 64, 12), Facing.WEST, 8,
                new Deployment(4, -2, 1, 3, 4), new Deployment(9, 3, -1, 5, 2));
        var edited = demo.replace(0, sector).move(0, 1);
        byte[] bytes = PresetCodec.encode(edited);
        var text = new String(bytes, UTF_8);
        assertTrue(text.startsWith("BA-PLAN\t1\nplan\tCheckpoint to village\tminecraft:overworld\t2\n"));
        assertTrue(text.endsWith("sector\tBrücke 北\t-8\t64\t12\tWEST\t8\t4\t-2\t1\t3\t4\t9\t3\t-1\t5\t2\n"));
        assertEquals(edited, PresetCodec.decode(bytes));
        assertEquals(edited, PresetCodec.decode(text.replace("\n", "\r\n").getBytes(UTF_8)));
        assertArrayEquals(bytes, PresetCodec.encode(PresetCodec.decode(bytes)));
    }

    @Test void rejectsUnsupportedMalformedTruncatedAndOversizedPayloads() {
        String valid = new String(PresetCodec.encode(demo), UTF_8);
        for (String input : List.of("", valid.replace("BA-PLAN\t1", "BA-PLAN\t2"),
                valid.substring(0, valid.lastIndexOf("sector")), valid + "extra\n",
                valid.replace("overworld\t2", "overworld\t1"), valid.replace("SOUTH", "UP"),
                valid.replace("SOUTH\t6", "SOUTH\t11"), valid.replace("SOUTH\t6", "SOUTH\t2147483648"),
                valid.replace("SOUTH\t6", "SOUTH\t6\t7"), valid.replace("\tCheckpoint\t", "\t\t")))
            assertThrows(IllegalArgumentException.class, () -> PresetCodec.decode(input.getBytes(UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> PresetCodec.decode(new byte[]{(byte) 0xff}));
        assertThrows(IllegalArgumentException.class, () -> PresetCodec.decode(new byte[PresetCodec.MAX_BYTES + 1]));
    }

    @Test void invalidLabelsCannotInjectRowsOrLoseDataOnSave() {
        for (String name : List.of("  ", "a\tb", "a\nsector", "\uD800", "a".repeat(65), "a\u202Eb")) {
            var draft = new BattlefieldPlan(name, demo.dimension(), demo.bounds(), demo.sectors());
            assertThrows(IllegalArgumentException.class, () -> PresetCodec.encode(draft));
        }
    }

    @Test void detachedSnapshotsSurviveReopenAndNeverUseNamesAsPaths(@TempDir Path folder) throws IOException {
        var store = new PresetStore(folder);
        var named = new BattlefieldPlan("../name", demo.dimension(), demo.bounds(), demo.sectors());
        var first = store.save(named);
        var second = store.save(named.move(0, 1));
        Files.writeString(folder.resolve("unrelated.bap"), "unrelated");
        Files.writeString(folder.resolve("ba-pending.tmp"), "incomplete");
        var reopened = new PresetStore(folder);
        assertEquals(Set.of(first, second), Set.copyOf(reopened.ids()));
        assertEquals(named, reopened.load(first));
        assertEquals(named.move(0, 1), reopened.load(second));
        assertThrows(IllegalArgumentException.class, () -> reopened.save(named.remove(1).remove(0)));
        Files.write(folder.resolve(second + ".bap"), new byte[PresetCodec.MAX_BYTES + 1]);
        assertThrows(IllegalArgumentException.class, () -> reopened.load(second));
        assertEquals(named, reopened.load(first));
        assertEquals(2, reopened.ids().size());
    }
}
