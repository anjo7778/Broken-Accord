package org.brokenaccord;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.phys.Vec3;
import org.brokenaccord.client.RiflemanRenderer;
import org.brokenaccord.client.SoldierDetail;
import org.brokenaccord.locomotion.client.PillagerLocomotion.Outcome;
import static org.brokenaccord.HostedDeployment.check;

/** Observe completed live draws only. No writes to animation, selection or equipment. */
final class DetailDraw implements RiflemanRenderer.Probe, RiflemanRenderer.DetailProbe, AutoCloseable {
    record Identity(String side, int id, UUID uuid, long match, Vec3 origin) {}
    record Observation(long serial, long nanos, String side, int id, UUID uuid, long match, int generation,
                       int tick, double[] camera, double[] actor, double squared, String texture,
                       SoldierDetail detail, boolean rendererSwap, boolean nearBand, boolean threshold,
                       boolean moving, float left, float right, float bodyY, int repeats) {}
    private record Picture(long serial, NativeImage image) {}
    final List<Observation> motion = new ArrayList<>();
    final List<Observation> settled = new ArrayList<>();
    final List<Long> originals = new ArrayList<>();
    private final ArrayDeque<Picture> ring = new ArrayDeque<>();
    private final List<Picture> kept = new ArrayList<>();
    private final boolean hd;
    private final Path folder;
    final Actor nato = new Actor(), edc = new Actor();
    private long through;
    long serial;
    boolean walking;
    Throwable problem;
    private static final int RADIUS = 3;

    DetailDraw(boolean hd, Path folder) {
        this.hd = hd;
        this.folder = folder;
    }

    final class Actor {
        Identity who;
        ResourceLocation texture;
        Pillager bound;
        int generation = -1, repeats, state, swaps;
        float beforeLeft, beforeRight, beforeY, left, right, y, leftArm, rightArm;
        double d2;
        boolean drawn, near, changed, edge, moving;
        SoldierDetail detail;
        Vec3 camera, position;

        void bind(Identity identity) {
            who = identity;
            texture = ResourceLocation.fromNamespaceAndPath("brokenaccord", "textures/entity/brokenaccord_soldiers/"
                    + (hd ? "hd1/" : "") + who.side.toLowerCase(java.util.Locale.ROOT) + ".png");
        }

        void resetFrame() {
            state = repeats = 0;
            drawn = changed = edge = false;
        }

        void pose(ModelPart root, RiflemanRenderer.Stage stage, Outcome outcome, boolean reduced) {
            float l = root.getChild("left_leg").xRot;
            float r = root.getChild("right_leg").xRot;
            float b = root.getChild("body").y;
            if (stage == RiflemanRenderer.Stage.RESTORED && outcome == null && state == 0) return;
            switch (stage) {
                case BEFORE -> {
                    beforeLeft = l;
                    beforeRight = r;
                    beforeY = b;
                    leftArm = root.getChild("left_arm").xRot;
                    rightArm = root.getChild("right_arm").xRot;
                    state = 1;
                }
                case AFTER -> {
                    check(state == 1 && !reduced && leftArm == root.getChild("left_arm").xRot
                            && rightArm == root.getChild("right_arm").xRot, "detail arms or motion setting");
                    left = l;
                    right = r;
                    y = b;
                    state = 2;
                }
                case RESTORED -> {
                    check(state == 2 && l == beforeLeft && r == beforeRight && b == beforeY, "detail restore");
                    state = 3;
                }
                case VANILLA -> state = 0;
            }
        }

