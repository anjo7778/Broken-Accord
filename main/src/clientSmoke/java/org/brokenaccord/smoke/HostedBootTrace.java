package org.brokenaccord.smoke;

import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Bounded startup diagnostics for the isolated development client. No game actions. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class HostedBootTrace {
    private static final AtomicBoolean firstTick = new AtomicBoolean();
    private static volatile boolean atTitle;
    private static volatile String state = "no-frame";
    private static int changes;

    private HostedBootTrace() {}

    private static boolean enabled() {
        return Boolean.getBoolean("brokenaccord.clientSmoke")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"));
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        if (!enabled()) return;
        System.out.println("BA_CLIENT BOOT setup");
        NeoForge.EVENT_BUS.addListener(HostedBootTrace::frame);
        NeoForge.EVENT_BUS.addListener(HostedBootTrace::tick);
        Thread observer = new Thread(HostedBootTrace::watch, "BA smoke startup observer");
        observer.setDaemon(true);
        observer.start();
    }

    @SubscribeEvent
    public static void loaded(FMLLoadCompleteEvent event) {
        if (enabled()) System.out.println("BA_CLIENT BOOT load_complete");
    }

    private static void tick(ClientTickEvent.Pre event) {
        if (!firstTick.get() && firstTick.compareAndSet(false, true))
            System.out.println("BA_CLIENT BOOT first_tick");
    }

    private static void frame(RenderFrameEvent.Pre event) {
        if (atTitle) return;
        Minecraft mc = Minecraft.getInstance();
        String screen = mc.screen == null ? "none" : mc.screen.getClass().getSimpleName();
        var overlay = mc.getOverlay();
        String next = screen + "/" + (overlay == null ? "none" : overlay.getClass().getSimpleName());
        if (!next.equals(state)) {
            state = next;
            if (++changes <= 16) System.out.println("BA_CLIENT BOOT frame=" + next);
        }
        if ("BattleTitleScreen".equals(screen) && overlay == null) {
            atTitle = true;
            System.out.println("BA_CLIENT BOOT title_visible");
        }
    }

    // Inspect this JVM's render thread only if startup stalls. No process arguments,
    // file names, paths, object values, messages or full thread dumps in evidence.
    private static void watch() {
        int seconds = 0;
        try {
            for (int delay : new int[]{45, 75, 120}) {
                Thread.sleep(delay * 1000L);
                seconds += delay;
                if (atTitle) return;
                System.out.println("BA_CLIENT BOOT waiting=" + seconds + " state=" + state + " tick=" + firstTick.get());
                for (var entry : Thread.getAllStackTraces().entrySet()) {
                    if (!"Render thread".equals(entry.getKey().getName())) continue;
                    var stack = entry.getValue();
                    for (int i = 0; i < Math.min(12, stack.length); i++) {
                        var frame = stack[i];
                        System.out.println("BA_CLIENT BOOT render=" + i + " " + frame.getClassName()
                                + "#" + frame.getMethodName() + ":" + frame.getLineNumber());
                    }
                    break;
                }
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }
}
