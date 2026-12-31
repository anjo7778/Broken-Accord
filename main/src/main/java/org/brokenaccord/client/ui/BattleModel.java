package org.brokenaccord.client.ui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Immutable sculpt made of small colored squares, like the pixels of a Minecraft skin.
 * Contact shading is worked out once. The lamps are applied while drawing, so the light stays put as the model turns.
 */
final class BattleModel {
    private static final int CORNERS = 4;

    private final float[] corners;
    private final float[] shade;
    private final int[] colors;
    private final int[] facing;
    private final Vector3f[] directions;

    private BattleModel(float[] corners, float[] shade, int[] colors, int[] facing, Vector3f[] directions) {
        this.corners = corners;
        this.shade = shade;
        this.colors = colors;
        this.facing = facing;
        this.directions = directions;
    }

    /** Direction toward the lamp and its strength per color channel. */
    record Lamp(Vector3f toward, Vector3f color) {
        Lamp { toward = new Vector3f(toward).normalize(); }
    }

    record Rig(Vector3f ambient, List<Lamp> lamps) {
        Rig { lamps = List.copyOf(lamps); }

        void light(Vector3f normal, Vector3f result) {
            result.set(ambient).mul(0.82F + 0.18F * normal.y);
            for (Lamp lamp : lamps) result.fma(Math.max(0, normal.dot(lamp.toward)), lamp.color);
        }
    }

    /** Emits squares in model coordinates. The turn only affects lighting. Haze fades distant figures. */
    void emit(VertexConsumer out, Rig rig, float turn, int hazeColor, float haze) {
        Vector3f[] light = new Vector3f[directions.length];
        Vector3f normal = new Vector3f();
        for (int i = 0; i < light.length; i++) {
            directions[i].rotateY(turn, normal);
            light[i] = new Vector3f();
            rig.light(normal, light[i]);
        }
        for (int face = 0; face < colors.length; face++) {
            int color = colors[face];
            Vector3f lit = light[facing[face]];
            for (int corner = 0; corner < CORNERS; corner++) {
                int at = face * CORNERS + corner;
                float dark = shade[at];
                out.addVertex(corners[at * 3], corners[at * 3 + 1], corners[at * 3 + 2])
                        .setColor(channel(color >> 16 & 255, lit.x * dark, hazeColor >> 16 & 255, haze),
                                channel(color >> 8 & 255, lit.y * dark, hazeColor >> 8 & 255, haze),
                                channel(color & 255, lit.z * dark, hazeColor & 255, haze), 255);
            }
        }
    }

    private static int channel(int base, float light, int hazeColor, float haze) {
        return Mth.clamp((int) Mth.lerp(haze, Math.min(255, base * light), hazeColor), 0, 255);
    }

    /** Surface color. Patches give camouflage, grain gives the slight variation of a painted texture. */
    record Paint(float patch, float grain, int... colors) {
        int at(float x, float y, float z) {
            int index = 0;
            if (colors.length > 1) {
                int column = Mth.floor(x / patch + 0.6F * Mth.sin(y * 0.9F));
                int row = Mth.floor(y / (patch * 0.7F));
                int layer = Mth.floor(z / patch);
                index = (int) (noise(column, row, layer) * colors.length);
            }
            int color = colors[Math.min(index, colors.length - 1)];
            float light = 1 + (noise(Mth.floor(x * 1.7F) + 91, Mth.floor(y * 1.7F), Mth.floor(z * 1.7F)) - 0.5F) * 2 * grain;
            return Mth.clamp((int) ((color >> 16 & 255) * light), 0, 255) << 16
                    | Mth.clamp((int) ((color >> 8 & 255) * light), 0, 255) << 8
                    | Mth.clamp((int) ((color & 255) * light), 0, 255);
        }
    }

    /** Repeatable value from zero up to one. */
    static float noise(int x, int y, int z) {
        int mixed = x * 374761393 + y * 668265263 + z * 1440662683;
        mixed = (mixed ^ mixed >>> 13) * 1274126177;
        return ((mixed ^ mixed >>> 16) & 0xFFFF) / 65536F;
    }

    static final class Builder {
        private static final float REACH = 1.1F;
        private static final float DARKEN = 0.17F;

        private record Box(Matrix4f frame, Matrix4f inverse, Vector3f middle, float radius,
                           float[] low, float[] high, Paint paint) {
            boolean contains(Vector3f point, Vector3f scratch) {
                if (point.distanceSquared(middle) > radius * radius) return false;
                inverse.transformPosition(point, scratch);
                return scratch.x > low[0] && scratch.x < high[0] && scratch.y > low[1] && scratch.y < high[1]
                        && scratch.z > low[2] && scratch.z < high[2];
            }
        }