        void complete(Pillager actor, SoldierRoster.Member member, SoldierDetail model, boolean swap,
                      double distance, boolean live, Outcome gait, boolean posed, ResourceLocation actual) {
            check(state == 3 && live && who.uuid.equals(actor.getUUID()) && who.id == member.id()
                    && who.side.equals(member.faction().name()) && who.match == member.match()
                    && texture.equals(actual), "detail live identity, model or texture");
            state = 0;
            if (bound == null) {
                bound = actor;
                generation = member.generation();
            }
            check(bound == actor && generation == member.generation(), "detail replacement");
            Vec3 eye = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            Vec3 pos = actor.position();
            check(Math.abs(eye.distanceToSqr(pos) - distance) < 1.0E-6, "detail camera distance");
            if (drawn) {
                check(!swap && model == detail && distance == d2 && posed && gait == Outcome.APPLIED,
                        "contradictory repeated pass");
                repeats++;
                return;
            }
            boolean next = distance <= 576 || (distance < 1024 && near);
            edge = detail != null && near != next;
            check(model == (!hd ? SoldierDetail.CONTROL : next ? SoldierDetail.NEAR : SoldierDetail.FAR)
                    && (!walking || swap == (hd && edge)), "wrong detail decision");
            near = next;
            d2 = distance;
            changed = swap;
            detail = model;
            camera = eye;
            position = pos;
            moving = Math.hypot(pos.x - actor.xOld, pos.z - actor.zOld) > 0.001;
            drawn = posed && gait == Outcome.APPLIED;
            if (walking && edge) {
                check(moving && ((swaps == 0 && near) || (swaps == 1 && !near)), "missing or repeated walking change");
                swaps++;
                through = serial + RADIUS;
            }
        }

        Observation observation(long now) {
            return new Observation(serial, now, who.side, who.id, who.uuid, who.match, generation, bound.tickCount,
                    xyz(camera), xyz(position), d2, texture.toString(), detail, changed, near, edge, moving,
                    left, right, y, repeats);
        }

        boolean settledAt(Vec3 eye, boolean close) {
            return drawn && !moving && !changed && !edge && near == close && position.distanceToSqr(who.origin) < 1.0E-9
                    && camera.distanceToSqr(eye) < 1.0E-9 && !bound.getMainHandItem().isEmpty();
        }
    }

    static double[] xyz(Vec3 v) { return new double[]{v.x, v.y, v.z}; }

    void begin() {
        serial++;
        nato.resetFrame();
        edc.resetFrame();
    }

    private Actor actor(Pillager p) {
        if (nato.who != null && nato.who.id == p.getId()) return nato;
        if (edc.who != null && edc.who.id == p.getId()) return edc;
        return null;
    }

    @Override public void sample(Pillager p, ModelPart root, RiflemanRenderer.Stage stage,
                                 Outcome result, boolean reduced) {
        Actor a = actor(p);
        try {
            if (a != null && problem == null) a.pose(root, stage, result, reduced);
        } catch (RuntimeException | LinkageError error) {
            problem = error;
        }
    }

    @Override public void completed(Pillager p, SoldierRoster.Member member, SoldierDetail model,
                                    boolean swap, double distance, boolean live, Outcome gait,
                                    boolean posed, ResourceLocation texture) {
        Actor a = actor(p);
        try {
            if (a != null && problem == null) a.complete(p, member, model, swap, distance, live, gait, posed, texture);
        } catch (RuntimeException | LinkageError error) {
            problem = error;
        }
    }

    int count(SoldierDetail model) {
        return (nato.drawn && nato.detail == model ? 1 : 0) + (edc.drawn && edc.detail == model ? 1 : 0);
    }

    void still(Minecraft mc, String name) throws IOException {
        long now = System.nanoTime();
        settled.add(nato.observation(now));
        settled.add(edc.observation(now));
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(folder.resolve("hd1-" + name + ".png"));
        }
    }

    // Hold the previous three native frames. Do not encode any image while the actors are crossing.
    void walk(Minecraft mc) {
        check(nato.drawn && edc.drawn && motion.size() < 3600, "walk interrupted or too long");
        long now = System.nanoTime();
        motion.add(nato.observation(now));
        motion.add(edc.observation(now));
        ring.addLast(new Picture(serial, Screenshot.takeScreenshot(mc.getMainRenderTarget())));
        if (serial <= through) {
            while (!ring.isEmpty()) kept.add(ring.removeFirst());
        } else if (ring.size() > RADIUS) ring.removeFirst().image.close();
    }

    boolean pastBoth() { return nato.swaps == 2 && edc.swaps == 2 && serial > through; }

    void flush() throws IOException {
        for (Picture p : kept) {
            p.image.writeToFile(folder.resolve("hd1-walk-" + p.serial + ".png"));
            originals.add(p.serial);
        }
        close();
    }

    @Override public void close() {
        for (Picture p : ring) p.image.close();
        for (Picture p : kept) p.image.close();
        ring.clear();
        kept.clear();
    }
}
