package org.brokenaccord.editorgateway;

import java.io.IOException;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Team;
import org.brokenaccord.battlefield.PresetStore;
import org.brokenaccord.client.editor.EditorGateway;
import org.brokenaccord.editorpreview.EditorPreviewService;
import org.brokenaccord.editorpreview.EditorPreviewService.Context;
import org.brokenaccord.editorpreview.EditorPreviewService.Submission;
import org.brokenaccord.editorpreview.EditorPreviewService.Terrain;
import org.brokenaccord.presetcatalog.PresetCatalog;

/**
 * One private opening. Construct, refreshAccess and close on the integrated server thread.
 * The screen reads access without a round trip and already marshals completions to the client.
 * Both executors must enqueue without waiting. Only the I/O executor touches the private store.
 */
public final class EditorSessionGateway implements EditorGateway, AutoCloseable {
    /** Rebuild from the actual sender and server state. Return null for a lost session. */
    public record Session(Context context, Set<Action> allowed) {
        public Session {
            Objects.requireNonNull(context);
            var actions = EnumSet.noneOf(Action.class);
            if (context.canEdit() && !context.roundActive()) actions.addAll(allowed);
            actions.remove(Action.APPLY);
            allowed = Set.copyOf(actions);
        }
    }

    private record Pending(long sequence, CompletableFuture<Reply> result) {}
    private record Page(List<Preset> presets, Optional<UUID> next) {}
    private record DiskResult(Reply reply, Page page) {}

    private static final Page EMPTY = new Page(List.of(), Optional.empty());
    private static final Notice CHANGED = new Notice("Server state changed. Review the current setup.");
    private static final Notice UNAVAILABLE = new Notice("Editor request unavailable. Try again.");
    private static final Notice CLOSED = new Notice("Editor session ended. Reopen the editor.");

    private final UUID session;
    private final UUID owner;
    private final Supplier<Session> authority;
    private final BiFunction<Context, BattlefieldPlan, Terrain> sample;
    private final EditorPreviewService previews;
    private final PresetStore store;
    private final PresetCatalog catalog;
    private final Executor server;
    private final Executor io;
    private final Executor deadline;

    // Only admission, retirement and snapshot publication share this lock. Never run
    // callbacks, sample, access storage, dispatch tasks or complete futures under it.
    private final Object lock = new Object();
    private volatile Access access = OFFLINE.access();
    private volatile Pending pending;
    private long sequence;
    private boolean closed;
    private Session live;
    private Page page = EMPTY;

    public EditorSessionGateway(UUID session, UUID owner, Supplier<Session> authority,
                                BiFunction<Context, BattlefieldPlan, Terrain> sample,
                                PresetStore store, Executor server, Executor io) {
        this(session, owner, authority, sample, store, server, io,
                CompletableFuture.delayedExecutor(15, TimeUnit.SECONDS));
    }

    EditorSessionGateway(UUID session, UUID owner, Supplier<Session> authority,
                         BiFunction<Context, BattlefieldPlan, Terrain> sample,
                         PresetStore store, Executor server, Executor io, Executor deadline) {
        this.session = Objects.requireNonNull(session);
        this.owner = Objects.requireNonNull(owner);
        this.authority = Objects.requireNonNull(authority);
        this.sample = Objects.requireNonNull(sample);
        this.store = Objects.requireNonNull(store);
        this.catalog = new PresetCatalog(store);
        this.server = Objects.requireNonNull(server);
        this.io = Objects.requireNonNull(io);
        this.deadline = Objects.requireNonNull(deadline);
        this.previews = new EditorPreviewService(session, owner);
        refreshAccess();
    }

    @Override public Access access() { return access; }

    /** Call when authoritative state changes, including terrain changes. Advance revision first. */
    public void refreshAccess() {
        if (closed) return;
        Session current;
        try {
            current = authority.get();
        } catch (RuntimeException unavailable) {
            close();
            return;
        }
        if (closed || (live != null && live.equals(current))) return;
        if (current == null || !session.equals(current.context().session())
                || !owner.equals(current.context().actor())
                || (live != null && current.context().revision() <= live.context().revision())) {
            close();
            return;
        }
        previews.invalidate();
        live = current;
        if (!live.allowed().contains(Action.LOAD)) page = EMPTY;
        replaceAccess(snapshot(), CHANGED);
    }

