package org.brokenaccord;

import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.LabelScene.Actor;
import org.brokenaccord.LabelScene.Pose;
import org.brokenaccord.LabelScene.Sample;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import static org.brokenaccord.HostedEnemyLabels.require;

/** Independent client block clips and projected review regions for one completed world render. */
final class LabelEvidence {
    enum Outcome { VANILLA, DEPTH_ONLY, SUPPRESSED }
    record Call(UUID viewer, int viewerId, Role viewing, UUID uuid, int id, Role subject,
                Vec3 feet, Vec3 camera, Vec3 anchor, float partial, String renderer, Outcome outcome,
                String text, int x0, int y0, int x1, int y1, List<String> rays) {
        boolean separate(Call other) {
            return x1 < other.x0 || other.x1 < x0 || y1 < other.y0 || other.y1 < y0;
        }
    }

    private final Minecraft mc;
    final Sample sample;
    final int serial;
    private final List<Call> calls = new ArrayList<>();

    LabelEvidence(Minecraft mc, Sample sample, int serial) {
        this.mc = mc;
        this.sample = sample;
        this.serial = serial;
    }

    private String ray(Vec3 eye, Vec3 end) {
        var hit = mc.level.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, mc.player));
        if (hit.getType() == HitResult.Type.MISS) return "CLEAR";
        var cell = hit.getBlockPos();
        boolean wall = sample != null && sample.wall().contains(cell) && mc.level.getBlockState(cell).is(Blocks.STONE);
        return (wall ? "STONE@" : "OTHER@") + cell.toShortString() + "/" + hit.getLocation();
    }

    void record(Pillager actor, UUID viewer, int viewerId, Role viewing, Role subject, Vec3 anchor,
                float partial, String outcome) {
        require(mc.isSameThread() && actor.level() == mc.level && !actor.isRemoved()
                && mc.level.getEntity(actor.getId()) == actor && Float.isFinite(partial)
                && partial >= 0 && partial <= 1 && anchor != null, "invalid name callback");
        var camera = mc.gameRenderer.getMainCamera();
        var eye = camera.getPosition();
        var rotation = new Quaternionf(camera.rotation());
        var view = new Quaternionf(rotation).conjugate();
        var projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        var feet = actor.getPosition(partial);
        var relative = anchor.subtract(feet);
        require(Math.abs(relative.x) < .05 && Math.abs(relative.z) < .05
                && relative.y > 1.6 && relative.y < 3, "wrong world name anchor " + relative);
        // Allow two extra font pixels on either side and enclose both the shadow and background.
        float w = (mc.font.width(actor.getDisplayName()) * .5f + 2) * .025f;
        int left = 1280, right = 0, top = 720, bottom = 0;
        List<String> rays = new ArrayList<>();
        rays.add(ray(eye, anchor));
        for (float x : new float[]{-w, w}) for (float y : new float[]{-.28f, .05f}) {
            var delta = new Vector3f(x, y, 0).rotate(rotation);
            var corner = anchor.add(delta.x, delta.y, delta.z);
            rays.add(ray(eye, corner));
            var offset = corner.subtract(eye);
            var local = new Vector3f((float) offset.x, (float) offset.y, (float) offset.z).rotate(view);
            var clip = projection.transform(new Vector4f(local, 1f));
            require(clip.isFinite() && clip.w > 0, "invalid label projection");
            double px = 640.0 * (1 + clip.x / clip.w);
            double py = 360.0 * (1 - clip.y / clip.w);
            left = Math.min(left, (int) Math.floor(px));
            right = Math.max(right, (int) Math.ceil(px));
            top = Math.min(top, (int) Math.floor(py));
            bottom = Math.max(bottom, (int) Math.ceil(py));
        }
        rays.add(ray(eye, feet.add(0, actor.getEyeHeight(), 0)));
        rays.add(ray(eye, feet.add(0, actor.getBbHeight() * .5, 0)));
        calls.add(new Call(viewer, viewerId, viewing, actor.getUUID(), actor.getId(), subject, feet, eye, anchor,
                partial, mc.getEntityRenderDispatcher().getRenderer(actor).getClass().getName(),
                Outcome.valueOf(outcome), actor.getDisplayName().getString(), left, top, right, bottom, List.copyOf(rays)));
    }

    void log(Path path) throws IOException {
        var file = path.getFileName();
        for (var c : calls) BrokenAccord.LOG.info("BA_CLIENT LABELS CALL file={} serial={} {}", file, serial, c);
        if (calls.isEmpty()) return;
        // Read back the saved original, without annotating it. These measurements help locate
        // low-contrast glyphs. They cannot distinguish text from terrain and never sign off a frame.
        var image = ImageIO.read(path.toFile());
        require(image != null && image.getWidth() == 1280 && image.getHeight() == 720, "PNG readback");
        for (var c : calls) {
            int peak = 0, peakX = -1, peakY = -1, faint = 0, strong = 0;
            for (int y = Math.max(0, c.y0); y <= Math.min(719, c.y1); y++) {
                for (int x = Math.max(0, c.x0); x <= Math.min(1279, c.x1); x++) {
                    int rgb = image.getRGB(x, y);
                    int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                    int contrast = "NATO".equals(c.text) ? Math.min(g, b) - r : r - Math.max(g, b);
                    if (contrast >= 4) faint++;
                    if (contrast >= 16) strong++;
                    if (contrast > peak) {
                        peak = contrast;
                        peakX = x;
                        peakY = y;
                    }
                }
            }
            BrokenAccord.LOG.info("BA_CLIENT LABELS PIXELS file={} serial={} uuid={} contrast4={} contrast16={} peak={} x={} y={}",
                    file, serial, c.uuid, faint, strong, peak, peakX, peakY);
        }
    }

    private Call lookup(Actor expected) {
        var matches = calls.stream().filter(c -> c.uuid.equals(expected.uuid()) || c.id == expected.id()).toList();
        require(matches.size() == 1, "expected one name decision for " + expected + " got " + matches.size());
        var call = matches.getFirst();
        var viewer = sample.viewer();
        require(viewer.uuid().equals(call.viewer) && viewer.id() == call.viewerId && viewer.side() == call.viewing
                && expected.uuid().equals(call.uuid) && expected.id() == call.id && expected.side() == call.subject
                && expected.feet().distanceToSqr(call.feet) < .04, "renderer identity " + call);
        var name = expected.side() == Role.NONE ? sample.opponent().side() : expected.side();
        require(name.name().equals(call.text) && call.x0 > 0 && call.y0 > 0 && call.x1 < 1280 && call.y1 < 720
                && call.x1 > call.x0 && call.y1 > call.y0, "text or offscreen " + call);
        return call;
    }

    void verify() {
        var enemy = lookup(sample.opponent());
        var ally = lookup(sample.friend());
        var vanilla = lookup(sample.control());
        require(calls.size() == 3 && enemy.separate(ally) && enemy.separate(vanilla) && ally.separate(vanilla)
                && ally.camera.equals(enemy.camera) && vanilla.camera.equals(enemy.camera), "ambiguous nameplate frame");
        boolean cover = sample.pose() == Pose.COVER || sample.pose() == Pose.HOLD || sample.pose() == Pose.RETURN;
        boolean clear = sample.pose() == Pose.BEFORE || sample.pose() == Pose.AFTER;
        for (var c : calls) {
            if (cover) require(c.rays.stream().allMatch(s -> s.startsWith("STONE@")), "not fully blocked " + c);
            if (clear) require(c.rays.stream().allMatch("CLEAR"::equals), "not fully clear " + c);
            if (c != enemy || sample.viewer().side() == Role.SPECTATE) {
                require(c.outcome == Outcome.VANILLA, "changed control " + c);
            } else {
                if (c.rays.stream().allMatch(s -> s.startsWith("STONE@")))
                    require(c.outcome != Outcome.VANILLA, "see-through enemy path " + c);
                if (c.rays.stream().allMatch("CLEAR"::equals))
                    require(c.outcome != Outcome.SUPPRESSED, "missing visible contact " + c);
            }
        }
    }
}
