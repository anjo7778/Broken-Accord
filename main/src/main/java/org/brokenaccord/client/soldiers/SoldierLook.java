package org.brokenaccord.client.soldiers;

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
import org.brokenaccord.client.soldiers.SoldierShape.Box;
import org.brokenaccord.client.soldiers.SoldierShape.Limb;
import org.brokenaccord.equipment.Faction;

/**
 * Baked model and texture of one side's infantry. Physical client only. The baked root has every part that
 * {@code IllagerModel} looks up, so it can be passed straight to that class or a subclass.
 *
 * <p>Nothing here decides who is a soldier. The renderer supplies a faction confirmed by the server roster.
 */
public enum SoldierLook {
    NATO(Faction.NATO),
    EDC(Faction.EDC);

    private final Faction faction;
    private final ModelLayerLocation layer;
    private final ResourceLocation texture;

    SoldierLook(Faction faction) {
        this.faction = faction;
        texture = ResourceLocation.fromNamespaceAndPath("brokenaccord", SoldierShape.texture(faction));
        layer = new ModelLayerLocation(ResourceLocation.fromNamespaceAndPath("brokenaccord",
                "soldier_" + faction.name().toLowerCase(java.util.Locale.ROOT)), "main");
    }

    public static SoldierLook of(Faction faction) {
        return switch (faction) {
            case NATO -> NATO;
            case EDC -> EDC;
        };
    }

    public Faction faction() { return faction; }

    public ResourceLocation texture() { return texture; }

    /** Mod bus listener. Must be registered whenever a renderer calls {@link #bake}. */
    public static void register(EntityRenderersEvent.RegisterLayerDefinitions event) {
        for (SoldierLook look : values()) event.registerLayerDefinition(look.layer, look::define);
    }

    /** Call from the renderer constructor only, then keep the result. */
    public ModelPart bake(EntityRendererProvider.Context context) {
        return context.bakeLayer(layer);
    }

    private LayerDefinition define() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        for (Limb limb : Limb.values()) {
            CubeListBuilder cubes = CubeListBuilder.create();
            for (Box box : SoldierShape.of(faction)) {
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
        return LayerDefinition.create(mesh, SoldierShape.SIZE, SoldierShape.SIZE);
    }
}
