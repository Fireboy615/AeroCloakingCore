package net.fireboy.aerocloakingcore.client;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class AeroCloakingCoreClientConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue OVERRIDE_CLASSIC_ALPHA_WITH_SHADERS;

    static {
        var builder = new ModConfigSpec.Builder();
        OVERRIDE_CLASSIC_ALPHA_WITH_SHADERS = builder
                .comment("Render Classic Alpha as Dither on this client while an Iris shader pack is active.")
                .define("overrideClassicAlphaWithShaders", true);
        SPEC = builder.build();
    }

    private AeroCloakingCoreClientConfig() {
    }
}
