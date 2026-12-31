package org.brokenaccord.client.editor;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview.*;
import org.brokenaccord.client.editor.EditorGateway.*;
import org.junit.jupiter.api.Test;

import static org.brokenaccord.battlefield.BattlefieldPlan.Team.*;
import static org.brokenaccord.battlefield.SpawnPreview.Status.*;
import static org.brokenaccord.client.editor.BattlefieldDraft.Field.*;
import static org.brokenaccord.client.editor.EditorGateway.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class BattlefieldDraftTest {
    private static final UUID PRESET = new UUID(1, 2), TICKET = new UUID(3, 4);
    private static final Optional<UUID> NONE = Optional.empty();
    private final BattlefieldPlan source = BattlefieldPlan.checkpointToVillage(
            "minecraft:overworld", new Point(0, 64, 0), Facing.EAST);
    private final BattlefieldDraft draft = new BattlefieldDraft(source, access(5));

    private static Access access(long revision) {
        return new Access(revision, EnumSet.allOf(Action.class), List.of(new Preset(PRESET, "Village")), "");
    }

    private Grid grid(int index, Team team, Status status) {
        return new Grid(new Result(source.grid(index, team).stream()
                .map(p -> new Column(p, status, status == CLEAR ? Optional.of(p) : Optional.empty())).toList()),
                8, team == NATO);
    }

    private Preview report(Status lastSide) {
        return new Preview("Checked", TICKET, List.of(
                new SectorReport(grid(0, NATO, CLEAR), grid(0, EDC, CLEAR)),
                new SectorReport(grid(1, NATO, CLEAR), grid(1, EDC, lastSide))));
    }

    private void preview(Status lastSide) {
        Request request = draft.begin(PREVIEW, NONE);
        assertEquals("Checked", draft.finish(request, report(lastSide)));
    }

    @Test void detachedOrderTracksTheSelectedSectorAcrossEdits() {
        draft.move(1);
        assertEquals(1, draft.selected());
        assertEquals("Checkpoint", draft.sector().name());
        draft.edit(NAME, "Gate", NATO);
        draft.add();
        assertEquals(2, draft.selected());
        assertEquals(new Point(32, 64, 0), draft.sector().center());
        assertFalse(draft.valid());
        draft.remove();
        assertEquals("Gate", draft.sector().name());
        assertEquals("Checkpoint", source.sectors().getFirst().name());
        assertEquals("Village", draft.plan().sectors().getFirst().name());
    }

    @Test void emptyAndFullRoutesStayNavigable() {
        draft.remove();
        draft.remove();
        assertEquals(-1, draft.selected());
        assertFalse(draft.valid());
        draft.add();
        assertEquals(new Point(16, 64, 0), draft.sector().center());
        for (int n = 0; n < 15; n++) draft.add();
        assertEquals(BattlefieldPlan.MAX_SECTORS, draft.size());
        draft.move(1);
        assertEquals(11, draft.selected());
    }

    @Test void incompleteCoordinatesBlockNavigationAndCannotSubmitOldGeometry() {
        preview(CLEAR);
        draft.edit(X, "-", NATO);
        draft.edit(Z, "2", NATO);
        draft.select(1);
        assertEquals(0, draft.selected());
        assertEquals("-", draft.value(X, NATO));
        assertEquals("2", draft.value(Z, NATO));
        assertFalse(draft.valid());
        assertTrue(draft.preview().isEmpty());
        assertSame(source, draft.plan());
        assertThrows(IllegalStateException.class, () -> draft.begin(SAVE, NONE));
        draft.edit(X, "-1", NATO);
        assertEquals(new Point(-1, 64, 2), draft.sector().center());
        draft.edit(Y, "2147483648", NATO);
        assertFalse(draft.editable());
        draft.resetInputs();
        assertEquals("64", draft.value(Y, NATO));
        assertTrue(draft.valid());
    }

    @Test void invertedBoundsCanBeCorrectedAcrossBothCorners() {
        draft.edit(MIN_X, "70", NATO);
        assertFalse(draft.inputError().isEmpty());
        assertSame(source, draft.plan());
        draft.edit(MAX_X, "90", NATO);
        assertEquals(70, draft.plan().bounds().min().x());
        assertTrue(draft.editable());
        assertEquals("center", draft.issues().getFirst().field());
        draft.edit(MIN_X, "-32", NATO);
        assertEquals(90, draft.plan().bounds().max().x());
        assertTrue(draft.valid());
    }

    @Test void radiusFacingAndTeamFieldsPreserveIndependentDeployments() {
        draft.edit(PLAN, "New route", NATO);
        draft.edit(RADIUS, "11", NATO);
        assertEquals("radius", draft.issues().getFirst().field());
        draft.edit(RADIUS, "5", NATO);
        draft.rotate();
        draft.edit(GAP, "3", EDC);
        draft.edit(UP, "1", EDC);
        draft.edit(RIGHT, "-4", EDC);
        draft.edit(ROWS, "2", EDC);
        draft.edit(COLUMNS, "2", EDC);
        assertEquals("EDC", draft.issues().getFirst().field());
        draft.edit(COLUMNS, "3", EDC);
        assertEquals("New route", draft.plan().name());
        assertEquals(Facing.SOUTH, draft.sector().facing());
        assertEquals(new Deployment(3, -4, 1, 3, 2), draft.sector().edc());
        assertEquals(Deployment.DEFAULT, draft.sector().nato());
        assertEquals(6, draft.plan().grid(0, EDC).size());
        assertEquals(new Point(4, 65, 8), draft.plan().grid(0, EDC).get(1));
    }

    @Test void offlineGatewayDeniesEveryActionEvenOnValidPlans() {
        draft.refresh(EditorGateway.OFFLINE.access());
        for (Action action : Action.values()) {
            assertFalse(draft.blocked(action, Optional.of(PRESET)).isBlank());
            assertThrows(IllegalStateException.class, () -> draft.begin(action, Optional.of(PRESET)));
        }
    }

    @Test void blockedAndUnknownSectorsRemainDistinctAndBothPreventApply() {
        for (Status status : List.of(BLOCKED, UNKNOWN)) {
            preview(status);
            Grid grid = draft.preview().orElseThrow().reports().getLast().edc();
            assertEquals(status, grid.capacity());
            assertEquals(35L, grid.count(status));
            assertTrue(draft.blocked(APPLY, NONE).contains("2"));
            assertThrows(IllegalStateException.class, () -> draft.begin(APPLY, NONE));
        }
    }

    @Test void previewIsBoundToExactGridsAndConsumedOnce() {
        preview(CLEAR);
        draft.select(1);
        assertEquals("", draft.blocked(APPLY, NONE));
        Request apply = draft.begin(APPLY, NONE);
        assertEquals(Optional.of(TICKET), apply.reference());
        assertEquals(source, apply.plan());
        assertEquals(5, apply.revision());
        assertThrows(IllegalStateException.class, () -> draft.begin(APPLY, NONE));
        assertEquals("Rejected", draft.finish(apply, new Notice("Rejected")));
        assertFalse(draft.blocked(APPLY, NONE).isEmpty());
        preview(CLEAR);
        draft.edit(RIGHT, "1", NATO);
        assertTrue(draft.preview().isEmpty());
        draft.finish(draft.begin(PREVIEW, NONE), report(CLEAR));
        assertTrue(draft.preview().isEmpty());
    }

    @Test void revisionChangeAndDetachedCompletionsCannotAuthorizeApply() {
        Request first = draft.begin(PREVIEW, NONE);
        draft.refresh(access(6));
        draft.finish(first, report(CLEAR));
        assertTrue(draft.preview().isEmpty());
        Request old = draft.begin(PREVIEW, NONE);
        draft.detach();
        Request current = draft.begin(PREVIEW, NONE);
        assertEquals(old, current);
        draft.finish(old, report(CLEAR));
        assertTrue(draft.busy());
        assertTrue(draft.preview().isEmpty());
        draft.finish(current, report(CLEAR));
        assertTrue(draft.preview().isPresent());
        draft.refresh(access(7));
        assertTrue(draft.preview().isEmpty());
    }

    @Test void presetLoadRequiresKnownIdAndReplacesOnlyWithAValidDetachedPlan() {
        assertThrows(IllegalStateException.class, () -> draft.begin(LOAD, Optional.of(TICKET)));
        Request save = draft.begin(SAVE, NONE);
        assertTrue(save.reference().isEmpty());
        draft.finish(save, new Notice("Saved"));
        draft.select(1);
        draft.finish(draft.begin(LOAD, Optional.of(PRESET)), new Loaded("Invalid", source.remove(0).remove(0)));
        assertSame(source, draft.plan());
        BattlefieldPlan replacement = source.remove(1);
        Request load = draft.begin(LOAD, Optional.of(PRESET));
        assertEquals(Optional.of(PRESET), load.reference());
        draft.finish(load, new Loaded("Loaded", replacement));
        assertEquals(replacement, draft.plan());
        assertEquals(0, draft.selected());
        assertFalse(draft.blocked(APPLY, NONE).isEmpty());
    }
}