    private Access snapshot() {
        String reason = live.allowed().isEmpty() ? "Editing requires permission and an idle round."
                : "Unavailable for this session. Apply is disabled.";
        return new Access(live.context().revision(), live.allowed(), page.presets(), reason);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        previews.close();
        page = EMPTY;
        replaceAccess(new Access(access.revision(), Set.of(), List.of(), CLOSED.message()), CLOSED);
    }

    private void replaceAccess(Access next, Notice reason) {
        Pending old;
        synchronized (lock) {
            access = next;
            old = pending;
            pending = null;
        }
        if (old != null) old.result().complete(reason);
    }

    /** Refresh the first picker page on opening, or advance using only the server-held cursor. */
    public CompletionStage<Reply> refreshPresets(boolean advance) {
        return begin(Action.LOAD, access.revision(), job -> {
            if (advance && page.next().isEmpty()) {
                finish(job, new Notice("No more preset pages."), null);
                return;
            }
            Optional<UUID> cursor = advance ? page.next() : Optional.empty();
            disk(job, () -> list(cursor, "Presets refreshed.", "Preset picker unavailable."));
        });
    }

    @Override public CompletionStage<Reply> submit(Request request) {
        if (request != null && request.action() == Action.APPLY)
            return CompletableFuture.completedStage(new Notice("Apply is disabled."));
        if (request == null || request.action() == null || request.reference() == null
                || request.plan() == null || (request.action() == Action.LOAD) != request.reference().isPresent())
            return CompletableFuture.completedStage(new Notice("Invalid editor request."));
        return begin(request.action(), request.revision(), job -> handle(job, request));
    }

    private CompletionStage<Reply> begin(Action action, long revision, Consumer<Pending> work) {
        Pending job;
        synchronized (lock) {
            if (revision != access.revision()) return CompletableFuture.completedStage(CHANGED);
            if (!access.allowed().contains(action))
                return CompletableFuture.completedStage(new Notice(access.reason()));
            if (pending != null)
                return CompletableFuture.completedStage(new Notice("Wait for the current request."));
            pending = job = new Pending(++sequence, new CompletableFuture<>());
        }
        // Detach the server, sampler and screen from the timer as soon as this job retires.
        var alarm = new CompletableFuture<Void>();
        alarm.thenRun(() -> finish(job, new Notice("Editor request timed out. Refresh before retrying."), null));
        job.result().whenComplete((reply, failure) -> alarm.cancel(false));
        try {
            deadline.execute(() -> alarm.complete(null));
        } catch (RuntimeException rejected) {
            finish(job, UNAVAILABLE, null);
        }
        onServer(job, () -> work.accept(job));
        return job.result().minimalCompletionStage();
    }

    private void dispatch(Pending job, Executor executor, Runnable task) {
        if (pending != job) return;
        try {
            executor.execute(() -> {
                if (pending != job) return;
                try {
                    task.run();
                } catch (RuntimeException failure) {
                    finish(job, UNAVAILABLE, null);
                }
            });
        } catch (RuntimeException rejected) {
            finish(job, UNAVAILABLE, null);
        }
    }

    private void onServer(Pending job, Runnable task) {
        dispatch(job, server, () -> {
            // Any change, even a permission-only change, retires the old request.
            refreshAccess();
            if (pending == job) task.run();
        });
    }

