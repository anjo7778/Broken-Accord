package org.brokenaccord.equipment;

import java.io.StringReader;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.brokenaccord.equipment.Blockout.Box;
import org.brokenaccord.equipment.Blockout.Part;
import org.brokenaccord.equipment.Blockout.Tint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlockoutTest {
    private final KitCatalog catalog = KitCatalog.standard();
    private final Map<String, List<Box>> models = Blockout.load();

    @Test void everyVisibleItemHasExactlyOneModel() {
        Set<String> visible = new HashSet<>();
        for (GearItem item : catalog.items()) if (!item.slot().concealed()) visible.add(item.id());
        assertEquals(visible, models.keySet());
    }

    @Test void uniformsAlwaysShowTheFactionMarkOnBothArms() {
        for (Faction faction : Faction.values()) {
            for (GearItem uniform : catalog.items(faction, Slot.UNIFORM)) {
                Set<Part> marked = new HashSet<>();
                for (Box box : models.get(uniform.id())) if (box.tint() == Tint.MARK) marked.add(box.part());
                assertEquals(Set.of(Part.LEFT_ARM, Part.RIGHT_ARM), marked, uniform.id());
            }
        }
        assertEquals(Faction.EDC.markRgb, Tint.MARK.rgb(Finish.CHARCOAL, Faction.EDC));
    }

    @Test void riflemenDifferInShapeAtHeadAndBody() {
        for (Part part : List.of(Part.HEAD, Part.BODY)) {
            assertNotEquals(shape(Faction.NATO, part), shape(Faction.EDC, part));
        }
    }

    @Test void malformedModelsNameTheItem() {
        for (String value : List.of("HEAD PRIMARY 0 0 0 1 1", "HAT PRIMARY 0 0 0 1 1 1",
                "HEAD PRIMARY 0 0 0 0 1 1", "HEAD PRIMARY 16 0 0 1 1 1", "HEAD PRIMARY NaN 0 0 1 1 1")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> Blockout.parse(new StringReader("sample=" + value)));
            assertTrue(error.getMessage().contains("sample"));
        }
    }

    /** Dimensions only, so colour cannot make two identical shapes pass. */
    private Set<List<Float>> shape(Faction faction, Part part) {
        Set<List<Float>> result = new HashSet<>();
        catalog.rifleman(faction).choices().forEach((slot, choice) -> {
            for (Box box : models.getOrDefault(choice.item(), List.of())) {
                if (box.part() == part) {
                    result.add(List.of(box.x(), box.y(), box.z(), box.width(), box.height(), box.depth()));
                }
            }
        });
        return result;
    }
}
