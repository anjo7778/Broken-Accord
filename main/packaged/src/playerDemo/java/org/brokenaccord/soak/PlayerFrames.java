package org.brokenaccord.soak;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.phys.Vec3;

/** Bounded render-side samples. Projection is a crop hint only. Inspect full frames for occlusion. */
final class PlayerFrames {
    private static final int[] AFTER = {0, 90, 190, 310, 500, 760, 1100, 1550, 2150, 3100};
    private static final int LIMIT = 3;
    private record Death(int id, UUID uuid, long tick, long at) {}
    private record Spot(UUID uuid, int x, int y, int depth) {}
    private record Sample(long at, long tick, Vec3 eye, Vec3 look, Map<Integer, Spot> subjects, NativeImage image) {}
    private record Shot(Sample sample, boolean present) {}

    private static final class Series {
        final Death death;
        final Spot spot;
        final List<Shot> shots = new ArrayList<>();
        int next;
        Series(Death death, Spot spot, Sample before) {
            this.death = death;
            this.spot = spot;
            shots.add(new Shot(before, true));
        }
        boolean complete() {
            return next == AFTER.length && !shots.getLast().present();
        }
    }

    private Path folder;
    private final Queue<Death> deaths = new ConcurrentLinkedQueue<>();
    private final Deque<Sample> recent = new ArrayDeque<>();
    private final Set<NativeImage> retained = new HashSet<>();
    private final List<Series> series = new ArrayList<>();
    private long last;
    volatile boolean enough;

    void start(Path folder) { this.folder = folder; }

    void death(int id, UUID uuid, long tick) {
        deaths.add(new Death(id, uuid, tick, System.nanoTime()));
    }

    void screen(Minecraft mc, String name) throws IOException {
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(folder.resolve(name + ".png"));
        }
    }

    void observe(Minecraft mc, long tick) {
        if (enough || mc.player == null || mc.level == null || mc.getOverlay() != null || mc.screen != null
                || mc.getCameraEntity() != mc.player || !mc.options.getCameraType().isFirstPerson()
                || mc.options.hideGui || !mc.player.isAlive() || mc.player.isSpectator()) return;
        long now = System.nanoTime();
        if (now - last < 65_000_000 && deaths.isEmpty()) return;
        last = now;
        Vec3 eye = mc.player.getEyePosition(), look = mc.player.getLookAngle();
        for (Death d; (d = deaths.poll()) != null && series.size() < LIMIT;) {
            for (var before : recent) {
                if (before.at >= d.at || d.at - before.at > 450_000_000) continue;
                var spot = before.subjects.get(d.id);
                if (spot == null || !spot.uuid.equals(d.uuid) || !fixed(before, eye, look)) continue;
                // Reserve two places for nearby casualties. A distant silhouette alone is weak evidence.
                if (spot.depth > 18 && series.stream().anyMatch(s -> s.spot.depth > 18)) continue;
                series.add(new Series(d, spot, before));
                retained.add(before.image);
                break;
            }
        }
        if (series.size() == LIMIT && series.stream().allMatch(s -> s.next == AFTER.length)) return;
        var sample = new Sample(now, tick, eye, look, positions(mc, eye, look),
                Screenshot.takeScreenshot(mc.getMainRenderTarget()));
        recent.addFirst(sample);
        if (recent.size() > 5) {
            var old = recent.removeLast();
            if (!retained.contains(old.image)) old.image.close();
        }
        for (var s : series) {
            long ms = (now - s.death.at) / 1_000_000;
            if (s.next == AFTER.length || now < s.death.at || ms < AFTER[s.next]) continue;
            if (!fixed(s.shots.getFirst().sample, eye, look)) continue;
            var entity = mc.level.getEntity(s.death.id);
            if (entity != null && !entity.getUUID().equals(s.death.uuid)) throw new IllegalStateException();
            s.shots.add(new Shot(sample, entity != null && !entity.isRemoved()));
            retained.add(sample.image);
            s.next++;
        }
        enough = series.size() == LIMIT && series.stream().allMatch(Series::complete);
    }

    private static boolean fixed(Sample before, Vec3 eye, Vec3 look) {
        return eye.distanceToSqr(before.eye) < 0.01 && look.dot(before.look) > 0.9999;
    }

    private static Map<Integer, Spot> positions(Minecraft mc, Vec3 eye, Vec3 look) {
        var positions = new HashMap<Integer, Spot>();
        Vec3 right = look.cross(new Vec3(0, 1, 0)).normalize();
        Vec3 up = right.cross(look);
        double scale = 360 / Math.tan(Math.toRadians(mc.options.fov().get() / 2.0));
        for (var entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Pillager bot) || !bot.isAlive()) continue;
            var delta = bot.getBoundingBox().getCenter().subtract(eye);
            double depth = delta.dot(look);
            if (depth < 1 || depth > 30) continue;
            int x = (int)Math.round(640 + delta.dot(right) * scale / depth);
            int y = (int)Math.round(360 - delta.dot(up) * scale / depth);
            if (x < 35 || x > 1245 || y < 35 || y > 685) continue;
            positions.put(bot.getId(), new Spot(bot.getUUID(), x, y, (int)Math.round(depth)));
        }
        return positions;
    }

    void finish() throws IOException {
        int completed = 0, index = 0;
        for (var s : series) {
            index++;
            int order = 0;
            for (var shot : s.shots) {
                var sample = shot.sample;
                String name = String.format(Locale.ROOT, "body%d-%02d-%d-%d.png", index, order++, s.spot.x, s.spot.y);
                sample.image.writeToFile(folder.resolve(name));
                System.out.println("BA_PLAYER_FRAME file=" + name + " id=" + s.death.id + " uuid=" + s.death.uuid
                        + " depth=" + s.spot.depth + " deathTick=" + s.death.tick + " tick=" + sample.tick
                        + " ms=" + (sample.at - s.death.at) / 1_000_000 + " present=" + shot.present);
            }
            if (s.complete()) completed++;
        }
        System.out.println("BA_PLAYER_SERIES selected=" + series.size() + " complete=" + completed);
        close();
        if (completed == 0) throw new IllegalStateException();
    }

    void close() {
        recent.forEach(sample -> retained.add(sample.image));
        retained.forEach(NativeImage::close);
        retained.clear();
        recent.clear();
        series.clear();
    }
}
