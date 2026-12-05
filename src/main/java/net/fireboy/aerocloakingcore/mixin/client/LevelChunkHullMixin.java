package net.fireboy.aerocloakingcore.mixin.client;

import net.fireboy.aerocloakingcore.network.CloakingClient;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkHullMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void aerocloakingcore$onBlockEdit(BlockPos pos, BlockState state, boolean isMoving,
                                              CallbackInfoReturnable<BlockState> cir) {
        BlockState previous = cir.getReturnValue();
        // The envelope depends only on which block positions are occupied.
        if (previous != null && previous.isAir() != state.isAir()) {
            CloakingClient.invalidateHullForChunk((LevelChunk) (Object) this);
        }
    }

    // Full chunk packets replace section data directly, bypassing setBlockState.
    @Inject(method = "replaceWithPacketData", at = @At("TAIL"))
    private void aerocloakingcore$onChunkData(CallbackInfo ci) {
        CloakingClient.invalidateHullForChunk((LevelChunk) (Object) this);
    }
}
