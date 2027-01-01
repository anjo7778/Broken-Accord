package org.brokenaccord.client.ui;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Kit;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;

/** Studio view of one soldier in a given kit, holding the real issued item. It is a sculpt, never an entity. */
final class BattleFigure {
    private BattleFigure() {}

    static final float REST_YAW = -0.3F;
    private static final float VIEW = (float) Math.toRadians(24);
    private static final float PITCH = 0.06F;
    /** Room for the figure, a held weapon and the radio antenna at any rotation. */
    private static final Vector3f HALF = new Vector3f(11.2F, 20.8F, 6);
    private static final float MIDDLE = 19.8F;

    /** Warm key from the upper left, cool fill from the right and a bright edge from behind. */
    private static BattleModel.Rig rig(Faction side) {
        Vector3f edge = side == Faction.EDC ? new Vector3f(0.62F, 0.34F, 0.28F) : new Vector3f(0.30F, 0.44F, 0.66F);
        return new BattleModel.Rig(new Vector3f(0.44F, 0.46F, 0.50F), List.of(
                new BattleModel.Lamp(new Vector3f(-0.55F, 0.62F, 0.75F), new Vector3f(0.80F, 0.72F, 0.60F)),
                new BattleModel.Lamp(new Vector3f(0.85F, 0.10F, 0.45F), new Vector3f(0.20F, 0.24F, 0.30F)),
                new BattleModel.Lamp(new Vector3f(0.55F, 0.35F, -0.80F), edge)));
    }

    static void draw(GuiGraphics g, Kit kit, ItemStack weapon, int left, int top, int right, int bottom, float yaw) {
        if (right - left < 12 || bottom - top < 24) return;
        // Measuring uses its own target, so it must finish before the stage opens.
        BattleWeaponModel.Fit fit = BattleWeaponModel.fit(g, weapon);
        boolean bow = fit != null && BattleWeaponModel.bow(weapon);
        BattleModel model = BattleOutfit.soldier(kit, fit != null && !bow ? BattleArt.Pose.RIFLE : BattleArt.Pose.RELAXED);
        float aspect = (right - left) / (float) (bottom - top);
        float distance = BattleStage.distance(HALF, 0, PITCH, VIEW, aspect);

        try (BattleStage stage = BattleStage.open(g, left, top, right, bottom, VIEW, 1, 1000)) {
            Matrix4f floor = new Matrix4f().translation(0, 0, -distance).rotateX(PITCH).translate(0, -MIDDLE, 0);
            stage.translucent();
            stage.draw(shadow(), floor);
            stage.opaque();
            Matrix4f place = new Matrix4f(floor).rotateY(yaw);
            BufferBuilder out = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            model.emit(out, rig(kit.faction()), yaw, 0, 0);
            stage.draw(out.build(), place);
            if (fit == null) return;
            // Real weapons are scaled to the figure by their measured length.
            float length = bow ? BattleArt.BOW_LENGTH / (2 * Mth.SQRT_OF_TWO * fit.half().x)
                    : BattleArt.RIFLE_LENGTH / (2 * fit.half().x);
            if (fit.grip() != null) length = Math.min(length, BattleArt.RIFLE_FRONT / (fit.half().x - fit.grip().x));
            Matrix4f mount = bow ? BattleArt.bowMount()
                    : BattleArt.rifleMount(fit.grip() == null ? null : new Vector2f(fit.grip()).mul(length));
            BattleWeaponModel.draw(weapon, fit, new Matrix4f(place).mul(mount).scale(length));
        }
    }

    /** Soft contact shadow under the boots. */
    private static MeshData shadow() {
        BufferBuilder out = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);
        out.addVertex(0, -0.15F, 0).setColor(0xB0000000);
        for (int i = 0; i <= 32; i++) {
            float angle = i * Mth.TWO_PI / 32;
            out.addVertex(11 * Mth.cos(angle), -0.15F, 8 * Mth.sin(angle)).setColor(0);
        }
        return out.build();
    }
}
