package org.brokenaccord.client;

import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import org.brokenaccord.BattleMenu;
import org.brokenaccord.BattleMenu.*;

/** Render-thread entry point. Never block the client on the returned future. */
public final class BattleClient {
    private BattleClient() {}
    private static CompletableFuture<Reply> write;
    private static java.lang.ref.WeakReference<Object> character = new java.lang.ref.WeakReference<>(null);

    public static boolean pending() {
        return write != null && !write.isDone() && character.get() == Minecraft.getInstance().player;
    }

    public static CompletableFuture<Reply> read() { return submit(null, Action.READ, null); }

    public static CompletableFuture<Reply> submit(View preview, Action action, Settings settings) {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) throw new IllegalStateException("Open battle menus from the client thread");
        var server = mc.getSingleplayerServer();
        var player = mc.player;
        if (server == null || player == null || mc.level == null)
            return CompletableFuture.completedFuture(BattleMenu.unavailable("Choose a single-player world first."));
        if (action != Action.READ && pending())
            return CompletableFuture.completedFuture(new Reply(false, preview, "Your previous action is pending."));

        var id = player.getUUID();
        CompletableFuture<Reply> response = new CompletableFuture<>();
        if (action != Action.READ) {
            write = response;
            character = new java.lang.ref.WeakReference<>(player);
        }
        long deadline = System.nanoTime() + 10_000_000_000L;
        try {
            server.execute(() -> {
                if (response.isCancelled()) return;
                Reply reply;
                try {
                    reply = System.nanoTime() - deadline >= 0
                            ? BattleMenu.unavailable("The request expired. Refresh the preview.")
                            : BattleMenu.handle(server, id, preview, action, settings);
                } catch (RuntimeException error) {
                    com.mojang.logging.LogUtils.getLogger().error("Battle menu request failed", error);
                    reply = BattleMenu.unavailable("Battle request failed. Refresh the battle before retrying.");
                }
                Reply result = reply;
                mc.execute(() -> response.complete(mc.getSingleplayerServer() == server && mc.player == player
                        ? result : BattleMenu.unavailable("The world or character changed. Reopen the menu.")));
            });
        } catch (RuntimeException error) {
            response.complete(BattleMenu.unavailable("The world is closing."));
        }
        return response;
    }
}
