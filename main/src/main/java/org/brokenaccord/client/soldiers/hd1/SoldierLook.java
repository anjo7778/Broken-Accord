package org.brokenaccord.client.soldiers.hd1;

import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Box;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Detail;
import org.brokenaccord.client.soldiers.hd1.SoldierShape.Limb;
import org.brokenaccord.equipment.Faction;

/**
 * Baked models and texture of one side's infantry. Physical client only. Each baked root has every part that
 * {@code IllagerModel} looks up, so it can be passed straight to that class or a subclass.
 *
 * <p>Nothing here decides who is a soldier. The renderer supplies a faction confirmed by the server roster.
 */
public enum SoldierLook {
    NATO(Faction.NATO),
    EDC(Faction.EDC);

    private final Faction faction;
    private final ModelLayerLocation near, far;
    private final ResourceLocation texture;

    SoldierLook(Faction faction) {
        this.faction = faction;
        texture = ResourceLocation.fromNamespaceAndPath("brokenaccord", SoldierShape.texture(faction));
        ResourceLocation model = ResourceLocation.fromNamespaceAndPath("brokenaccord",
                "soldier_hd1_" + faction.name().toLowerCase(java.util.Locale.ROOT));
        near = new ModelLayerLocation(model, "main");
        far = new ModelLayerLocation(model, "far");
    }

    public static SoldierLook of(Faction faction) {
        return switch (faction) {
            case NATO -> NATO;
            case EDC -> EDC;
        };
    }

    public Faction faction() { return faction; }

    /** Shared by both levels of detail. */
    public ResourceLocation texture() { return texture; }

    /** Mod bus listener. Must be registered whenever a renderer calls {@link #bake} or {@link #bakeFar}. */
    public static void register(EntityRenderersEvent.RegisterLayerDefinitions event) {
        for (SoldierLook look : values()) {
            event.registerLayerDefinition(look.near, () -> look.define(Detail.NEAR));
            event.registerLayerDefinition(look.far, () -> look.define(Detail.FAR));
        }
    }

    /** The full model. Call from the renderer constructor only, then keep the result. */
    public ModelPart bake(EntityRendererProvider.Context context) {
        return context.bakeLayer(near);
    }

    /** The distant model, with the same parts and pivots. Call from the renderer constructor only. */
    public ModelPart bakeFar(EntityRendererProvider.Context context) {
        return context.bakeLayer(far);
    }

    private LayerDefinition define(Detail detail) {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        for (Limb limb : Limb.values()) {
            CubeListBuilder cubes = CubeListBuilder.create();
            for (Box box : SoldierShape.of(faction, detail)) {
                if (box.limb() != limb) continue;
                cubes.texOffs(box.u(), box.v()).mirror(box.mirror()).addBox(box.x(), box.y(), box.z(),
                        box.width(), box.height(), box.depth(),
                        new CubeDeformation(box.growX(), box.growY(), box.growZ()));
            }
            PartDefinition part = root.addOrReplaceChild(limb.part, cubes, PartPose.offset(limb.x, limb.y, 0));
            // IllagerModel requires this child. The helmet is part of the head instead.
            if (limb == Limb.HEAD) part.addOrReplaceChild("hat", CubeListBuilder.create(), PartPose.ZERO);
        }
        // Also required. A pillager never crosses its arms, so this stays empty.
        root.addOrReplaceChild("arms", CubeListBuilder.create(), PartPose.offsetAndRotation(0, 3, -1, -0.75F, 0, 0));
        // Logical size. UVs are normalized, so the 256 pixel image needs no other change.
        return LayerDefinition.create(mesh, SoldierShape.SIZE, SoldierShape.SIZE);
    }
}
