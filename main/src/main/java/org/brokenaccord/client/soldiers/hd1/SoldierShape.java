package org.brokenaccord.client.soldiers.hd1;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.brokenaccord.equipment.Faction;

/**
 * Original infantry geometry as plain data, without Minecraft types so the UV layout can be unit tested.
 * Units are sixteenths of a block relative to the limb pivot, Y down, front at negative Z, the soldier's
 * right at negative X. Pivots and limb sizes match the vanilla illager, so gait, rifle poses and held items
 * keep working unchanged.
 */
final class SoldierShape {
    /** Logical texture width and height. The image itself has four pixels per unit, 256 by 256. */
    static final int SIZE = 64;

    /** Both levels use the same texture, limbs and pivots. FAR drops gear too small to see at range. */
    enum Detail { NEAR, FAR }

    enum Limb {
        HEAD("head", 0, 0),
        BODY("body", 0, 0),
        RIGHT_ARM("right_arm", -5, 2),
        LEFT_ARM("left_arm", 5, 2),
        RIGHT_LEG("right_leg", -2, 12),
        LEFT_LEG("left_leg", 2, 12);

        final String part;
        final float x, y;

        Limb(String part, float x, float y) {
            this.part = part;
            this.x = x;
            this.y = y;
        }

        Limb opposite() {
            return switch (this) {
                case RIGHT_ARM -> LEFT_ARM;
                case LEFT_ARM -> RIGHT_ARM;
                case RIGHT_LEG -> LEFT_LEG;
                case LEFT_LEG -> RIGHT_LEG;
                case HEAD, BODY -> this;
            };
        }
    }

    /** One rectangle of the texture. */
    record Face(int u, int v, int width, int height) {}

    /** A cuboid with the standard entity unwrap at (u, v). Growth moves each side out without changing its UV. */
    record Box(Limb limb, int u, int v, float x, float y, float z, int width, int height, int depth,
               float growX, float growY, float growZ, boolean mirror) {

        Box grow(float x, float y, float z) {
            return new Box(limb, u, v, this.x, this.y, this.z, width, height, depth, x, y, z, mirror);
        }

        /** The same item on the other side of the body, sharing its pixels. */
        Box mirrored() {
            return new Box(limb.opposite(), u, v, -x - width, y, z, width, height, depth, growX, growY, growZ, !mirror);
        }

        /** Top, bottom, right, front, left and back. */
        List<Face> faces() {
            int side = v + depth;
            return List.of(
                    new Face(u + depth, v, width, depth),
                    new Face(u + depth + width, v, width, depth),
                    new Face(u, side, depth, height),
                    new Face(u + depth, side, width, height),
                    new Face(u + depth + width, side, depth, height),
                    new Face(u + 2 * depth + width, side, width, height));
        }
    }

    private static final List<Box> NATO_NEAR = nato(true), NATO_FAR = nato(false);
    private static final List<Box> EDC_NEAR = edc(true), EDC_FAR = edc(false);

    private SoldierShape() {}

    static List<Box> of(Faction faction, Detail detail) {
        boolean near = detail == Detail.NEAR;
        return switch (faction) {
            case NATO -> near ? NATO_NEAR : NATO_FAR;
            case EDC -> near ? EDC_NEAR : EDC_FAR;
        };
    }

    /** Path inside the brokenaccord namespace. */
    static String texture(Faction faction) {
        return "textures/entity/brokenaccord_soldiers/hd1/" + faction.name().toLowerCase(Locale.ROOT) + ".png";
    }

    /** High-cut helmet, night vision mount, headset, slim plate carrier, small assault pack and antenna. */
    private static List<Box> nato(boolean near) {
        List<Box> out = person(near);
        out.add(box(Limb.HEAD, 32, 0, -4, -8.75F, -4, 8, 4, 8).grow(0.75F, 0.75F, 0.75F)); // Helmet
        out.add(box(Limb.HEAD, 24, 0, -1, -8.2F, -6.2F, 2, 2, 2)); // Night vision mount
        both(out, box(Limb.HEAD, 0, 0, -5.3F, -4.9F, -1.5F, 1, 3, 3)); // Headset
        out.add(box(Limb.BODY, 0, 32, -4, 1, -2, 8, 9, 4).grow(0.3F, 0, 0.7F)); // Plate carrier
        out.add(box(Limb.BODY, 24, 32, -3, 1.5F, 2.5F, 6, 7, 3)); // Assault pack
        // Stops below the helmet, so a turning head does not cut through it.
        out.add(box(Limb.BODY, 56, 16, 2, -4, 4.4F, 1, 6, 1).grow(-0.25F, 0, -0.25F));
        both(out, box(Limb.RIGHT_LEG, 42, 32, -2, 9, -3, 4, 3, 5).grow(0.15F, 0, 0.15F)); // Boots
        if (!near) {
            out.add(box(Limb.BODY, 24, 45, -3.5F, 6, -3.6F, 7, 3, 1)); // All three magazine pouches in one
            return List.copyOf(out);
        }

        both(out, box(Limb.HEAD, 0, 52, -5.35F, -6.6F, -2.5F, 1, 1, 5).grow(-0.15F, -0.1F, 0)); // Helmet rails
        out.add(box(Limb.HEAD, 12, 52, -1.5F, -7.8F, 4.5F, 3, 2, 1).grow(0, 0, -0.15F)); // Battery pouch
        out.add(box(Limb.HEAD, 32, 12, -4, -4, -4.4F, 8, 2, 1).grow(0.15F, 0, 0)); // Ballistic glasses
        out.add(box(Limb.HEAD, 20, 52, 4, -2.6F, -4.9F, 1, 1, 4).grow(-0.3F, -0.3F, 0)); // Boom microphone

        both(out, box(Limb.BODY, 46, 52, -3.4F, 0.05F, -2, 2, 1, 4).grow(0, 0, 0.65F)); // Shoulder straps
        out.add(box(Limb.BODY, 56, 0, -3.4F, 6, -3.6F, 2, 3, 1)); // Magazine pouches
        out.add(box(Limb.BODY, 56, 0, -1, 6, -3.6F, 2, 3, 1));
        out.add(box(Limb.BODY, 56, 0, 1.4F, 6, -3.6F, 2, 3, 1));
        out.add(box(Limb.BODY, 30, 52, 2.1F, 1.7F, -3.5F, 2, 3, 1)); // Radio
        out.add(box(Limb.BODY, 36, 52, -2, 4.9F, 5.2F, 4, 3, 1)); // Pack pocket
        both(out, box(Limb.BODY, 42, 41, -4.6F, 4, 3, 2, 4, 2)); // Pack side pouches
        out.add(box(Limb.BODY, 12, 55, -1.5F, 10, 2.2F, 3, 2, 1)); // First aid pouch
        out.add(box(Limb.RIGHT_LEG, 32, 0, -2.9F, 1, -1.5F, 1, 4, 3)); // Holster
        return List.copyOf(out);
    }

