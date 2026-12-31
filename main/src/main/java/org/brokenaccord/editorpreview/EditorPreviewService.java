package org.brokenaccord.editorpreview;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Result;
import org.brokenaccord.battlefield.SpawnPreview.Sample;
import org.brokenaccord.battlefield.SpawnPreview.Status;

/**
 * One instance per private editor session. Main supplies authoritative state and
 * loaded terrain on the server thread. Confirmation only returns a setup plan.
 */
public final class EditorPreviewService {
    public record Roster(int natoBots, int edcBots, Optional<Team> player) {
        public Roster {
            int cap = org.brokenaccord.DeploymentLayout.MAX_BOTS_PER_SIDE;
            if (natoBots < 1 || natoBots > cap || edcBots < 1 || edcBots > cap)
                throw new IllegalArgumentException("Choose 1 to " + cap + " bots per side.");
            Objects.requireNonNull(player);
        }

        public boolean reserves(Team team) {
            return player.filter(team::equals).isPresent();
        }
    }

    /** Rebuild from the current server session for every call. Actor is the actual sender. */
    public record Context(UUID session, UUID actor, long revision, String dimension, Bounds world,
                          Roster roster, boolean canEdit, boolean roundActive) {
        public Context {
            Objects.requireNonNull(session);
            Objects.requireNonNull(actor);
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(world);
            Objects.requireNonNull(roster);
        }
    }

    /** Assign a nonnegative sequence once at submission, before any asynchronous work. */
    public record Submission(long sequence, long revision, BattlefieldPlan plan) {}

    /** Server observation number increases per fresh sampling pass, independently of submissions. */
    public record Terrain(long generation, Map<Point, Sample> samples) {
        public Terrain {
            samples = Map.copyOf(samples);
        }
    }

    public record SectorReport(Result nato, Result edc) {
        boolean clear(Roster roster) {
            return nato.capacity(roster.natoBots(), roster.reserves(Team.NATO)) == Status.CLEAR
                    && edc.capacity(roster.edcBots(), roster.reserves(Team.EDC)) == Status.CLEAR;
        }
    }

    public sealed interface Reply permits Rejected, Preview, Confirmed {}
    public record Rejected(String message) implements Reply {}
    public record Confirmed(BattlefieldPlan plan) implements Reply {}
    public record Preview(UUID ticket, Roster roster, List<SectorReport> reports) implements Reply {
        public Preview {
            reports = List.copyOf(reports);
        }

        public boolean clear() {
            return reports.stream().allMatch(report -> report.clear(roster));
        }
    }

    private record Inspection(List<SectorReport> reports, Map<Point, Sample> observations) {}
    private record Pending(UUID ticket, Context context, BattlefieldPlan plan, Map<Point, Sample> observations) {}

    private final UUID session;
    private final UUID owner;
    private long lastSubmission = -1;
    private long lastObservation = -1;
    private Pending pending;
    private boolean closed;

    public EditorPreviewService(UUID session, UUID owner) {
        this.session = Objects.requireNonNull(session);
        this.owner = Objects.requireNonNull(owner);
    }

    /** Revoke on edits, permission changes, preset loads or other external invalidations. */
    public synchronized void invalidate() {
        pending = null;
    }

    /** Terminal, including for queued submissions that arrive after disconnect. */
    public synchronized void close() {
        closed = true;
        invalidate();
    }

    public synchronized Reply preview(Context live, Submission request, Terrain terrain) {
        Rejected rejected = begin(live, request);
        if (rejected != null) return rejected;
        pending = null;
        rejected = validate(live, request, terrain);
        if (rejected != null) return rejected;

        Inspection inspection = inspect(live, request.plan(), terrain);
        var preview = new Preview(UUID.randomUUID(), live.roster(), inspection.reports());
        // Even a diagnostic preview needs a reference for display. Only a clear one can be used.
        if (preview.clear())
            pending = new Pending(preview.ticket(), live, request.plan(), inspection.observations());
        return preview;
    }

    /** A matching ticket is spent before validation, including on failed rechecks. */
    public synchronized Reply confirm(Context live, Submission request, UUID ticket, Terrain terrain) {
        Rejected rejected = begin(live, request);
        if (rejected != null) return rejected;
        Pending prior = pending;
        if (prior == null || !prior.ticket().equals(ticket))
            return new Rejected("Request a fresh preview before applying.");
        pending = null;
        rejected = validate(live, request, terrain);
        if (rejected != null) return rejected;
        if (!prior.plan().equals(request.plan()))
            return new Rejected("Setup changed. Preview the plan again.");

        Inspection fresh = inspect(live, prior.plan(), terrain);
        if (!prior.observations().equals(fresh.observations())
                || !fresh.reports().stream().allMatch(report -> report.clear(live.roster())))
            return new Rejected("Deployment terrain changed. Preview the plan again.");
        return new Confirmed(prior.plan());
    }

    private Rejected begin(Context live, Submission request) {
        if (closed || live == null || !session.equals(live.session()) || !owner.equals(live.actor()))
            return new Rejected("Open the editor as the current session owner.");
        // A live change revokes consent even when the triggering submission is stale.
        if (pending != null && !pending.context().equals(live)) pending = null;
        if (request == null || request.sequence() <= lastSubmission)
            return new Rejected("This editor request is stale or already handled.");
        lastSubmission = request.sequence();
        return null;
    }

    private Rejected validate(Context live, Submission request, Terrain terrain) {
        if (!live.canEdit() || live.roundActive())
            return new Rejected("Editing requires permission and an idle round.");
        if (request.revision() != live.revision())
            return new Rejected("Server state changed. Review the current setup.");
        if (request.plan() == null) return new Rejected("Supply a complete plan.");
        try {
            request.plan().requireFits(live.dimension(), live.world());
        } catch (IllegalArgumentException invalid) {
            return new Rejected(invalid.getMessage());
        }
        if (terrain == null || terrain.generation() <= lastObservation)
            return new Rejected("Fresh deployment observations are required.");
        lastObservation = terrain.generation();
        return null;
    }

    private static Inspection inspect(Context live, BattlefieldPlan plan, Terrain terrain) {
        var reports = new ArrayList<SectorReport>();
        var observations = new HashMap<Point, Sample>();
        for (int i = 0; i < plan.sectors().size(); i++) {
            var nato = new SpawnPreview(plan, live.dimension(), live.world(), i, Team.NATO);
            var edc = new SpawnPreview(plan, live.dimension(), live.world(), i, Team.EDC);
            reports.add(new SectorReport(inspectGrid(nato, terrain, observations),
                    inspectGrid(edc, terrain, observations)));
        }
        return new Inspection(List.copyOf(reports), Map.copyOf(observations));
    }

    private static Result inspectGrid(SpawnPreview grid, Terrain terrain, Map<Point, Sample> observations) {
        // Bind even alternative heights and spare slots. Missing points remain unknown.
        for (var column : grid.columns()) {
            for (Point feet : column) {
                Sample sample = terrain.samples().get(feet);
                if (sample != null) observations.put(feet, sample);
            }
        }
        return grid.inspect(terrain.samples());
    }
}