    private void handle(Pending job, Request request) {
        try {
            if (request.action() == Action.PREVIEW)
                request.plan().requireFits(live.context().dimension(), live.context().world());
            if (request.action() == Action.SAVE) request.plan().requireValid();
        } catch (IllegalArgumentException invalid) {
            finish(job, new Notice(invalid.getMessage()), null);
            return;
        }
        switch (request.action()) {
            case PREVIEW -> preview(job, request);
            case SAVE -> {
                boolean canList = live.allowed().contains(Action.LOAD);
                disk(job, () -> save(request.plan(), canList));
            }
            case LOAD -> {
                UUID id = request.reference().orElseThrow();
                if (page.presets().stream().noneMatch(row -> row.id().equals(id))) {
                    finish(job, new Notice("Select a preset from the current page."), null);
                    return;
                }
                disk(job, () -> load(id));
            }
            case APPLY -> finish(job, new Notice("Apply is disabled."), null);
        }
    }

    private void preview(Pending job, Request request) {
        Context context = live.context();
        Terrain terrain = sample.apply(context, request.plan());
        refreshAccess();
        if (pending != job) return;
        var submission = new Submission(job.sequence(), request.revision(), request.plan());
        var reply = previews.preview(context, submission, terrain);
        // This version only displays reports. Do not retain any consent, even for a clear grid.
        previews.invalidate();
        if (reply instanceof EditorPreviewService.Preview p) {
            var roster = p.roster();
            var reports = p.reports().stream().map(r -> new SectorReport(
                    new Grid(r.nato(), roster.natoBots(), roster.reserves(Team.NATO)),
                    new Grid(r.edc(), roster.edcBots(), roster.reserves(Team.EDC)))).toList();
            String message = p.clear() ? "All sectors have capacity. Apply is disabled."
                    : "Check blocked or unknown deployment columns.";
            finish(job, new Preview(message, p.ticket(), reports), null);
        } else if (reply instanceof EditorPreviewService.Rejected rejected) {
            finish(job, new Notice(rejected.message()), null);
        } else {
            finish(job, UNAVAILABLE, null);
        }
    }

    private void disk(Pending job, Supplier<DiskResult> operation) {
        dispatch(job, io, () -> {
            DiskResult result = operation.get();
            onServer(job, () -> finish(job, result.reply(), result.page()));
        });
    }

    private DiskResult save(BattlefieldPlan plan, boolean canList) {
        UUID id;
        try {
            id = store.save(plan);
        } catch (IOException | RuntimeException failure) {
            return new DiskResult(new Notice("Could not save the preset."), null);
        }
        if (!canList) return new DiskResult(new Notice("Preset saved."), null);
        // Select the page containing the new UUID even when the first page is full.
        try {
            List<UUID> ids = store.ids();
            int index = ids.indexOf(id);
            if (index < 0) return new DiskResult(new Notice("Preset saved but no longer available."), EMPTY);
            int start = index - index % PresetCatalog.PAGE_SIZE;
            return list(start == 0 ? Optional.empty() : Optional.of(ids.get(start - 1)),
                    "Preset saved.", "Preset saved. Picker unavailable.");
        } catch (IOException | RuntimeException failure) {
            return new DiskResult(new Notice("Preset saved. Picker unavailable."), EMPTY);
        }
    }

    private DiskResult load(UUID id) {
        try {
            return new DiskResult(new Loaded("Preset loaded as a draft.", catalog.load(id)), null);
        } catch (IOException | RuntimeException failure) {
            return list(Optional.empty(), "Could not load the preset. Draft unchanged.",
                    "Could not load the preset. Picker unavailable.");
        }
    }

    private DiskResult list(Optional<UUID> cursor, String message, String unavailable) {
        try {
            var listing = cursor.isPresent() ? catalog.listAfter(cursor.get()) : catalog.list();
            var rows = listing.presets().stream().map(p -> new Preset(p.id(), p.displayName())).toList();
            if (listing.unreadable() > 0) message += " Unreadable presets skipped: " + listing.unreadable() + ".";
            return new DiskResult(new Notice(message), new Page(rows, listing.nextAfter()));
        } catch (IOException | RuntimeException failure) {
            return new DiskResult(new Notice(unavailable), EMPTY);
        }
    }

    private void finish(Pending job, Reply reply, Page replacement) {
        synchronized (lock) {
            if (pending != job) return;
            if (replacement != null) {
                page = replacement;
                access = snapshot();
            }
            pending = null;
        }
        job.result().complete(reply);
    }
}
