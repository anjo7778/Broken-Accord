package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

/** Client-only camera. Never added to a world. A planned approach is not a traversal. */
public final class HostedCityCamera {
    private record Frame(String label, BlockPos feet, double rise, float yaw, float pitch) {}
    private final List<Frame> shots = new ArrayList<>();
    private final String phase, routeId;
    private final CameraType original;
    private final boolean hidden;
    private final ArmorStand camera;
    private final java.util.UUID owner;
    private final Vec3 ownerStart;
    private final int fov;
    private int index, ticks, renders, incomplete;
    private boolean restored;

    HostedCityCamera(Minecraft mc, String phase, BlockPos spawn, Optional<HostedCitySurvey.Route> route) {
        if (mc.getCameraEntity() != mc.player || mc.options.getCameraType() != CameraType.FIRST_PERSON)
            throw new IllegalStateException("expected first person owner");
        owner = mc.player.getUUID();
        ownerStart = mc.player.position();
        fov = mc.options.fov().get();
        original = mc.options.getCameraType();
        hidden = mc.options.hideGui;
        this.phase = phase;
        this.routeId = route.map(HostedCitySurvey.Route::id).orElse("none");
        shots.add(new Frame("spawn", spawn, 1.62, 0, 0));
        var middle = spawn;
        if (route.isPresent()) {
            var sectors = route.get().sectors();
            var a = sectors.getFirst().center();
            var b = sectors.getLast().center();
            middle = BlockPos.containing(Vec3.atCenterOf(a).lerp(Vec3.atCenterOf(b), 0.5));
            for (var sector : sectors) {
                String label = "s" + sector.index();
                for (var path : sector.approaches()) {
                    var points = path.points();
                    for (int i = 0; i + 1 < points.size(); i++) {
                        BlockPos at = points.get(i), next = points.get(i + 1);
                        float yaw = (float) Math.toDegrees(Math.atan2(at.getX() - next.getX(), next.getZ() - at.getZ()));
                        shots.add(new Frame(label + "-" + path.side().name() + "-" + path.number() + "-" + i, at, 1.62, yaw, 0));
                    }
                }
                shots.add(new Frame(label + "-objective", sector.center(), 1.62, sector.forward().toYRot(), 0));
            }
        }
        shots.add(1, new Frame("overhead", middle, 60, 180, 90));
        camera = new ArmorStand(mc.level, 0, 0, 0);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.register(this);
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=cameraEntered phase={} planned={} fov={} hudHidden={}", phase, shots.size(), fov, hidden);
    }

    @net.neoforged.bus.api.SubscribeEvent
    public void rendered(net.neoforged.neoforge.client.event.RenderLevelStageEvent event) {
        if (event.getStage() == net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.AFTER_LEVEL
                && Minecraft.getInstance().getCameraEntity() == camera) renders++;
    }

    boolean tick(Minecraft mc) throws IOException {
        if (!mc.player.isAlive() || !owner.equals(mc.player.getUUID()) || mc.player.position().distanceToSqr(ownerStart) > 0.01
                || mc.options.fov().get() != fov || mc.options.getCameraType() != original)
            throw new IllegalStateException("owner or camera state changed");
        var frame = shots.get(index);
        Vec3 eye = Vec3.atBottomCenterOf(frame.feet()).add(0, frame.rise(), 0);
        if (ticks == 0) {
            camera.moveTo(eye.x, eye.y - camera.getEyeHeight(), eye.z, frame.yaw(), frame.pitch());
            // Detached stand never ticks. Initialize both halves of every living-entity
            // interpolation, especially getViewYRot's head samples on a change of direction.
            camera.xRotO = camera.getXRot();
            camera.yRotO = camera.getYRot();
            camera.yHeadRotO = camera.yHeadRot = frame.yaw();
            camera.yBodyRotO = camera.yBodyRot = frame.yaw();
            camera.xOld = camera.xo = camera.getX();
            camera.yOld = camera.yo = camera.getY();
            camera.zOld = camera.zo = camera.getZ();
            renders = 0;
            mc.setCameraEntity(camera);
            mc.options.hideGui = true;
        }
        if (mc.getCameraEntity() != camera) throw new IllegalStateException("camera changed");
        if (++ticks < 24) return false;
        var actual = mc.gameRenderer.getMainCamera();
        var at = actual.getPosition();
        boolean aligned = at.distanceToSqr(eye) <= 0.0001
                && Math.abs(net.minecraft.util.Mth.wrapDegrees(actual.getYRot() - frame.yaw())) <= 0.1
                && Math.abs(actual.getXRot() - frame.pitch()) <= 0.1;
        if (renders < 8 || mc.getOverlay() != null || !aligned) {
            if (ticks == 24 || ticks == 60 || ticks >= 160)
                BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=viewWait phase={} label={} ticks={} renders={} overlay={} requested={},{},{} actual={},{},{} yaw={} pitch={} actualYaw={} actualPitch={} head={} oldHead={}",
                        phase, frame.label(), ticks, renders, mc.getOverlay() != null,
                        eye.x, eye.y, eye.z, at.x, at.y, at.z, frame.yaw(), frame.pitch(),
                        actual.getYRot(), actual.getXRot(), camera.yHeadRot, camera.yHeadRotO);
            if (ticks >= 160) throw new IllegalStateException("detached view did not settle");
            return false;
        }
        int x = frame.feet().getX() >> 4, z = frame.feet().getZ() >> 4;
        int unknown = 0;
        for (int cx = x - 2; cx <= x + 2; cx++)
            for (int cz = z - 2; cz <= z + 2; cz++)
                if (mc.level.getChunkSource().getChunkNow(cx, cz) == null) unknown++;
        if (unknown > 0 && ticks < 45) return false;
        if (unknown > 0) incomplete++;
        String id = "city-" + phase + "-" + frame.label();
        String[] fields = frame.label().split("-");
        boolean pathFrame = fields.length == 4;
        Path path = mc.gameDirectory.toPath().resolve("frames").resolve(id + ".png");
        if (!Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("duplicate view");
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(path);
        }
        BrokenAccord.LOG.info("BA_CLIENT CITY_FRAME phase={} seed={} route={} file={}.png sector={} faction={} approach={} ordinal={} feet={},{},{} camera={},{},{} yaw={} pitch={} fov={} chunks={},{},{},{} unknown={} tick={} renders={} mode=PLANNED",
                phase, HostedCityWorld.SEED, routeId, id, fields.length > 1 ? fields[0].substring(1) : "none",
                pathFrame ? fields[1] : "none", pathFrame ? fields[2] : "0", pathFrame ? fields[3] : "0",
                frame.feet().getX(), frame.feet().getY(), frame.feet().getZ(),
                actual.getPosition().x, actual.getPosition().y, actual.getPosition().z, actual.getYRot(),
                actual.getXRot(), mc.options.fov().get(), x - 2, z - 2, x + 2, z + 2, unknown, mc.level.getGameTime(), renders);
        ticks = 0;
        return ++index == shots.size();
    }

    void restore(Minecraft mc) {
        if (restored) return;
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(this);
        if (mc.player != null && mc.getCameraEntity() == camera) mc.setCameraEntity(mc.player);
        mc.options.setCameraType(original);
        mc.options.hideGui = hidden;
        restored = true;
        if (mc.getCameraEntity() != mc.player || mc.options.getCameraType() != original || mc.options.hideGui != hidden)
            throw new IllegalStateException("camera not restored");
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD ui=cameraRestored phase={} captured={} partial={} restored=true", phase, index, incomplete);
    }
}