        private final List<Box> boxes = new ArrayList<>();
        private final FloatArrayList corners = new FloatArrayList();
        private final FloatArrayList shade = new FloatArrayList();
        private final IntArrayList colors = new IntArrayList();
        private final IntArrayList facing = new IntArrayList();
        private final List<Vector3f> directions = new ArrayList<>();
        private final Vector3f scratch = new Vector3f();

        Builder box(Matrix4f frame, float x0, float y0, float z0, float x1, float y1, float z1, Paint paint) {
            float[] low = {Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1)};
            float[] high = {Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1)};
            Vector3f middle = frame.transformPosition(new Vector3f((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2));
            float radius = new Vector3f(x1 - x0, y1 - y0, z1 - z0).length() / 2 + 0.01F;
            boxes.add(new Box(new Matrix4f(frame), new Matrix4f(frame).invert(), middle, radius, low, high, paint));
            return this;
        }

        /** The same box on both sides of the frame's center line. */
        Builder pair(Matrix4f frame, float x0, float y0, float z0, float x1, float y1, float z1, Paint paint) {
            return box(frame, x0, y0, z0, x1, y1, z1, paint).box(frame, -x1, y0, z0, -x0, y1, z1, paint);
        }

        private boolean inside(Vector3f point, Box except) {
            for (Box box : boxes) if (box != except && box.contains(point, scratch)) return true;
            return false;
        }

        BattleModel build() {
            for (Box box : boxes)
                for (int axis = 0; axis < 3; axis++) {
                    face(box, axis, false);
                    face(box, axis, true);
                }
            return new BattleModel(corners.toFloatArray(), shade.toFloatArray(), colors.toIntArray(),
                    facing.toIntArray(), directions.toArray(new Vector3f[0]));
        }

        private void face(Box box, int axis, boolean far) {
            int across = (axis + 1) % 3;
            int along = (axis + 2) % 3;
            Vector3f normal = direction(box, axis, far ? 1 : -1);
            Vector3f right = direction(box, across, 1);
            Vector3f up = direction(box, along, 1);
            int columns = Math.max(1, Math.round(box.high[across] - box.low[across]));
            int rows = Math.max(1, Math.round(box.high[along] - box.low[along]));

            float[] local = new float[3];
            local[axis] = far ? box.high[axis] : box.low[axis];
            Vector3f[] points = new Vector3f[(columns + 1) * (rows + 1)];
            float[] dark = new float[points.length];
            Vector3f sample = new Vector3f();
            for (int row = 0; row <= rows; row++) {
                for (int column = 0; column <= columns; column++) {
                    local[across] = Mth.lerp(column / (float) columns, box.low[across], box.high[across]);
                    local[along] = Mth.lerp(row / (float) rows, box.low[along], box.high[along]);
                    Vector3f point = box.frame.transformPosition(new Vector3f(local[0], local[1], local[2]));
                    int covered = 0;
                    for (int side = 0; side < 4; side++) {
                        sample.set(point).fma(REACH, normal)
                                .fma((side & 1) == 0 ? -REACH : REACH, right).fma((side & 2) == 0 ? -REACH : REACH, up);
                        if (inside(sample, box)) covered++;
                    }
                    int at = row * (columns + 1) + column;
                    points[at] = point;
                    dark[at] = 1 - covered * DARKEN;
                }
            }

            int index = directions.size();
            boolean used = false;
            for (int row = 0; row < rows; row++) {
                for (int column = 0; column < columns; column++) {
                    int first = row * (columns + 1) + column;
                    int[] order = {first, first + 1, first + columns + 2, first + columns + 1};
                    sample.set(points[order[0]]).add(points[order[2]]).mul(0.5F).fma(0.06F, normal);
                    // Squares buried in another box are never visible.
                    if (inside(sample, box)) continue;
                    local[across] = Mth.lerp((column + 0.5F) / columns, box.low[across], box.high[across]);
                    local[along] = Mth.lerp((row + 0.5F) / rows, box.low[along], box.high[along]);
                    colors.add(box.paint.at(local[0], local[1], local[2]));
                    facing.add(index);
                    used = true;
                    for (int corner : order) {
                        corners.add(points[corner].x);
                        corners.add(points[corner].y);
                        corners.add(points[corner].z);
                        shade.add(dark[corner]);
                    }
                }
            }
            if (used) directions.add(normal);
        }

        private static Vector3f direction(Box box, int axis, float sign) {
            return box.frame.transformDirection(new Vector3f(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0))
                    .normalize();
        }
    }
}
