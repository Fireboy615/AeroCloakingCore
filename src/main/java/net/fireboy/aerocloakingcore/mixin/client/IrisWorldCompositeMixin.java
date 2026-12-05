package net.fireboy.aerocloakingcore.mixin.client;

import net.fireboy.aerocloakingcore.client.IrisCloakCompat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draw alpha terrain over Iris's finished color frame, outside the G-buffer pass. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
public abstract class IrisWorldCompositeMixin {
    @Inject(method = "finalizeLevelRendering", at = @At("TAIL"), require = 0)
    private void aerocloakingcore$renderAlphaAfterComposite(CallbackInfo ci) {
        IrisCloakCompat.afterComposite();
    }
}
