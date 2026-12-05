package net.fireboy.aerocloakingcore.network;

import net.fireboy.aerocloakingcore.AeroCloakingCore;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public record UpdateCloakingCoreRevealDistancePayload(
        int containerId, boolean fullyRevealed, int revealTargetCenti
) implements CustomPacketPayload {
    public static final Type<UpdateCloakingCoreRevealDistancePayload> TYPE =
            new Type<>(AeroCloakingCore.path("update_cloaking_core_reveal_distance"));

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateCloakingCoreRevealDistancePayload> STREAM_CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, UpdateCloakingCoreRevealDistancePayload::containerId,
                    ByteBufCodecs.BOOL, UpdateCloakingCoreRevealDistancePayload::fullyRevealed,
                    ByteBufCodecs.VAR_INT, UpdateCloakingCoreRevealDistancePayload::revealTargetCenti,
                    UpdateCloakingCoreRevealDistancePayload::new
            );

    @Override
    public Type<UpdateCloakingCoreRevealDistancePayload> type() {
        return TYPE;
    }
}
