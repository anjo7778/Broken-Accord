package org.brokenaccord.client.ui;

import java.util.concurrent.CompletableFuture;
import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Reply;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.View;
import org.brokenaccord.client.BattleClient;

/** The only calls the screens make. Futures must complete on the render thread. */
public interface BattleGateway {
    boolean pending();
    CompletableFuture<Reply> read();
    CompletableFuture<Reply> submit(View preview, Action action, Settings settings);

    BattleGateway LIVE = new BattleGateway() {
        @Override public boolean pending() { return BattleClient.pending(); }
        @Override public CompletableFuture<Reply> read() { return BattleClient.read(); }
        @Override public CompletableFuture<Reply> submit(View preview, Action action, Settings settings) {
            return BattleClient.submit(preview, action, settings);
        }
    };
}
