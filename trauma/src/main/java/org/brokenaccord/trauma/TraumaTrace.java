package org.brokenaccord.trauma;

import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;

/** Optional hosted smoke observation. One consumer on the render thread. Never holds world objects. */
public final class TraumaTrace {
    static final boolean ENABLED = "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
            && "true".equals(System.getenv("GITHUB_ACTIONS")) && "true".equals(System.getenv("BA_TRAUMA_TRACE"));
    private static final Logger LOG = LogUtils.getLogger();
    private static final ArrayDeque<String> messages = new ArrayDeque<>();
    private static int lost;

    private TraumaTrace() {}

    static synchronized void mark(String message) {
        if (!ENABLED) return;
        String line = "BA_TRAUMA " + message + " nanos=" + System.nanoTime();
        if (messages.size() == 512) {
            messages.removeFirst();
            lost++;
        }
        messages.addLast(line);
        LOG.info("{}", line);
    }

    public static synchronized List<String> drain() {
        if (!ENABLED) throw new IllegalStateException("Expected hosted BA_TRAUMA_TRACE=true");
        var batch = new ArrayList<String>(messages.size() + 1);
        if (lost > 0) batch.add("BA_TRAUMA OVERFLOW lost=" + lost);
        lost = 0;
        batch.addAll(messages);
        messages.clear();
        return List.copyOf(batch);
    }
}
