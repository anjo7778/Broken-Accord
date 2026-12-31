package org.brokenaccord.client.ui;

import java.lang.ref.WeakReference;
import java.util.function.Consumer;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Reply;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.View;

/**
 * Latest server view, shared by the HUD and every screen. Render thread only.
 * Keeps one read in flight, at most four a second, and forgets everything when the character changes.
 */
final class BattleFeed {
    private BattleFeed() {}

    private static final long GAP_MILLIS = 250;
    private static final long EXPIRY_MILLIS = 10_000;

    private static BattleGateway gateway = BattleGateway.LIVE;
    private static View view = BattleMenu.unavailable("Choose a single-player world first.").view();
    private static WeakReference<Object> owner = new WeakReference<>(null);
    private static boolean wanted;
    private static boolean reading;
    private static long started;
    /** Identifies the newest request, so an older completion can never overwrite a newer view. */
    private static int token;
    private static int version;

    static void connect(BattleGateway replacement) {
        gateway = replacement;
        token++;
        reading = false;
        wanted = true;
    }

    static View view() { return view; }
    static int version() { return version; }
    static boolean pending() { return gateway.pending(); }
    /** True until the most recently requested read has arrived. */
    static boolean busy() { return wanted || reading; }

    static void request() {
        wanted = true;
        tick();
    }

    static void tick() {
        Object player = Minecraft.getInstance().player;
        if (owner.get() != player) {
            owner = new WeakReference<>(player);
            token++;
            reading = false;
            wanted = player != null;
            apply(BattleMenu.unavailable(player == null
                    ? "Choose a single-player world first." : "Reading the battle.").view());
        }
        if (player == null) {
            wanted = false;
            return;
        }
        long now = Util.getMillis();
        if (reading && now - started > EXPIRY_MILLIS) {
            token++;
            reading = false;
            apply(BattleMenu.unavailable("The battle did not respond. Refresh to try again.").view());
        }
        if (!wanted || reading || gateway.pending() || now - started < GAP_MILLIS) return;

        wanted = false;
        reading = true;
        started = now;
        int mine = ++token;
        gateway.read().thenAccept(reply -> {
            if (mine != token) return;
            reading = false;
            if (reply.view() != null) apply(reply.view());
        });
    }

    /** Submits exactly the preview the player was shown. The reply becomes the current view. */
    static void submit(View preview, Action action, Settings settings, Consumer<Reply> done) {
        int mine = ++token;
        Object player = Minecraft.getInstance().player;
        reading = false;
        wanted = false;
        gateway.submit(preview, action, settings).thenAccept(reply -> {
            if (mine == token && player == Minecraft.getInstance().player && reply.view() != null) {
                apply(reply.view());
                // An error reply carries no preview. Fetch one before the player can retry.
                if (!reply.view().ready()) wanted = true;
            }
            done.accept(reply);
        });
    }

    private static void apply(View next) {
        view = next;
        version++;
    }
}
