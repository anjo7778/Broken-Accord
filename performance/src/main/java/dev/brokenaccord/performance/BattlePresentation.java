package dev.brokenaccord.performance;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

/** Optional integrated-server handshake. Main retains authority over spawn, abort and orders. */
public final class BattlePresentation implements AutoCloseable {
    enum Stage { TERRAIN, DEPLOY, VIEW, LIVE, CLOSED }
    static volatile BattlePresentation active;
    final MinecraftServer owner;
    final int expected;
    final boolean staged, filterAudio;
    volatile boolean clientDrained;
    final long started = System.nanoTime();
    volatile Stage stage = Stage.TERRAIN;
    volatile int deployed;
    volatile boolean cancelled;
    volatile long readyAt;
    BlockPos objective;
    UUID first, second;
    int firstId, secondId;

    private BattlePresentation(MinecraftServer owner, int expected, boolean loading, boolean audio) {
        this.owner = owner;
        this.expected = expected;
        this.staged = loading;
        this.filterAudio = audio;
        stage = loading ? Stage.TERRAIN : Stage.LIVE;
    }

    private static void requireOwner(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
    }

    public static BattlePresentation begin(MinecraftServer server, int total) {
        return begin(server, total, true, true);
    }

    /** Control, audio-only, loading-only and combined use identical session ownership. */
    public static BattlePresentation begin(MinecraftServer server, int total, boolean loading, boolean audio) {
        requireOwner(server);
        if (!server.isSingleplayer() || server.isPublished() || total < 2 || total > 1024 || active != null)
            throw new IllegalStateException("Requires one private match");
        return active = new BattlePresentation(server, total, loading, audio);
    }

    /** Read-only receipt for one integrated trial. Polling it never reads a world or opens a session. */
    public static java.util.function.Supplier<String> observe(MinecraftServer server, int total,
                                                              boolean loading, boolean audio) {
        requireOwner(server);
        var match = active;
        if (match == null || match.owner != server || match.expected != total
                || match.staged != loading || match.filterAudio != audio)
            throw new IllegalStateException("Presentation session mismatch");
        return () -> match.clientDrained ? "DRAINED" : match.stage.name();
    }

    private void check(Stage expectedStage) {
        requireOwner(owner);
        if (active != this || stage != expectedStage) throw new IllegalStateException("Stale preparation");
    }

    public void terrainReady(BlockPos center) {
        check(Stage.TERRAIN);
        objective = center.immutable();
        stage = Stage.DEPLOY;
    }

    public void deployed(int count) {
        check(Stage.DEPLOY);
        if (count < deployed || count > expected) throw new IllegalArgumentException("Invalid roster count");
        deployed = count;
    }

    /** Pass one visible-area representative from each side after the entire deployment is safe. */
    public void waitForView(int a, UUID aUuid, int b, UUID bUuid) {
        check(Stage.DEPLOY);
        if (deployed != expected || a == b || aUuid == null || bUuid == null || aUuid.equals(bUuid))
            throw new IllegalStateException("Incomplete roster");
        firstId = a;
        secondId = b;
        first = aUuid;
        second = bUuid;
        stage = Stage.VIEW; // Publish immutable actor identities to the render thread.
    }

    public boolean abortRequested() {
        requireOwner(owner);
        return active != this || cancelled || owner.isPublished()
                || (stage != Stage.LIVE && System.nanoTime() - started > 90_000_000_000L);
    }

    /** One nonblocking attempt per tick, only after Main rechecks the current deployment. */
    public boolean release() {
        check(Stage.VIEW);
        long ack = readyAt;
        if (abortRequested() || ack == 0 || System.nanoTime() - ack > 500_000_000L) return false;
        stage = Stage.LIVE;
        return true;
    }

    public boolean live() { return stage == Stage.LIVE; }

    @Override public void close() {
        requireOwner(owner);
        stage = Stage.CLOSED;
        if (active == this) active = null;
    }
}
