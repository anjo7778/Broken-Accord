package org.brokenaccord.editorgateway;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.PresetCodec;
import org.brokenaccord.battlefield.PresetStore;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.client.editor.EditorGateway.*;
import org.brokenaccord.editorgateway.EditorSessionGateway.Session;
import org.brokenaccord.editorpreview.EditorPreviewService.Context;
import org.brokenaccord.editorpreview.EditorPreviewService.Roster;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;
import org.brokenaccord.presetcatalog.PresetCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.brokenaccord.battlefield.SpawnPreview.Status.*;
import static org.brokenaccord.client.editor.EditorGateway.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorSessionGatewayTest {
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID OWNER = UUID.randomUUID();
    private static final BattlefieldPlan PLAN = BattlefieldPlan.checkpointToVillage(
            "minecraft:overworld", new Point(-16, 64, 4), Facing.EAST);
    private static final Roster ROSTER = new Roster(3, 2, Optional.of(Team.EDC));
    private static final Sample SAFE = new Sample(true, true, true, true, true, true);
    private static final Sample OCCUPIED = new Sample(true, true, true, true, false, true);
    private static final Set<Action> ALL = EnumSet.allOf(Action.class);

    // Drive each hop explicitly, including expired timers and delayed server returns.
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean reject;
        boolean running;

        @Override public void execute(Runnable task) {
            if (reject) throw new RejectedExecutionException("private details");
            tasks.add(task);
        }

        void step() {
            running = true;
            try {
                tasks.remove().run();
            } finally {
                running = false;
            }
        }
    }

    @TempDir Path root;
    private Path directory;
    private final Queue server = new Queue(), io = new Queue(), deadlines = new Queue();
    private final Map<Point, Sample> samples = new HashMap<>();
    private Session current = session(7, ALL);
    private PresetStore store;
    private EditorSessionGateway gateway;
    private Runnable duringSample = () -> {};
    private int reads;
    private long generation;
    private boolean lost;

    private static Session session(long revision, Set<Action> rights) {
        return new Session(new Context(SESSION, OWNER, revision, PLAN.dimension(), PLAN.bounds(),
                ROSTER, true, false), rights);
    }

    @BeforeEach void open() throws IOException {
        directory = Files.createDirectory(root.resolve("presets"));
        store = new PresetStore(directory);
        server.execute(() -> gateway = new EditorSessionGateway(SESSION, OWNER, () -> {
            assertTrue(server.running);
            reads++;
            if (lost) throw new IllegalStateException("private details");
            return current;
        }, (context, plan) -> {
            assertTrue(server.running);
            assertEquals(current.context(), context);
            duringSample.run();
            return new Terrain(++generation, samples);
        }, store, server, io, deadlines));
        server.step();
    }

    private static Request request(Action action) {
        return new Request(action, 7, PLAN, Optional.empty());
    }

    private static Request load(UUID id) {
        // LOAD must ignore the incomplete current draft and look up only the selected UUID.
        return new Request(LOAD, 7, PLAN.remove(1).remove(0), Optional.of(id));
    }

    private static Reply done(CompletionStage<Reply> stage) {
        var future = stage.toCompletableFuture();
        assertTrue(future.isDone());
        Reply reply = future.getNow(null);
        assertFalse(reply.message().isBlank());
        assertFalse(reply.message().contains("private details"));
        return reply;
    }

    private static String notice(CompletionStage<Reply> stage) {
        return assertInstanceOf(Notice.class, done(stage)).message();
    }

    private Reply roundTrip(CompletionStage<Reply> stage) {
        assertFalse(stage.toCompletableFuture().isDone());
        server.step();
        assertFalse(stage.toCompletableFuture().isDone());
        io.step();
        assertFalse(stage.toCompletableFuture().isDone());
        server.step();
        return done(stage);
    }

    private void refresh() {
        server.execute(gateway::refreshAccess);
        server.step();
    }

    private Preview preview() {
        var stage = gateway.submit(request(PREVIEW));
        assertFalse(stage.toCompletableFuture().isDone());
        server.step();
        return assertInstanceOf(Preview.class, done(stage));
    }

    @Test void translatesRealPreviewInCaptureOrderAndNeverAcceptsApply() {
        for (int i = 0; i < PLAN.sectors().size(); i++)
            for (Team team : Team.values())
                for (Point point : PLAN.grid(i, team)) samples.put(point, SAFE);

        Access access = gateway.access();
        assertSame(access, gateway.access());
        assertEquals(1, reads);
        assertEquals(Set.of(PREVIEW, SAVE, LOAD), access.allowed());
        Preview first = preview();
        assertEquals(2, first.reports().size());
        for (int i = 0; i < first.reports().size(); i++) {
            var report = first.reports().get(i);
            assertEquals(PLAN.grid(i, Team.NATO), report.nato().result().clearPositions());
            assertEquals(PLAN.grid(i, Team.EDC), report.edc().result().clearPositions());
            assertEquals(3, report.nato().bots());
            assertFalse(report.nato().player());
            assertEquals(2, report.edc().bots());
            assertTrue(report.edc().player());
        }
        assertSame(access, gateway.access());
        notice(gateway.submit(new Request(APPLY, 7, PLAN, Optional.of(first.ticket()))));
        assertTrue(server.tasks.isEmpty());
        assertNotEquals(first.ticket(), preview().ticket());
        assertTrue(io.tasks.isEmpty());
    }

    @Test void preservesBlockedAndMissingObservationsAndRejectsReusedGeneration() {
        var grid = new SpawnPreview(PLAN, PLAN.dimension(), PLAN.bounds(), 0, Team.NATO);
        grid.columns().forEach(column -> column.forEach(point -> samples.put(point, OCCUPIED)));
        var report = preview().reports().getFirst();
        assertEquals(BLOCKED, report.nato().result().capacity(3, false));
        assertEquals(UNKNOWN, report.edc().result().capacity(2, true));
        generation = 0;
        var reused = gateway.submit(request(PREVIEW));
        server.step();
        assertTrue(notice(reused).contains("Fresh"));
    }

    @Test void rejectsMalformedRequestsBeforeDispatch() {
        notice(gateway.submit(null));
        notice(gateway.submit(new Request(null, 7, PLAN, Optional.empty())));
        notice(gateway.submit(new Request(PREVIEW, 7, null, Optional.empty())));
        notice(gateway.submit(new Request(SAVE, 7, PLAN, null)));
        for (Action action : List.of(PREVIEW, SAVE))
            notice(gateway.submit(new Request(action, 7, PLAN, Optional.of(OWNER))));
        notice(gateway.submit(request(LOAD)));
        notice(gateway.submit(request(APPLY)));
        notice(gateway.submit(new Request(SAVE, 6, PLAN, Optional.empty())));
        assertTrue(server.tasks.isEmpty());
        assertTrue(io.tasks.isEmpty());
    }

    @Test void validatesBeforeSamplingOrWriting() {
        var invalid = PLAN.remove(1).remove(0);
        var other = new BattlefieldPlan(PLAN.name(), "minecraft:the_end", PLAN.bounds(), PLAN.sectors());
        var outside = BattlefieldPlan.checkpointToVillage(PLAN.dimension(), new Point(200, 64, 0), Facing.WEST);
        for (var plan : List.of(invalid, other, outside)) {
            var result = gateway.submit(new Request(PREVIEW, 7, plan, Optional.empty()));
            server.step();
            notice(result);
        }
        var result = gateway.submit(new Request(SAVE, 7, invalid, Optional.empty()));
        server.step();
        notice(result);
        assertEquals(0, generation);
        assertTrue(io.tasks.isEmpty());
    }

    @Test void ownerSwitchRetiresQueuedWorkPermanently() {
        var result = gateway.submit(request(SAVE));
        current = new Session(new Context(SESSION, UUID.randomUUID(), 8, PLAN.dimension(),
                PLAN.bounds(), ROSTER, true, false), ALL);
        server.step();
        notice(result);
        assertTrue(io.tasks.isEmpty());
        current = session(9, ALL);
        refresh();
        assertTrue(gateway.access().allowed().isEmpty());
    }

    @Test void replacedSessionCannotBorrowTheSameOwner() {
        current = new Session(new Context(UUID.randomUUID(), OWNER, 7, PLAN.dimension(),
                PLAN.bounds(), ROSTER, true, false), ALL);
        var result = gateway.submit(request(PREVIEW));
        server.step();
        notice(result);
        assertEquals(0, generation);
        assertTrue(gateway.access().allowed().isEmpty());
    }

    @Test void lostAuthorityFailsClosedWithoutExposingExceptionDetails() {
        lost = true;
        var result = gateway.submit(request(PREVIEW));
        server.step();
        notice(result);
        assertTrue(gateway.access().allowed().isEmpty());
        assertEquals(0, generation);
    }

    @Test void roundAndPermissionLocksOverrideActionGrants() {
        for (int revision = 8; revision <= 9; revision++) {
            current = new Session(new Context(SESSION, OWNER, revision, PLAN.dimension(), PLAN.bounds(),
                    ROSTER, revision == 8, revision == 8), ALL);
            refresh();
            assertTrue(gateway.access().allowed().isEmpty());
            notice(gateway.submit(new Request(SAVE, revision, PLAN, Optional.empty())));
            notice(gateway.refreshPresets(false));
        }
        current = session(10, Set.of(PREVIEW));
        refresh();
        assertEquals(Set.of(PREVIEW), gateway.access().allowed());
        notice(gateway.submit(new Request(SAVE, 10, PLAN, Optional.empty())));
        assertTrue(io.tasks.isEmpty());
    }

    @Test void changedAuthorityWithoutANewRevisionCannotReuseOldAccess() {
        current = session(7, Set.of(LOAD));
        var result = gateway.submit(request(PREVIEW));
        server.step();
        notice(result);
        assertTrue(gateway.access().allowed().isEmpty());
        assertEquals(0, generation);
    }

    @Test void revisionChangeDuringSamplingDiscardsThePreview() {
        duringSample = () -> current = session(8, ALL);
        var result = gateway.submit(request(PREVIEW));
        server.step();
        notice(result);
        assertEquals(1, generation);
        assertEquals(8, gateway.access().revision());
        notice(gateway.submit(request(PREVIEW)));
    }

    @Test void savesRelistsAndLoadsAnIndependentDraftById() throws IOException {
        var save = gateway.submit(request(SAVE));
        assertTrue(io.tasks.isEmpty());
        server.step();
        assertTrue(store.ids().isEmpty());
        io.step();
        assertTrue(gateway.access().presets().isEmpty());
        server.step();
        assertEquals("Preset saved.", notice(save));
        UUID id = store.ids().getFirst();
        assertEquals(List.of(new Preset(id, PLAN.name())), gateway.access().presets());
        var restored = assertInstanceOf(Loaded.class, roundTrip(gateway.submit(load(id))));
        assertEquals(PLAN, restored.plan());
        assertNotSame(PLAN, restored.plan());
        assertEquals(0, generation);
        assertFalse(gateway.access().allowed().contains(APPLY));
    }

    @Test void catalogDisplaysDistinctLabelsAndReloadsCurrentFileContents() throws IOException {
        UUID first = store.save(PLAN);
        UUID second = store.save(PLAN.move(0, 1));
        roundTrip(gateway.refreshPresets(false));
        var rows = gateway.access().presets();
        assertEquals(2, rows.size());
        assertNotEquals(rows.getFirst().name(), rows.getLast().name());
        assertEquals(Set.of(first, second), Set.of(rows.getFirst().id(), rows.getLast().id()));
        var changed = PLAN.remove(1);
        Files.write(directory.resolve(first + ".bap"), PresetCodec.encode(changed));
        assertEquals(changed, assertInstanceOf(Loaded.class, roundTrip(gateway.submit(load(first)))).plan());
        Files.writeString(directory.resolve(first + ".bap"), "invalid");
        assertInstanceOf(Notice.class, roundTrip(gateway.submit(load(first))));
        assertEquals(List.of(new Preset(second, PLAN.name())), gateway.access().presets());
    }

    @Test void onlyIdsOnTheVisiblePageCanLoadEvenAfterAnUnreadablePage() throws IOException {
        for (int i = 1; i <= PresetCatalog.PAGE_SIZE; i++)
            Files.writeString(directory.resolve(new UUID(0, i) + ".bap"), "invalid");
        UUID last = new UUID(0, PresetCatalog.PAGE_SIZE + 1);
        Files.write(directory.resolve(last + ".bap"), PresetCodec.encode(PLAN));
        var first = roundTrip(gateway.refreshPresets(false));
        assertTrue(first.message().contains("64"));
        assertTrue(gateway.access().presets().isEmpty());
        var hidden = gateway.submit(load(last));
        server.step();
        notice(hidden);
        assertTrue(io.tasks.isEmpty());
        roundTrip(gateway.refreshPresets(true));
        assertEquals(List.of(new Preset(last, PLAN.name())), gateway.access().presets());
        assertInstanceOf(Loaded.class, roundTrip(gateway.submit(load(last))));
    }

    @Test void saveOnlyPermissionDoesNotDiscloseAnyPickerEntries() throws IOException {
        store.save(PLAN);
        current = session(8, Set.of(SAVE));
        refresh();
        var save = new Request(SAVE, 8, PLAN, Optional.empty());
        assertEquals("Preset saved.", roundTrip(gateway.submit(save)).message());
        assertEquals(2, store.ids().size());
        assertTrue(gateway.access().presets().isEmpty());
        notice(gateway.refreshPresets(false));
    }

    @Test void unavailableStoreReturnsSafeNoticesAndKeepsPreviewUsable() throws IOException {
        Files.delete(directory);
        assertInstanceOf(Notice.class, roundTrip(gateway.refreshPresets(false)));
        assertTrue(roundTrip(gateway.submit(request(SAVE))).message().contains("Could not save"));
        assertTrue(gateway.access().presets().isEmpty());
        preview();
    }

    @Test void deniedWhileQueuedCancelsTheWriteBeforeIoStarts() throws IOException {
        var save = gateway.submit(request(SAVE));
        server.step();
        current = session(8, Set.of(PREVIEW));
        refresh();
        notice(save);
        io.step();
        assertTrue(store.ids().isEmpty());
        assertTrue(server.tasks.isEmpty());
    }

    @Test void staleSaveCompletionCannotPublishItsPicker() throws IOException {
        var save = gateway.submit(request(SAVE));
        server.step();
        io.step();
        assertEquals(1, store.ids().size());
        current = session(8, Set.of(PREVIEW));
        server.step();
        assertTrue(notice(save).contains("changed"));
        assertTrue(gateway.access().presets().isEmpty());
        assertEquals(Set.of(PREVIEW), gateway.access().allowed());
    }

    @Test void staleLoadCannotReplaceTheDraftOrKeepRevokedNames() throws IOException {
        UUID id = store.save(PLAN);
        roundTrip(gateway.refreshPresets(false));
        var result = gateway.submit(load(id));
        server.step();
        io.step();
        current = session(8, Set.of(SAVE));
        server.step();
        notice(result);
        assertTrue(gateway.access().presets().isEmpty());
    }

    @Test void closeRetiresAnOutstandingReadAndErasesThePicker() throws IOException {
        UUID id = store.save(PLAN);
        roundTrip(gateway.refreshPresets(false));
        var result = gateway.submit(load(id));
        server.step();
        server.execute(gateway::close);
        io.step();
        server.step();
        notice(result);
        server.step();
        assertTrue(gateway.access().presets().isEmpty());
        assertTrue(gateway.access().allowed().isEmpty());
        notice(gateway.submit(request(PREVIEW)));
    }

    @Test void duplicateSaveIsRejectedAndExpiredTimersCannotCancelANewerRequest() throws IOException {
        var save = gateway.submit(request(SAVE));
        notice(gateway.submit(request(SAVE)));
        assertEquals("Preset saved.", roundTrip(save).message());
        assertEquals(1, store.ids().size());
        var newer = gateway.submit(request(PREVIEW));
        deadlines.step();
        assertFalse(newer.toCompletableFuture().isDone());
        server.step();
        assertInstanceOf(Preview.class, done(newer));
    }

    @Test void timeoutAndLateServerReturnCannotOverwriteANewerPage() throws IOException {
        store.save(PLAN);
        var old = gateway.refreshPresets(false);
        server.step();
        io.step();
        deadlines.step();
        assertTrue(notice(old).contains("timed out"));
        store.save(PLAN.move(0, 1));
        var next = gateway.refreshPresets(false);
        server.step();
        assertTrue(gateway.access().presets().isEmpty());
        roundTrip(next);
        assertEquals(2, gateway.access().presets().size());
    }

    @Test void rejectedDispatchAtEachHopReleasesTheRequestSlot() {
        deadlines.reject = true;
        notice(gateway.submit(request(PREVIEW)));
        deadlines.reject = false;
        server.reject = true;
        notice(gateway.submit(request(PREVIEW)));
        server.reject = false;
        io.reject = true;
        var save = gateway.submit(request(SAVE));
        server.step();
        notice(save);
        io.reject = false;
        var list = gateway.refreshPresets(false);
        server.step();
        server.reject = true;
        io.step();
        notice(list);
        server.reject = false;
        preview();
    }

    @Test void missingSessionWhileReturningFromDiskClosesAccess() throws IOException {
        store.save(PLAN);
        var listing = gateway.refreshPresets(false);
        server.step();
        io.step();
        current = null;
        server.step();
        notice(listing);
        assertTrue(gateway.access().allowed().isEmpty());
        assertTrue(gateway.access().presets().isEmpty());
    }

    @Test void rollbackCannotResurrectAnEarlierRevision() {
        current = session(9, ALL);
        refresh();
        current = session(7, ALL);
        refresh();
        assertTrue(gateway.access().allowed().isEmpty());
        notice(gateway.submit(request(PREVIEW)));
        assertTrue(server.tasks.isEmpty());
    }

    @Test void failedSamplerCanRecoverWithoutLeakingInternalDetails() {
        duringSample = () -> { throw new IllegalStateException("private details"); };
        var result = gateway.submit(request(PREVIEW));
        server.step();
        notice(result);
        duringSample = () -> {};
        preview();
    }
}