    /** Brimmed helmet with raised goggles, neck guard, shoulder armor, deep pouches, tall rucksack and bedroll. */
    private static List<Box> edc(boolean near) {
        List<Box> out = person(near);
        out.add(box(Limb.HEAD, 32, 0, -4, -8.6F, -4, 8, 4, 8).grow(0.6F, 0.6F, 0.6F)); // Helmet
        out.add(box(Limb.HEAD, 0, 54, -4, -5.1F, -4, 8, 1, 8).grow(1.6F, 0, 1.6F)); // Brim
        out.add(box(Limb.HEAD, 42, 46, -4, -4.1F, 3.7F, 8, 3, 1).grow(0.5F, 0, 0)); // Neck guard
        out.add(box(Limb.BODY, 0, 32, -4, 1, -2, 8, 9, 4).grow(0.3F, 0, 0.5F)); // Flak vest
        both(out, box(Limb.BODY, 48, 40, -3.6F, 6.2F, -4.1F, 3, 4, 2).grow(0, 0, -0.2F)); // Twin magazine pouches
        out.add(box(Limb.BODY, 24, 32, -4, -0.5F, 2.3F, 8, 10, 4)); // Rucksack
        out.add(box(Limb.BODY, 32, 54, -5, 9.4F, 2.6F, 10, 3, 3)); // Bedroll
        both(out, box(Limb.RIGHT_ARM, 48, 32, -3, -2, -2, 4, 4, 4).grow(0.35F, 0.35F, 0.35F)); // Shoulder armor
        if (!near) return List.copyOf(out);

        out.add(box(Limb.HEAD, 24, 0, -2, -9.7F, -2, 4, 1, 4).grow(1, 0, 1)); // Rounded crown
        out.add(box(Limb.HEAD, 32, 12, -3, -8, -5.4F, 6, 2, 1)); // Raised goggles
        both(out, box(Limb.HEAD, 0, 0, -4.7F, -4.2F, -1.2F, 1, 3, 3).grow(0, 0, 0.4F)); // Ear guards

        out.add(box(Limb.BODY, 56, 0, -3.7F, 2.2F, -3.5F, 2, 3, 1)); // Chest pouch
        out.add(box(Limb.BODY, 56, 50, 1.9F, 2.2F, -3.5F, 2, 3, 1)); // Radio
        out.add(box(Limb.BODY, 42, 50, -3, 5.6F, 6.1F, 6, 3, 1)); // Rucksack pocket
        both(out, box(Limb.BODY, 0, 54, -4.9F, 3.4F, 2.9F, 1, 5, 3)); // Rucksack side pockets

        both(out, box(Limb.RIGHT_LEG, 24, 46, -2, 9, -3, 4, 3, 5).grow(0.15F, 0, 0.15F)); // Boots
        out.add(box(Limb.LEFT_LEG, 24, 54, 1.9F, 1, -1.5F, 1, 4, 3)); // Thigh bag
        return List.copyOf(out);
    }

    /**
     * The human body, at the same UV position for both sides. The belt and knee pads are also painted on the
     * body and legs, which is all FAR shows of them.
     */
    private static List<Box> person(boolean near) {
        List<Box> out = new ArrayList<>();
        out.add(box(Limb.HEAD, 0, 0, -4, -8, -4, 8, 8, 8));
        // Slightly larger than the legs, which it overlaps when the gait lowers the upper body.
        out.add(box(Limb.BODY, 16, 16, -4, 0, -2, 8, 12, 4).grow(0.1F, 0, 0.1F));
        both(out, box(Limb.RIGHT_ARM, 40, 16, -3, -2, -2, 4, 12, 4));
        both(out, box(Limb.RIGHT_LEG, 0, 16, -2, 0, -2, 4, 12, 4));
        if (near) {
            out.add(box(Limb.BODY, 0, 45, -4, 10, -2, 8, 2, 4).grow(0.4F, 0, 0.4F));
            both(out, box(Limb.RIGHT_LEG, 50, 12, -2, 4, -2.6F, 4, 3, 1));
        }
        return out;
    }

    private static Box box(Limb limb, int u, int v, float x, float y, float z, int width, int height, int depth) {
        return new Box(limb, u, v, x, y, z, width, height, depth, 0, 0, 0, false);
    }

    private static void both(List<Box> out, Box right) {
        out.add(right);
        out.add(right.mirrored());
    }
}
