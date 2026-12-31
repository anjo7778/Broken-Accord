package org.brokenaccord.presetcatalog;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.PresetCodec;
import org.brokenaccord.battlefield.PresetStore;
import org.brokenaccord.presetcatalog.PresetCatalog.Summary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PresetCatalogTest {
    @TempDir Path directory;
    private PresetStore store;
    private PresetCatalog catalog;
    private final BattlefieldPlan demo = BattlefieldPlan.checkpointToVillage(
            "minecraft:overworld", new Point(-8, 64, 12), Facing.EAST);

    @BeforeEach void open() throws IOException {
        store = new PresetStore(directory);
        catalog = new PresetCatalog(store);
    }

    private BattlefieldPlan named(String name) {
        return new BattlefieldPlan(name, demo.dimension(), demo.bounds(), demo.sectors());
    }

    private UUID id(int sequence) {
        return new UUID(0, sequence);
    }

    private Path file(int sequence) {
        return directory.resolve(id(sequence) + ".bap");
    }

    @Test void ignoresUnrelatedFilesAndDirectories() throws IOException {
        Files.writeString(directory.resolve("temporary.tmp"), "pending");
        Files.write(directory.resolve("plan.bap"), PresetCodec.encode(demo));
        Files.createDirectory(file(1));
        assertEquals(new PresetCatalog.Listing(List.of(), 0, Optional.empty()), catalog.list());
    }

    @Test void summariesAreImmutableAndSortedIndependentlyOfCreationOrder() throws IOException {
        Files.write(file(1), PresetCodec.encode(named("Zulu")));
        Files.write(file(3), PresetCodec.encode(named("alpha").remove(1)));
        Files.write(file(2), PresetCodec.encode(named("Brücke 北")));
        var page = catalog.list();
        assertEquals(List.of(new Summary(id(3), "alpha", "alpha", demo.dimension(), 1),
                new Summary(id(2), "Brücke 北", "Brücke 北", demo.dimension(), 2),
                new Summary(id(1), "Zulu", "Zulu", demo.dimension(), 2)), page.presets());
        assertThrows(UnsupportedOperationException.class, () -> page.presets().clear());
        assertEquals(page, new PresetCatalog(new PresetStore(directory)).list());
    }

    @Test void duplicatesKeepTheirOwnIdsAndAvoidRealNumberedNames() throws IOException {
        Files.write(file(3), PresetCodec.encode(named("Hill").move(0, 1)));
        Files.write(file(1), PresetCodec.encode(named("Hill")));
        Files.write(file(2), PresetCodec.encode(named(" hill ")));
        Files.write(file(4), PresetCodec.encode(named("[1] Hill")));
        var rows = catalog.list().presets();
        assertEquals(List.of(id(4), id(1), id(2), id(3)), rows.stream().map(Summary::id).toList());
        assertEquals(List.of("[1] Hill", "[2] Hill", "[3] hill", "[4] Hill"),
                rows.stream().map(Summary::displayName).toList());
        assertEquals(named(" hill "), catalog.load(id(2)));
        assertEquals(named("Hill").move(0, 1), catalog.load(id(3)));
    }

    @Test void brokenEntriesDoNotHideValidNeighbors() throws IOException {
        Files.write(file(1), new byte[]{(byte) 0xff});
        Files.write(file(2), new byte[PresetCodec.MAX_BYTES + 1]);
        Files.writeString(file(3), new String(PresetCodec.encode(demo), java.nio.charset.StandardCharsets.UTF_8)
                .replace("EAST\t6", "EAST\t11"));
        Files.write(file(4), PresetCodec.encode(demo));
        var page = catalog.list();
        assertEquals(3, page.unreadable());
        assertEquals(List.of(id(4)), page.presets().stream().map(Summary::id).toList());
        assertTrue(page.nextAfter().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> catalog.load(id(3)));
    }

    @Test void fullPageUsesStoreOrderForContinuationEvenWhenDisplayOrderDiffers() throws IOException {
        int limit = PresetCatalog.PAGE_SIZE;
        byte[] bytes = PresetCodec.encode(demo);
        for (int i = 1; i < limit; i++) Files.write(file(i), bytes);
        Files.write(file(limit), PresetCodec.encode(named("A")));
        assertTrue(catalog.list().nextAfter().isEmpty());
        Files.write(file(limit + 1), PresetCodec.encode(named("B")));
        var first = catalog.list();
        assertEquals(limit, first.presets().size());
        assertEquals(id(limit), first.presets().getFirst().id());
        assertEquals(Optional.of(id(limit)), first.nextAfter());
        var last = catalog.listAfter(first.nextAfter().orElseThrow());
        assertEquals(List.of(id(limit + 1)), last.presets().stream().map(Summary::id).toList());
        assertTrue(last.nextAfter().isEmpty());
    }

    @Test void badFilesConsumeTheBudgetAndContinuationSurvivesRemovedCursor() throws IOException {
        int limit = PresetCatalog.PAGE_SIZE;
        for (int i = 1; i <= limit; i++) Files.writeString(file(i), "invalid");
        Files.write(file(limit + 1), PresetCodec.encode(demo));
        var first = catalog.list();
        assertTrue(first.presets().isEmpty());
        assertEquals(limit, first.unreadable());
        Files.delete(file(limit));
        var next = catalog.listAfter(first.nextAfter().orElseThrow());
        assertEquals(id(limit + 1), next.presets().getFirst().id());
        assertEquals(0, next.unreadable());
        assertTrue(next.nextAfter().isEmpty());
    }

    @Test void loadsAreDetachedAndRevalidateAfterListing() throws IOException {
        var original = named("../ridge").move(0, 1);
        UUID saved = store.save(original);
        var row = catalog.list().presets().getFirst();
        assertEquals(saved, row.id());
        var draft = catalog.load(row.id());
        assertEquals(original, draft);
        assertNotSame(draft, catalog.load(saved));
        var path = directory.resolve(saved + ".bap");
        Files.writeString(path, "invalid");
        assertThrows(IllegalArgumentException.class, () -> catalog.load(saved));
        Files.delete(path);
        assertThrows(IOException.class, () -> catalog.load(saved));
        assertEquals(original, draft);
    }

    @Test void unavailableStoreIsNotAnEmptyCatalog() throws IOException {
        Path folder = Files.createDirectory(directory.resolve("private"));
        var missing = new PresetCatalog(new PresetStore(folder));
        Files.delete(folder);
        assertThrows(IOException.class, missing::list);
        assertThrows(IOException.class, () -> missing.load(id(1)));
    }
}
