package org.brokenaccord.smoke.map;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.Bounds;
import org.brokenaccord.battlefield.BattlefieldPlan.Facing;
import org.brokenaccord.battlefield.BattlefieldPlan.Point;
import org.brokenaccord.battlefield.BattlefieldPlan.Sector;
import org.brokenaccord.client.mapview.MapLayout;
import org.brokenaccord.client.mapview.MapState;
import org.brokenaccord.client.mapview.TacticalMapPanel;
import org.brokenaccord.client.ui.BattleTitleScreen;
import org.brokenaccord.tacmap.LocalPlayer;
import org.brokenaccord.tacmap.MapArea;
import org.brokenaccord.tacmap.Regroup;
import org.brokenaccord.tacmap.SectorCues;
import org.brokenaccord.tacmap.TacticalMap;

/** Compiled only for the opt-in, standalone Actions preview. No battle gateway or level input. */
@EventBusSubscriber(modid = "brokenaccord", value = Dist.CLIENT)
public final class HostedMapPreview {
    private static final String PREFIX = "BA_MAP ";
    private static final long START = Util.getMillis();
    private static Path frames;
    private static List<Sample> samples;
    private static Preview screen;
    private static int index;
    private static boolean stopped;

    private HostedMapPreview() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (stopped || !Boolean.getBoolean("brokenaccord.mapPreview")
                || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            require(Util.getMillis() - START < 120_000, "timeout");
            if (mc.getOverlay() != null) return;
            if (screen == null) {
                if (!(mc.screen instanceof BattleTitleScreen)) return;
                Path home = mc.gameDirectory.toPath().toRealPath();
                require(home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                        && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                        && home.getFileName().toString().startsWith("ba-client-map-")
                        && !Boolean.getBoolean("brokenaccord.clientSmoke"), "isolation");
                frames = Files.createDirectory(home.resolve("frames"));
                samples = buildSamples();
                show(mc);
                return;
            }
            require(mc.screen == screen, "screen");
            if (screen.renders < 2) return;
            Sample sample = samples.get(index);
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                require(image.getWidth() == 1280 && image.getHeight() == 960, "framebuffer");
                image.writeToFile(frames.resolve(sample.id + ".png"));
            }
            System.out.println(PREFIX + "FRAME id=" + sample.id + " gui=" + screen.width + "x" + screen.height
                    + " scale=" + sample.scale + " sector=" + sample.state.currentSector()
                    + " regroup=" + sample.state.regrouping() + " clipped=" + sample.clipped
                    + " cue=" + sample.state.cue().map(f -> f.scale() + "/" + f.opacity()).orElse("none"));
            if (++index < samples.size()) {
                show(mc);
                return;
            }
            System.out.println(PREFIX + "CAPTURE synthetic=true frames=" + index + " review=pending");
        } catch (Exception | LinkageError failure) {
            System.out.println(PREFIX + "FAIL index=" + index + " type=" + failure.getClass().getSimpleName()
                    + " line=" + failure.getStackTrace()[0].getLineNumber()
                    + (failure instanceof CheckFailure ? " check=" + failure.getMessage() : ""));
        }
        stopped = true;
        mc.stop();
    }

    private static void show(Minecraft mc) {
        Sample sample = samples.get(index);
        var window = mc.getWindow();
        require(!window.isFullscreen() && window.getWidth() == 1280 && window.getHeight() == 960
                && window.calculateScale(sample.scale, false) == sample.scale, "window");
        if (window.getGuiScale() != sample.scale) {
            mc.options.guiScale().set(sample.scale);
            mc.resizeDisplay();
        }
        int w = 1280 / sample.scale;
        int h = 960 / sample.scale;
        MapLayout layout = sample.expanded ? MapLayout.fit(w - 270, 6, w - 6, 292).orElseThrow()
                : MapLayout.topRight(w, h).orElseThrow();
        MapArea box = layout.panel();
        require(box.left() >= 6 + Math.min(176, w / 2 - 8) && box.bottom() <= h - 62
                && box.top() == 6 && box.right() == w - 6, "clearance");
        TacticalMap map = new TacticalMap(sample.plan, layout.map());
        sample.state.player().ifPresent(player -> {
            var point = map.player(player).orElseThrow().point();
            require(point.clipped() == sample.clipped, "clipping");
            if (sample.clipped) require(point.column() == map.area().right() - 1
                    && point.row() == map.area().bottom() - 1, "corner");
        });
        screen = new Preview(sample, new TacticalMapPanel(layout, map));
        mc.setScreen(screen);
        require(screen.width == w && screen.height == h, "gui-size");
    }

    private record Sample(String id, int scale, boolean expanded, BattlefieldPlan plan, MapState state,
                          boolean clipped, String title, String status) {}

    /** Fixed English references are drawn separately for an independent glyph-mask comparison. */
    private static List<Sample> buildSamples() {
        Sector first = new Sector("Checkpoint", new Point(0, 64, 0), Facing.EAST, 6);
        Sector next = new Sector("Village", new Point(32, 64, 0), Facing.EAST, 6);
        Bounds bounds = new Bounds(new Point(-32, 48, -48), new Point(64, 80, 48));
        BattlefieldPlan route = new BattlefieldPlan("Route", "preview:map", bounds, List.of(first, next));
        var rows = new ArrayList<Sample>();
        rows.add(new Sample("01-route", 4, false, route.remove(1), MapState.preview(), false,
                "Route: 1 sector", ""));
        SectorCues cues = new SectorCues();
        require(cues.observe(1, 2, false, 0).isEmpty(), "join");
        rows.add(new Sample("02-approach", 4, false, route,
                state(route, 1, new LocalPlayer(-23.75, 64, 0.5, 180), cues, 0, false, false),
                false, "1/2 Checkpoint", "Zone edge: E, 19 blocks"));

        require(cues.observe(2, 2, false, 1000).orElseThrow().from() == 1, "transition");
        LocalPlayer walking = new LocalPlayer(-12.5, 64, 0.5, -90);
        // Same input and cue clock for each pair. Only the motion preference changes.
        for (String id : List.of("03-start", "04-still", "05-fade", "06-still-late", "07-expired")) {
            boolean reduced = id.contains("still");
            boolean expired = id.endsWith("expired");
            long time = expired ? 6000 : id.endsWith("fade") || id.endsWith("late") ? 5750 : 1000;
            MapState state = state(route, 2, walking, cues, time, reduced, false);
            require(state.cue().isPresent() != expired && state.regrouping(), "cue-lifetime");
            rows.add(new Sample(id, 4, false, route, state, false,
                    expired ? "2/2 Village" : "New: 2 Village", "Regroup: E, 39 to edge"));
        }
        // Exact 3:4:5 diagonal, forcing compact text and a hollow south-facing marker.
        rows.add(new Sample("08-corner", 4, false, route,
                state(route, 2, new LocalPlayer(600032.5, 64, 800000.5, 0), cues, 6100, false, false),
                true, "2/2 Village", "Edge NW 999994"));
        rows.add(new Sample("09-above", 4, false, route,
                state(route, 2, new LocalPlayer(32.5, 57, 0.5, 90), cues, 6200, false, false),
                false, "2/2 Village", "Zone: 7 blocks above"));
        require(cues.observe(2, 2, true, 6300).isEmpty() && !cues.regrouping(), "arrival");
        rows.add(new Sample("10-arrived", 4, false, route,
                state(route, 2, new LocalPlayer(32.5, 64, 0.5, 90), cues, 6300, false, true),
                false, "2/2 Village", "In the sector"));
        rows.add(new Sample("11-below", 2, false, route,
                state(route, 2, new LocalPlayer(32.5, 71, 0.5, 90), cues, 6400, false, false),
                false, "2/2 Village", "Zone: 7 blocks below"));

        var sectors = new ArrayList<Sector>();
        for (int i = 0; i < 12; i++) sectors.add(new Sector("Point " + (i + 1),
                new Point(i % 4 * 32 - 48, 64, i / 4 * 32 - 32), Facing.EAST, 6));
        var twelve = new BattlefieldPlan("Twelve", "preview:map",
                new Bounds(new Point(-80, 48, -80), new Point(80, 80, 80)), sectors);
        cues.reset();
        require(cues.observe(11, 12, false, 0).isEmpty(), "reset");
        rows.add(new Sample("12-expanded", 2, true, twelve,
                state(twelve, 11, new LocalPlayer(0.5, 64, 32.5, 180), cues, 0, false, false),
                false, "11/12 Point 11", "Zone edge: E, 10 blocks"));
        return List.copyOf(rows);
    }

    private static MapState state(BattlefieldPlan plan, int n, LocalPlayer me, SectorCues cues,
                                  long millis, boolean reduced, boolean inside) {
        return new MapState(n, Optional.of(me), Regroup.toward(plan.sectors().get(n - 1), me),
                cues.frame(millis, reduced), cues.regrouping(), inside);
    }

    private static final class Preview extends Screen {
        private final Sample sample;
        private final TacticalMapPanel panel;
        private final TacticalMapPanel crowded;
        private int renders;

        Preview(Sample sample, TacticalMapPanel panel) {
            super(Component.literal("Synthetic map preview"));
            this.sample = sample;
            this.panel = panel;
            // Preserve the expanded approach and add a second view of arrival on the same frame.
            if (sample.expanded) {
                MapLayout small = MapLayout.fit(192, 6, 324, 160).orElseThrow();
                crowded = new TacticalMapPanel(small, new TacticalMap(sample.plan, small.map()));
            } else crowded = null;
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            g.fill(0, 0, width, height, 0xFF18212B);
            g.fill(6, 6, 6 + Math.min(176, width / 2 - 8), 62, 0xFF253749);
            g.drawString(font, "SYNTHETIC  /  V0.2", 16, 16, 0xFF81DACB, false);
            g.drawString(font, sample.id, 16, 32, 0xFFFFFFFF, false);
            g.drawString(font, width + " x " + height + "   /   GUI " + sample.scale, 16, 46, 0xFFBFCCDB, false);
            g.drawString(font, "Expected panel text", 16, 74, 0xFF81DACB, false);
            g.drawString(font, sample.title, 16, 90, 0xFFFFFFFF, false);
            g.drawString(font, sample.status, 16, 110, 0xFFFFFFFF, false);
            g.enableScissor(164, 0, width, height);
            try {
                panel.render(g, font, sample.state);
                if (crowded != null) {
                    // Facing north at point 11, with points 10 and 12 close on either side.
                    crowded.render(g, font, state(sample.plan, 11, new LocalPlayer(16.5, 64, 32.5, 180),
                            new SectorCues(), 0, false, true));
                    g.drawString(font, "Arrival at point 11", 196, 168, 0xFF81DACB, false);
                }
                // Only the right half can survive if the panel restored our scissor.
                g.fill(158, 18, 170, 24, 0xFF38D9BC);
            } finally {
                g.disableScissor();
            }
            // This second mark must survive entirely outside both scissors.
            g.fill(158, 30, 164, 36, 0xFF38D9BC);
            g.fill(0, height - 62, width, height, 0xFF253749);
            g.drawString(font, "Reserved HUD area", 16, height - 50, 0xFFBFCCDB, false);
            renders++;
        }
    }

    private static final class CheckFailure extends IllegalStateException {
        CheckFailure(String message) { super(message); }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new CheckFailure(message);
    }
}
