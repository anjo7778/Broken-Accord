package org.brokenaccord.trauma;

import net.neoforged.neoforge.common.ModConfigSpec;

final class TraumaConfig {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();
    private static final ModConfigSpec.BooleanValue ENABLED = BUILDER
            .comment("Show brief blood particles in private Broken Accord combat.")
            .define("enabled", true);
    private static final ModConfigSpec.IntValue INTENSITY = BUILDER
            .comment("Maximum droplets per confirmed hit.")
            .defineInRange("intensity", 8, 1, 16);
    private static final ModConfigSpec.IntValue LIFETIME = BUILDER
            .comment("Maximum lifetime in unpaused ticks.")
            .defineInRange("lifetime", 12, 2, 30);
    private static final ModConfigSpec.IntValue PER_TICK = BUILDER
            .comment("Maximum droplets admitted per server tick and spawned per client tick.")
            .defineInRange("perTick", 24, 1, 64);
    private static final ModConfigSpec.IntValue PER_SECOND = BUILDER
            .comment("Maximum droplets admitted over any 20 server ticks.")
            .defineInRange("perSecond", 96, 1, 320);
    private static final ModConfigSpec.IntValue ACTIVE = BUILDER
            .comment("Maximum live Trauma droplets in the scene.")
            .defineInRange("maxActive", 96, 1, 256);
    static final ModConfigSpec SPEC = BUILDER.build();

    static ImpactBudget.Limits read() {
        return new ImpactBudget.Limits(ENABLED.get(), INTENSITY.get(), LIFETIME.get(),
                PER_TICK.get(), PER_SECOND.get(), ACTIVE.get());
    }
}
