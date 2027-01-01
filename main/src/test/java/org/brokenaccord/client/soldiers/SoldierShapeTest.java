package org.brokenaccord.client.soldiers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.brokenaccord.client.soldiers.SoldierShape.Box;
import org.brokenaccord.client.soldiers.SoldierShape.Face;
import org.brokenaccord.client.soldiers.SoldierShape.Limb;
import org.brokenaccord.equipment.Faction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SoldierShapeTest {
    /** Two boxes may share pixels only when they are the same item. */
    private record Slot(int u, int v, int width, int height, int depth) {
        static Slot of(Box box) { return new Slot(box.u(), box.v(), box.width(), box.height(), box.depth()); }
    }

    @ParameterizedTest
    @EnumSource(Faction.class)
    void facesFitTheTextureWithoutOverlapping(Faction faction) {
        Slot[][] used = new Slot[SoldierShape.SIZE][SoldierShape.SIZE];
        for (Box box : SoldierShape.of(faction)) {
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

    /** Needs the imported PNG. A transparent pixel here would be a hole in the soldier. */
    @ParameterizedTest
    @EnumSource(Faction.class)
    void everyDrawnPixelIsPainted(Faction faction) throws IOException {
        BufferedImage skin = skin(faction);
        assertEquals(SoldierShape.SIZE, skin.getWidth());
        assertEquals(SoldierShape.SIZE, skin.getHeight());
        for (Box box : SoldierShape.of(faction)) {
            for (Face face : box.faces()) {
                for (int v = face.v(); v < face.v() + face.height(); v++) {
                    for (int u = face.u(); u < face.u() + face.width(); u++) {
                        assertEquals(255, skin.getRGB(u, v) >>> 24, "Hole at " + u + "," + v + " in " + box);
                    }
                }
            }
        }
    }

    /** The chest marks differ in shape: a hollow bar for NATO and a filled diamond for EDC. */
    @Test
    void chestMarksDifferWithoutColor() throws IOException {
        BufferedImage nato = skin(Faction.NATO), edc = skin(Faction.EDC);
        assertEquals(nato.getRGB(6, 37), nato.getRGB(9, 39));
        assertNotEquals(nato.getRGB(6, 37), nato.getRGB(7, 38));
        assertEquals(edc.getRGB(7, 36), edc.getRGB(7, 38));
        assertNotEquals(edc.getRGB(7, 36), edc.getRGB(5, 36));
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
        for (Box box : SoldierShape.of(faction)) {
            float top = box.limb().y + box.y() - box.growY();
            float bottom = box.limb().y + box.y() + box.height() + box.growY();
            assertTrue(top >= -10 && bottom <= 24, () -> "Outside the actor: " + box);
        }
    }

    @ParameterizedTest
    @EnumSource(Faction.class)
    void armsAndLegsArePaired(Faction faction) {
        List<Box> boxes = SoldierShape.of(faction);
        for (Box box : boxes) {
            if (box.limb() == Limb.LEFT_ARM || box.limb() == Limb.LEFT_LEG) assertTrue(boxes.contains(box.mirrored()));
        }
    }

    private static void assertPivot(Limb limb, String part, float x, float y) {
        assertEquals(part, limb.part);
        assertEquals(x, limb.x);
        assertEquals(y, limb.y);
    }

    private static BufferedImage skin(Faction faction) throws IOException {
        String path = "/assets/brokenaccord/" + SoldierShape.texture(faction);
        try (InputStream stream = SoldierShapeTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing " + path + ", convert it from soldier-skins-notes");
            return ImageIO.read(stream);
        }
    }
}
