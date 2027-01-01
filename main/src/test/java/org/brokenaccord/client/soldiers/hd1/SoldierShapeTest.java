package org.brokenaccord.client.soldiers.hd1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Box;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Detail;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Face;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Limb;
import org.brokenaccord.equipment.Faction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The image tests need the PNGs that HQ converts from soldier-skins-notes. */
class SoldierShapeTest {
    /** Image pixels per logical texture unit. */
    private static final int SCALE = 4;
    /** Positions in {@link Box#faces()}. */
    private static final int RIGHT = 2, FRONT = 3, BACK = 5;

    /** Two boxes may share pixels only when they are the same item. */
    private record Slot(int u, int v, int width, int height, int depth) {
        static Slot of(Box box) { return new Slot(box.u(), box.v(), box.width(), box.height(), box.depth()); }
    }

    @ParameterizedTest
    @EnumSource(Faction.class)
    void facesFitTheTextureWithoutOverlapping(Faction faction) {
        Slot[][] used = new Slot[SoldierShape.SIZE][SoldierShape.SIZE];
        for (Box box : all(faction)) {
            Slot slot = Slot.of(box);
            for (Face face : box.faces()) {
                assertTrue(face.u() >= 0 && face.v() >= 0 && face.u() + face.width() <= SoldierShape.SIZE
                        && face.v() + face.height() <= SoldierShape.SIZE, () -> "Outside the texture: " + box);
                for (int v = face.v(); v < face.v() + face.height(); v++) {
                    for (int u = face.u(); u < face.u() + face.width(); u++) {
                        Slot other = used[v][u];
                        assertTrue(other == null || other.equals(slot), slot + " overlaps " + other);
                        used[v][u] = slot;
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Faction.class)
    void staysWithinTheGeometryBudget(Faction faction) {
        int near = SoldierShape.of(faction, Detail.NEAR).size(), far = SoldierShape.of(faction, Detail.FAR).size();
        assertTrue(near <= 36, "Near boxes: " + near);
        assertTrue(far <= 16, "Far boxes: " + far);
    }

    /** The bare limbs must match, or a soldier would change size when the level of detail changes. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void bothLevelsHaveTheSameLimbs(Faction faction) {
        List<Box> near = SoldierShape.of(faction, Detail.NEAR), far = SoldierShape.of(faction, Detail.FAR);
        for (Limb limb : Limb.values()) assertEquals(first(near, limb), first(far, limb));
    }

    /** A transparent pixel here would be a hole in the soldier. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void everyDrawnPixelIsPainted(Faction faction) throws IOException {
        BufferedImage skin = skin(faction);
        for (Box box : all(faction)) {
            for (Face face : box.faces()) {
                Rectangle area = pixels(face);
                for (int y = area.y; y < area.y + area.height; y++) {
                    for (int x = area.x; x < area.x + area.width; x++) {
                        assertEquals(255, skin.getRGB(x, y) >>> 24, "Hole at " + x + "," + y + " in " + box);
                    }
                }
            }
        }
    }

    /** An enlarged 64 pixel skin would have one color in every unit. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void usesTheFullResolution(Faction faction) throws IOException {
        BufferedImage skin = skin(faction);
        Set<Face> faces = new HashSet<>();
        for (Box box : all(faction)) faces.addAll(box.faces());
        int units = 0, detailed = 0;
        for (Face face : faces) {
            for (int v = face.v(); v < face.v() + face.height(); v++) {
                for (int u = face.u(); u < face.u() + face.width(); u++) {
                    units++;
                    if (detailed(skin, u * SCALE, v * SCALE)) detailed++;
                }
            }
        }
        assertTrue(detailed >= units * 0.4, detailed + " of " + units + " units have finer detail");
    }

    /** The chest marks differ in shape: a hollow bar for NATO and a filled diamond for EDC. */
    @Test
    void chestMarksAreSmallAndDifferWithoutColor() throws IOException {
        BufferedImage nato = skin(Faction.NATO), edc = skin(Faction.EDC);
        Rectangle bar = mark(nato, Faction.NATO), diamond = mark(edc, Faction.EDC);
        assertTrue(bar.width >= bar.height * 2, "Not a bar: " + bar);
        assertEquals(diamond.width, diamond.height);
        for (Rectangle mark : List.of(bar, diamond)) {
            assertTrue(mark.width >= 8 && mark.width <= 12 && mark.height <= 12, "Mark size: " + mark);
        }
        assertEquals(color(Faction.NATO), nato.getRGB(bar.x, bar.y));
        assertNotEquals(color(Faction.NATO), nato.getRGB(bar.x + bar.width / 2, bar.y + bar.height / 2));
        assertNotEquals(color(Faction.EDC), edc.getRGB(diamond.x, diamond.y));
        assertEquals(color(Faction.EDC), edc.getRGB(diamond.x + diamond.width / 2, diamond.y + diamond.height / 2));
    }

    @ParameterizedTest
    @EnumSource(Faction.class)
    void marksShowFromEverySideAtBothLevels(Faction faction) throws IOException {
        BufferedImage skin = skin(faction);
        for (Detail detail : Detail.values()) {
            assertTrue(marked(skin, faction, detail, Limb.BODY, FRONT), detail + " chest");
            assertTrue(marked(skin, faction, detail, Limb.BODY, BACK), detail + " pack");
            assertTrue(marked(skin, faction, detail, Limb.HEAD, BACK), detail + " helmet");
            assertTrue(marked(skin, faction, detail, Limb.RIGHT_ARM, RIGHT), detail + " shoulder");
        }
    }

    /** The gait and rifle pose adapters and the held item layer depend on these exact values. */
    @Test
    void limbsKeepTheVanillaPivots() {
        assertPivot(Limb.HEAD, "head", 0, 0);
        assertPivot(Limb.BODY, "body", 0, 0);
        assertPivot(Limb.RIGHT_ARM, "right_arm", -5, 2);
        assertPivot(Limb.LEFT_ARM, "left_arm", 5, 2);
        assertPivot(Limb.RIGHT_LEG, "right_leg", -2, 12);
        assertPivot(Limb.LEFT_LEG, "left_leg", 2, 12);
    }

    /** Never below the feet, nor above the 34 units of the vanilla illager. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void staysWithinTheActorHeight(Faction faction) {
        for (Box box : all(faction)) {
            float top = box.limb().y + box.y() - box.growY();
            float bottom = box.limb().y + box.y() + box.height() + box.growY();
            assertTrue(top >= -10 && bottom <= 24, () -> "Outside the actor: " + box);
        }
    }

    /** Arms match. Legs may differ by one holster or bag. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void armsAndLegsArePaired(Faction faction) {
        for (Detail detail : Detail.values()) {
            List<Box> boxes = SoldierShape.of(faction, detail);
            List<Box> single = boxes.stream().filter(box -> box.limb() != Limb.HEAD && box.limb() != Limb.BODY)
                    .filter(box -> !boxes.contains(box.mirrored())).toList();
            assertTrue(single.size() <= 1, () -> "Unpaired: " + single);
            assertFalse(single.stream().anyMatch(box -> box.limb() == Limb.RIGHT_ARM || box.limb() == Limb.LEFT_ARM));
        }
    }

    private static void assertPivot(Limb limb, String part, float x, float y) {
        assertEquals(part, limb.part);
        assertEquals(x, limb.x);
        assertEquals(y, limb.y);
    }

    private static Set<Box> all(Faction faction) {
        Set<Box> boxes = new LinkedHashSet<>(SoldierShape.of(faction, Detail.NEAR));
        boxes.addAll(SoldierShape.of(faction, Detail.FAR));
        return boxes;
    }

    private static Box first(List<Box> boxes, Limb limb) {
        return boxes.stream().filter(box -> box.limb() == limb).findFirst().orElseThrow();
    }

    private static Rectangle pixels(Face face) {
        return new Rectangle(face.u() * SCALE, face.v() * SCALE, face.width() * SCALE, face.height() * SCALE);
    }

    private static boolean detailed(BufferedImage skin, int left, int top) {
        for (int y = top; y < top + SCALE; y++) {
            for (int x = left; x < left + SCALE; x++) if (skin.getRGB(x, y) != skin.getRGB(left, top)) return true;
        }
        return false;
    }

    /** The main color of the side's marks. No other item uses it. */
    private static int color(Faction faction) {
        return switch (faction) {
            case NATO -> 0xFF5585B5;
            case EDC -> 0xFFB5483E;
        };
    }

    /** Bounds of the mark on the front of the vest, which has the same place on both skins. */
    private static Rectangle mark(BufferedImage skin, Faction faction) {
        Rectangle found = bounds(skin, faction, new Face(4, 36, 8, 9));
        assertNotNull(found, faction + " has no chest mark");
        return found;
    }

    private static boolean marked(BufferedImage skin, Faction faction, Detail detail, Limb limb, int side) {
        return SoldierShape.of(faction, detail).stream().filter(box -> box.limb() == limb)
                .anyMatch(box -> bounds(skin, faction, box.faces().get(side)) != null);
    }

    private static Rectangle bounds(BufferedImage skin, Faction faction, Face face) {
        Rectangle area = pixels(face), found = null;
        for (int y = area.y; y < area.y + area.height; y++) {
            for (int x = area.x; x < area.x + area.width; x++) {
                if (skin.getRGB(x, y) != color(faction)) continue;
                Rectangle pixel = new Rectangle(x, y, 1, 1);
                found = found == null ? pixel : found.union(pixel);
            }
        }
        return found;
    }

    private static BufferedImage skin(Faction faction) throws IOException {
        String path = "/assets/brokenaccord/" + SoldierShape.texture(faction);
        try (InputStream stream = SoldierShapeTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing " + path + ", convert it from soldier-skins-notes");
            BufferedImage image = ImageIO.read(stream);
            assertEquals(SoldierShape.SIZE * SCALE, image.getWidth());
            assertEquals(SoldierShape.SIZE * SCALE, image.getHeight());
            return image;
        }
    }
}
