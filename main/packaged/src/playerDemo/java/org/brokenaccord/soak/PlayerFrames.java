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
        int clearance;
        Series(Death death, Spot spot, Sample before) {
            this.death = death;
            this.spot = spot;
            shots.add(new Shot(before, true));
            clearance = clearance(before);
        }
        boolean complete() {
            return next == AFTER.length && !shots.getLast().present();
        }
        // Approximate horizontal clearance in the full 1280x720 image, including both half-widths.
        int clearance(Sample sample) {
            int gap = 125;
            for (var other : sample.subjects.values()) {
                if (other.uuid.equals(death.uuid)) continue;
                gap = Math.min(gap, Math.abs(other.x - spot.x) - 160 / spot.depth - 160 / other.depth);
            }
            return Math.max(-80, gap);
        }
        int quality() {
            // The ordinary M4 and arm obscure much of the lower right of the player's view.
            int rifle = spot.x >= 625 && spot.x <= 1030 ? 250 : 0;
            int edge = Math.min(spot.x, 1280 - spot.x) < 90 ? 50 : 0;
            return clearance - 6 * spot.depth - rifle - edge;
        }
        int rank() {
            return (complete() ? 10_000 : next * 35) + quality();
        }
    }

    private Path folder;
    private final Queue<Death> deaths = new ConcurrentLinkedQueue<>();
    private final Deque<Sample> recent = new ArrayDeque<>();
    // A frame may simultaneously belong to the ring, multiple active falls and the final selection.
    private final Set<NativeImage> images = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Series> active = new ArrayList<>();
    private final List<Series> best = new ArrayList<>();
    private Object life;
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

    private void retire(Series s, String reason) {
        System.out.println("BA_PLAYER_TRACK id=" + s.death.id + " uuid=" + s.death.uuid
                + " event=" + reason + " frames=" + s.shots.size() + " x=" + s.spot.x + " depth=" + s.spot.depth
                + " clearance=" + s.clearance + " quality=" + s.quality() + " complete=" + s.complete());
        best.add(s);
        best.sort(Comparator.comparingInt(Series::rank).reversed());
        if (best.size() > LIMIT) best.removeLast();
    }

    private void collect() {
        Set<NativeImage> used = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var frame : recent) used.add(frame.image);
        for (var group : List.of(active, best))
            for (var s : group)
                for (var shot : s.shots) used.add(shot.sample.image);
        images.removeIf(image -> {
            if (used.contains(image)) return false;
            image.close();
            return true;
        });
    }

    // On the render thread only. Never join images across a respawn, a menu or a camera change.
    void interrupt(String reason) {
        for (var s : active) retire(s, reason);
        active.clear();
        recent.clear();
        deaths.clear();
        life = null;
        last = 0;
        collect();
    }

    void observe(Minecraft mc, long tick) {
        if (enough) return;
        if (mc.player == null || mc.level == null || !mc.player.isAlive()) {
            interrupt("life-ended");
            return;
        }
        if (mc.getOverlay() != null || mc.screen != null || mc.getCameraEntity() != mc.player
                || !mc.options.getCameraType().isFirstPerson() || mc.options.hideGui || mc.player.isSpectator()) {
            interrupt("view-hidden");
            return;
        }
        if (life != null && life != mc.player) interrupt("new-player");
        long now = System.nanoTime();
        Vec3 eye = mc.player.getEyePosition(), look = mc.player.getLookAngle();
        if (!recent.isEmpty() && !fixed(recent.getFirst(), eye, look)) interrupt("view-moved");
        if (now - last < 65_000_000 && deaths.isEmpty()) return;
        life = mc.player;
        last = now;
        for (Death d; (d = deaths.poll()) != null;) {
            for (var before : recent) {
                long lead = d.at - before.at;
                if (lead < 1_000_000 || lead > 450_000_000) continue;
                var spot = before.subjects.get(d.id);
                if (spot == null || !spot.uuid.equals(d.uuid) || !fixed(before, eye, look)) continue;
                Series candidate = new Series(d, spot, before);
                if (active.size() == LIMIT) {
                    // Always let the oldest uninterrupted sequence finish. A better view may displace another.
                    var worst = Collections.min(active.subList(1, LIMIT), Comparator.comparingInt(Series::quality));
                    if (candidate.quality() <= worst.quality() + 40) break;
                    active.remove(worst);
                    retire(worst, "clearer-subject");
                }
                active.add(candidate);
                break;
            }
        }
        var sample = new Sample(now, tick, eye, look, positions(mc, eye, look),
                Screenshot.takeScreenshot(mc.getMainRenderTarget()));
        images.add(sample.image);
        recent.addFirst(sample);
        if (recent.size() > 5) recent.removeLast();
        for (var it = active.iterator(); it.hasNext();) {
            var s = it.next();
            long ms = (now - s.death.at) / 1_000_000;
            if (!fixed(s.shots.getFirst().sample, eye, look)) {
                it.remove();
                retire(s, "view-drift");
                continue;
            }
            if (now < s.death.at || ms < AFTER[s.next]) continue;
            var entity = mc.level.getEntity(s.death.id);
            if (entity != null && !entity.getUUID().equals(s.death.uuid)) throw new IllegalStateException();
            s.shots.add(new Shot(sample, entity != null && !entity.isRemoved()));
            s.clearance = Math.min(s.clearance, s.clearance(sample));
            if (++s.next == AFTER.length) {
                it.remove();
                retire(s, s.complete() ? "removed" : "still-present");
            }
        }
        collect();
        enough = best.size() == LIMIT && best.stream().allMatch(s -> s.complete() && s.quality() > -45);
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

    boolean finish() throws IOException {
        interrupt("battle-ended");
        int completed = 0, index = 0;
        for (var s : best) {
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
        System.out.println("BA_PLAYER_SERIES selected=" + best.size() + " complete=" + completed);
        close();
        return completed > 0;
    }

    void close() {
        images.forEach(NativeImage::close);
        images.clear();
        recent.clear();
        active.clear();
        best.clear();
        deaths.clear();
        life = null;
    }
}
