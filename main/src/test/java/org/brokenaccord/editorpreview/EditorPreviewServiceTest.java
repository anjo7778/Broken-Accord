package org.brokenaccord.editorpreview;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.editorpreview.EditorPreviewService.*;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.battlefield.SpawnPreview.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPreviewServiceTest {
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID OWNER = UUID.randomUUID();
    private static final String DIMENSION = "minecraft:overworld";
    private static final Sample SAFE = new Sample(true, true, true, true, true, true);
    private static final Sample OCCUPIED = new Sample(true, true, true, true, false, true);
    private static final BattlefieldPlan PLAN = BattlefieldPlan.checkpointToVillage(
            DIMENSION, new Point(0, 64, 0), Facing.EAST);
    private static final Roster ROSTER = new Roster(2, 1, Optional.of(Team.EDC));
    private static final Context LIVE = context(7, DIMENSION, PLAN.bounds(), ROSTER, true, false);

    private final EditorPreviewService service = new EditorPreviewService(SESSION, OWNER);
    private final Map<Point, Sample> samples = new HashMap<>();
    private long sequence;
    private long generation;

    EditorPreviewServiceTest() {
        for (int i = 0; i < PLAN.sectors().size(); i++)
            for (Team team : Team.values())
                for (Point point : PLAN.grid(i, team)) samples.put(point, SAFE);
    }

    private static Context context(long revision, String dimension, Bounds world, Roster roster,
                                   boolean canEdit, boolean active) {
        return new Context(SESSION, OWNER, revision, dimension, world, roster, canEdit, active);
    }

    private Submission submit() {
        return new Submission(++sequence, LIVE.revision(), PLAN);
    }

    private Terrain observe() {
        return new Terrain(++generation, samples);
    }

    private Preview preview() {
        return assertInstanceOf(Preview.class, service.preview(LIVE, submit(), observe()));
    }

    private Reply confirm(Preview preview) {
        return service.confirm(LIVE, submit(), preview.ticket(), observe());
    }

    private static void rejected(Reply reply) {
        assertFalse(assertInstanceOf(Rejected.class, reply).message().isBlank());
    }

    @Test void reportsBothGridsInCaptureOrderWithTheActualRoster() {
        Preview preview = preview();
        assertTrue(preview.clear());
        assertEquals(ROSTER, preview.roster());
        assertEquals(2, preview.reports().size());
        for (int i = 0; i < PLAN.sectors().size(); i++) {
            SectorReport report = preview.reports().get(i);
            assertEquals(PLAN.grid(i, Team.NATO), report.nato().clearPositions());
            assertEquals(PLAN.grid(i, Team.EDC), report.edc().clearPositions());
        }
        assertThrows(UnsupportedOperationException.class, () -> preview.reports().clear());
    }

    @Test void confirmsTheStoredPlanOnceEvenWhenTheRequestWasDecodedAgain() {
        Preview preview = preview();
        var copy = new BattlefieldPlan(PLAN.name(), DIMENSION, PLAN.bounds(), PLAN.sectors());
        var request = new Submission(++sequence, 7, copy);
        var result = service.confirm(LIVE, request, preview.ticket(), observe());
        assertSame(PLAN, assertInstanceOf(Confirmed.class, result).plan());
        rejected(service.confirm(LIVE, request, preview.ticket(), observe()));
        rejected(confirm(preview));
    }

    @Test void onlyTheNewestPreviewCanBeConfirmedAndOldTicketsDoNotConsumeIt() {
        Preview first = preview();
        Preview second = preview();
        assertNotEquals(first.ticket(), second.ticket());
        rejected(confirm(first));
        rejected(service.confirm(LIVE, submit(), null, observe()));
        assertInstanceOf(Confirmed.class, confirm(second));
    }

    @Test void rejectsDuplicateAndOutOfOrderSubmissionsAtTheSameRevision() {
        Submission late = submit();
        Submission current = submit();
        Preview preview = assertInstanceOf(Preview.class, service.preview(LIVE, current, observe()));
        rejected(service.preview(LIVE, current, observe()));
        rejected(service.preview(LIVE, late, observe()));
        rejected(service.confirm(LIVE, current, preview.ticket(), observe()));
        assertInstanceOf(Confirmed.class, confirm(preview));
    }

    @Test void isolatesOwnersAndSessionsEvenInTheSameDimension() {
        Preview preview = preview();
        for (Context other : List.of(
                new Context(SESSION, UUID.randomUUID(), 7, DIMENSION, PLAN.bounds(), ROSTER, true, false),
                new Context(UUID.randomUUID(), OWNER, 7, DIMENSION, PLAN.bounds(), ROSTER, true, false))) {
            rejected(service.preview(other, submit(), observe()));
            rejected(service.confirm(other, submit(), preview.ticket(), observe()));
        }
        var reopened = new EditorPreviewService(UUID.randomUUID(), OWNER);
        rejected(reopened.confirm(LIVE, submit(), preview.ticket(), observe()));
        assertInstanceOf(Confirmed.class, confirm(preview));
    }

    @Test void twoOpenSessionsCannotUseEachOthersTickets() {
        var id = UUID.randomUUID();
        var other = new EditorPreviewService(id, OWNER);
        var live = new Context(id, OWNER, 7, DIMENSION, PLAN.bounds(), ROSTER, true, false);
        Preview first = preview();
        Preview second = assertInstanceOf(Preview.class, other.preview(live, submit(), observe()));
        rejected(confirm(second));
        rejected(other.confirm(live, submit(), first.ticket(), observe()));
        assertInstanceOf(Confirmed.class, confirm(first));
        assertInstanceOf(Confirmed.class, other.confirm(live, submit(), second.ticket(), observe()));
    }

    @Test void staleRevisionAndServerRevisionChangeBothRequireAnotherPreview() {
        rejected(service.preview(LIVE, new Submission(++sequence, 6, PLAN), observe()));
        Preview first = preview();
        rejected(service.confirm(LIVE, new Submission(++sequence, 6, PLAN), first.ticket(), observe()));
        rejected(confirm(first));
        Preview second = preview();
        Context changed = context(8, DIMENSION, PLAN.bounds(), ROSTER, true, false);
        rejected(service.confirm(changed, new Submission(++sequence, 8, PLAN), second.ticket(), observe()));
        rejected(confirm(second));
    }

    @Test void permissionLossOrAnActiveRoundRevokesConfirmation() {
        for (Context unavailable : List.of(
                context(7, DIMENSION, PLAN.bounds(), ROSTER, false, false),
                context(7, DIMENSION, PLAN.bounds(), ROSTER, true, true))) {
            Preview preview = preview();
            rejected(service.confirm(unavailable, submit(), preview.ticket(), observe()));
            rejected(confirm(preview));
            rejected(service.preview(unavailable, submit(), observe()));
        }
    }

    @Test void rejectsInvalidDraftWrongDimensionAndInsufficientWorldLimits() {
        var empty = new BattlefieldPlan("Draft", DIMENSION, PLAN.bounds(), List.of());
        rejected(service.preview(LIVE, new Submission(++sequence, 7, empty), observe()));
        var clipped = new Bounds(PLAN.bounds().min(), new Point(63, 72, 32));
        for (Context changed : List.of(
                context(7, "minecraft:the_nether", PLAN.bounds(), ROSTER, true, false),
                context(7, DIMENSION, clipped, ROSTER, true, false))) {
            rejected(service.preview(changed, submit(), observe()));
            Preview preview = preview();
            rejected(service.confirm(changed, submit(), preview.ticket(), observe()));
        }
    }

    @Test void evenAnExpandedBorderOrHeightChangeRequiresNewConsent() {
        for (Point max : List.of(new Point(65, 72, 32), new Point(64, 73, 32))) {
            var wider = new Bounds(PLAN.bounds().min(), max);
            var changed = context(7, DIMENSION, wider, ROSTER, true, false);
            Preview preview = preview();
            rejected(service.confirm(changed, submit(), preview.ticket(), observe()));
            rejected(confirm(preview));
        }
    }

    @Test void comparesDeploymentOnlyEditsNamesAndOrderAsPartOfTheFullPlan() {
        Sector last = PLAN.sectors().getLast();
        var shifted = new Deployment(7, 1, 0, 5, 7);
        var gridEdit = PLAN.replace(1, new Sector(last.name(), last.center(), last.facing(),
                last.radius(), last.nato(), shifted));
        gridEdit.requireValid();
        for (BattlefieldPlan edit : List.of(gridEdit, PLAN.move(1, 0),
                new BattlefieldPlan("Renamed", DIMENSION, PLAN.bounds(), PLAN.sectors()))) {
            Preview preview = preview();
            var changed = new Submission(++sequence, 7, edit);
            rejected(service.confirm(LIVE, changed, preview.ticket(), observe()));
            rejected(confirm(preview));
        }
    }

    @Test void rosterChangesRejectEvenWhenAllGridsStillHaveCapacity() {
        for (Roster roster : List.of(new Roster(3, 1, ROSTER.player()), new Roster(2, 2, ROSTER.player()),
                new Roster(2, 1, Optional.of(Team.NATO)), new Roster(2, 1, Optional.empty()))) {
            var changed = context(7, DIMENSION, PLAN.bounds(), roster, true, false);
            Preview preview = preview();
            rejected(service.confirm(changed, submit(), preview.ticket(), observe()));
        }
        assertThrows(IllegalArgumentException.class, () -> new Roster(0, 1, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Roster(1, 257, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Roster(257, 1, Optional.empty()));
        assertEquals(256, new Roster(256, 256, Optional.empty()).natoBots());
    }

    @Test void missingFinalSectorPlayerSlotStaysUnknownAndCannotBeApplied() {
        Preview previous = preview();
        List<Point> finalGrid = PLAN.grid(1, Team.EDC);
        finalGrid.subList(1, finalGrid.size()).forEach(samples::remove);
        Preview diagnostic = preview();
        var edc = diagnostic.reports().getLast().edc();
        assertEquals(CLEAR, edc.capacity(1, false));
        assertEquals(UNKNOWN, edc.capacity(1, true));
        assertFalse(diagnostic.clear());
        finalGrid.forEach(point -> samples.put(point, SAFE));
        rejected(confirm(previous));
        rejected(confirm(diagnostic));
    }

    @Test void blockedNatoGridCannotAuthorizeAnySector() {
        var nato = new SpawnPreview(PLAN, DIMENSION, PLAN.bounds(), 0, Team.NATO);
        nato.columns().forEach(column -> column.forEach(feet -> samples.put(feet, OCCUPIED)));
        Preview diagnostic = preview();
        assertEquals(BLOCKED, diagnostic.reports().getFirst().nato().capacity(2, false));
        assertFalse(diagnostic.clear());
        rejected(confirm(diagnostic));
    }

    @Test void missingReusedOrOlderTerrainSpendsTheMatchingTicket() {
        Terrain initial = observe();
        var preview = assertInstanceOf(Preview.class, service.preview(LIVE, submit(), initial));
        rejected(service.confirm(LIVE, submit(), preview.ticket(), initial));
        rejected(confirm(preview));
        Preview second = preview();
        rejected(service.confirm(LIVE, submit(), second.ticket(), initial));
        rejected(confirm(second));
        Preview third = preview();
        rejected(service.confirm(LIVE, submit(), third.ticket(), null));
        rejected(confirm(third));
        rejected(service.preview(LIVE, submit(), initial));
    }

    @Test void freshOccupancyChangeOnASpareSlotRequiresANewPreview() {
        Preview first = preview();
        var spare = PLAN.grid(1, Team.EDC).getLast();
        samples.put(spare, OCCUPIED);
        rejected(confirm(first));
        samples.put(spare, SAFE);
        rejected(confirm(first));
        assertInstanceOf(Confirmed.class, confirm(preview()));
    }

    @Test void alternateHeightChangesAreBoundEvenWhenSuggestedFeetStayIdentical() {
        var feet = PLAN.grid(0, Team.NATO).getFirst();
        var alternate = new Point(feet.x(), feet.y() + 1, feet.z());
        samples.put(alternate, OCCUPIED);
        Preview first = preview();
        samples.remove(alternate);
        rejected(confirm(first));
        assertEquals(first.reports(), preview().reports());
    }

    @Test void freezesObservationsAndIgnoresUnrelatedWorldPositions() {
        Terrain snapshot = observe();
        samples.clear();
        var first = assertInstanceOf(Preview.class, service.preview(LIVE, submit(), snapshot));
        assertTrue(first.clear());
        samples.putAll(snapshot.samples());
        samples.put(new Point(500, 64, 500), OCCUPIED);
        assertInstanceOf(Confirmed.class, confirm(first));
    }

    @Test void failedReplacementRevokesThePreviousTicket() {
        Preview first = preview();
        rejected(service.preview(LIVE, submit(), null));
        rejected(confirm(first));
    }

    @Test void explicitInvalidationAllowsFreshPreviewButCloseIsTerminal() {
        Preview first = preview();
        service.invalidate();
        rejected(confirm(first));
        Preview second = preview();
        service.close();
        rejected(confirm(second));
        rejected(service.preview(LIVE, submit(), observe()));
    }
}
