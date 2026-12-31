package org.brokenaccord.integration;

import java.util.HashSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.village.VillageBlueprint.Material;

/** Check the actual server registry without placing any blocks or loading a blueprint. */
@EventBusSubscriber(modid = "brokenaccord")
public final class VillageRegistryCheck {
    private static boolean checked;

    private VillageRegistryCheck() {}

    @SubscribeEvent
    public static void check(ServerTickEvent.Post event) {
        if (checked) return;
        var ids = new HashSet<ResourceLocation>();
        for (Material material : Material.values()) {
            var id = ResourceLocation.parse(material.blockId());
            if (!id.getNamespace().equals("minecraft") || !ids.add(id)
                    || !BuiltInRegistries.BLOCK.containsKey(id)
                    || BuiltInRegistries.BLOCK.get(id).defaultBlockState().isAir()) {
                throw new IllegalStateException("Invalid or duplicate village block " + id);
            }
        }
        checked = true;
        System.out.println("BA_VILLAGE_REGISTRY PASS materials=" + ids.size());
    }
}
