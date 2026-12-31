package org.brokenaccord.client.editor;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.SpawnPreview;
import org.brokenaccord.battlefield.SpawnPreview.Status;

/**
 * Main supplies one gateway per editor session. Read the cached access snapshot
 * on the client thread. Never wait for the server here. Change revision when
 * the session, roster, terrain, permissions or accepted plan changes.
 */
public interface EditorGateway {
    enum Action { PREVIEW, APPLY, SAVE, LOAD }

    record Preset(UUID id, String name) {
        public Preset {
            Objects.requireNonNull(id);
            Objects.requireNonNull(name);
        }
    }

    record Access(long revision, Set<Action> allowed, List<Preset> presets, String reason) {
        public Access {
            allowed = Set.copyOf(allowed);
            presets = List.copyOf(presets);
            Objects.requireNonNull(reason);
        }
    }

    /** Reference is a preview ticket for APPLY, a preset ID for LOAD, otherwise empty. */
    record Request(Action action, long revision, BattlefieldPlan plan, Optional<UUID> reference) {}

    sealed interface Reply permits Notice, Loaded, Preview {
        String message();
    }

    /** Use for any rejection, and for successful saves and applications. */
    record Notice(String message) implements Reply {}
    record Loaded(String message, BattlefieldPlan plan) implements Reply {}

    /** A server snapshot for one side, including its actual roster requirement. */
    record Grid(SpawnPreview.Result result, int bots, boolean player) {
        public Grid {
            Objects.requireNonNull(result);
            if (bots < 1 || bots > org.brokenaccord.BattleMenu.MAX_BOTS_PER_SIDE) throw new IllegalArgumentException("Invalid roster size.");
        }

        Status capacity() { return result.capacity(bots, player); }

        long count(Status status) {
            return result.columns().stream().filter(c -> c.status() == status).count();
        }
    }

    record SectorReport(Grid nato, Grid edc) {
        public SectorReport {
            Objects.requireNonNull(nato);
            Objects.requireNonNull(edc);
        }

        boolean clear() { return nato.capacity() == Status.CLEAR && edc.capacity() == Status.CLEAR; }
    }

    /** Exactly one report per sector in capture order. Tickets confer no client authority. */
    record Preview(String message, UUID ticket, List<SectorReport> reports) implements Reply {
        public Preview {
            Objects.requireNonNull(ticket);
            reports = List.copyOf(reports);
        }
    }

    Access access();

    /** Recheck the owner, revision, plan, reference and live conditions on the server. */
    CompletionStage<Reply> submit(Request request);

    EditorGateway OFFLINE = new EditorGateway() {
        private final Access offline = new Access(0, Set.of(), List.of(),
                "Draft only. Server preview, apply and presets unavailable.");

        @Override public Access access() { return offline; }

        @Override public CompletionStage<Reply> submit(Request request) {
            throw new IllegalStateException(offline.reason());
        }
    };
}
