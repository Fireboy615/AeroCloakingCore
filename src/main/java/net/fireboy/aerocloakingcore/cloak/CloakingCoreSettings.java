package net.fireboy.aerocloakingcore.cloak;

import net.fireboy.aerocloakingcore.client.CloakRenderMode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;

/**
 * Per-cloak-system settings stored on each Cloaking Core and mirrored across
 * every core that belongs to the same connected cloak group.
 */
public record CloakingCoreSettings(
        float cloakStrength,
        CloakRenderMode renderMode,
        boolean cloakConnectedSubLevels,
        boolean cloakRopeConnectedSubLevels,
        int extraRevealBlocks,
        int revealTargetCenti,
        int fullyRevealedTargetCenti
) {
    public static final double MIN_REVEAL_GAP = 0.01;
    private static final int LEGACY_MAX_EXTRA_REVEAL_BLOCKS = 8;
    private static final int AUTOMATIC_REVEAL_TARGET = -1;

    /**
     * Normal physical connections (swivels, docking connectors, etc.) inherit
     * cloak by default. Rope propagation is opt-in because ropes can connect a
     * craft to a large/distant sublevel unexpectedly.
     */
    public static final CloakingCoreSettings DEFAULT = new CloakingCoreSettings(
            0.0F,
            CloakRenderMode.DITHER,
            true,
            false,
            0,
            AUTOMATIC_REVEAL_TARGET,
            AUTOMATIC_REVEAL_TARGET
    );

    public CloakingCoreSettings normalized() {
        return new CloakingCoreSettings(
                clamp(cloakStrength, 0.0F, 1.0F),
                renderMode == null ? CloakRenderMode.DITHER : renderMode,
                cloakConnectedSubLevels,
                cloakRopeConnectedSubLevels,
                Math.clamp(extraRevealBlocks, 0, LEGACY_MAX_EXTRA_REVEAL_BLOCKS),
                Math.max(AUTOMATIC_REVEAL_TARGET, revealTargetCenti),
                Math.max(AUTOMATIC_REVEAL_TARGET, fullyRevealedTargetCenti)
        );
    }

    public CloakingCoreSettings withCloakStrength(float value) {
        return new CloakingCoreSettings(
                value,
                renderMode,
                cloakConnectedSubLevels,
                cloakRopeConnectedSubLevels,
                extraRevealBlocks,
                revealTargetCenti,
                fullyRevealedTargetCenti
        ).normalized();
    }

    public CloakingCoreSettings withRenderMode(CloakRenderMode value) {
        return new CloakingCoreSettings(
                cloakStrength,
                value,
                cloakConnectedSubLevels,
                cloakRopeConnectedSubLevels,
                extraRevealBlocks,
                revealTargetCenti,
                fullyRevealedTargetCenti
        ).normalized();
    }

    public CloakingCoreSettings withConnectionOptions(
            boolean cloakConnectedSubLevels,
            boolean cloakRopeConnectedSubLevels
    ) {
        return new CloakingCoreSettings(
                cloakStrength,
                renderMode,
                cloakConnectedSubLevels,
                cloakRopeConnectedSubLevels,
                extraRevealBlocks,
                revealTargetCenti,
                fullyRevealedTargetCenti
        ).normalized();
    }

    public CloakingCoreSettings withRevealTarget(int targetCenti) {
        return new CloakingCoreSettings(
                cloakStrength, renderMode, cloakConnectedSubLevels, cloakRopeConnectedSubLevels,
                0, targetCenti, fullyRevealedTargetCenti
        ).normalized();
    }

    public CloakingCoreSettings withFullyRevealedTarget(int targetCenti) {
        return new CloakingCoreSettings(
                cloakStrength, renderMode, cloakConnectedSubLevels, cloakRopeConnectedSubLevels,
                extraRevealBlocks, revealTargetCenti, targetCenti
        ).normalized();
    }

    public double resolveFullyRevealedDistance(double minimum, double fullyInvisible) {
        return Math.clamp(fullyRevealedTargetCenti / 100.0, minimum,
                Math.max(minimum, fullyInvisible - MIN_REVEAL_GAP));
    }

    public double resolveRevealDistance(double minimum) {
        if (revealTargetCenti == AUTOMATIC_REVEAL_TARGET) {
            return minimum + extraRevealBlocks;
        }
        return Math.max(revealTargetCenti / 100.0, minimum);
    }

    public void write(RegistryFriendlyByteBuf buffer) {
        CloakingCoreSettings value = normalized();
        buffer.writeFloat(value.cloakStrength());
        buffer.writeVarInt(value.renderMode().ordinal());
        buffer.writeBoolean(value.cloakConnectedSubLevels());
        buffer.writeBoolean(value.cloakRopeConnectedSubLevels());
        buffer.writeVarInt(value.extraRevealBlocks());
        buffer.writeVarInt(value.revealTargetCenti());
        buffer.writeVarInt(value.fullyRevealedTargetCenti());
    }

    public static CloakingCoreSettings read(RegistryFriendlyByteBuf buffer) {
        return new CloakingCoreSettings(
                buffer.readFloat(),
                enumByOrdinal(
                        CloakRenderMode.values(),
                        buffer.readVarInt(),
                        CloakRenderMode.DITHER
                ),
                buffer.readBoolean(),
                buffer.readBoolean(),
                buffer.readVarInt(),
                buffer.readVarInt(),
                buffer.readVarInt()
        ).normalized();
    }

    public void save(CompoundTag tag) {
        CloakingCoreSettings value = normalized();
        tag.putFloat("CloakStrength", value.cloakStrength());
        tag.putString("RenderMode", value.renderMode().name());
        tag.putInt("ExtraRevealBlocks", value.extraRevealBlocks());
        tag.putInt("RevealTargetCenti", value.revealTargetCenti());
        tag.putInt("FullyRevealedTargetCenti", value.fullyRevealedTargetCenti());
        tag.putBoolean(
                "CloakConnectedSubLevels",
                value.cloakConnectedSubLevels()
        );
        tag.putBoolean(
                "CloakRopeConnectedSubLevels",
                value.cloakRopeConnectedSubLevels()
        );
    }

    public static CloakingCoreSettings load(CompoundTag tag) {
        float strength = DEFAULT.cloakStrength();

        if (tag.contains("CloakStrength")) {
            strength = tag.getFloat("CloakStrength");
        }

        // Migration from the previous Active boolean. An old disabled core
        // should load visible even if it had CloakStrength=1 stored beside it.
        if (tag.contains("Active") && !tag.getBoolean("Active")) {
            strength = 0.0F;
        }

        boolean connected = tag.contains("CloakConnectedSubLevels")
                ? tag.getBoolean("CloakConnectedSubLevels")
                : DEFAULT.cloakConnectedSubLevels();

        boolean ropes = tag.contains("CloakRopeConnectedSubLevels")
                ? tag.getBoolean("CloakRopeConnectedSubLevels")
                : DEFAULT.cloakRopeConnectedSubLevels();

        return new CloakingCoreSettings(
                strength,
                parseEnum(
                        CloakRenderMode.class,
                        tag.getString("RenderMode"),
                        DEFAULT.renderMode()
                ),
                connected,
                ropes,
                tag.getInt("ExtraRevealBlocks"),
                tag.contains("RevealTargetCenti") ? tag.getInt("RevealTargetCenti") : AUTOMATIC_REVEAL_TARGET,
                tag.contains("FullyRevealedTargetCenti") ? tag.getInt("FullyRevealedTargetCenti") : AUTOMATIC_REVEAL_TARGET
        ).normalized();
    }

    private static <T> T enumByOrdinal(T[] values, int ordinal, T fallback) {
        return ordinal >= 0 && ordinal < values.length
                ? values[ordinal]
                : fallback;
    }

    private static <E extends Enum<E>> E parseEnum(
            Class<E> type,
            String value,
            E fallback
    ) {
        if (value == null || value.isBlank()) {
            return fallback;
        }

        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
