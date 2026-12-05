package net.fireboy.aerocloakingcore.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.fireboy.aerocloakingcore.network.CloakingClient;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = LevelRenderer.class, priority = 1100)
public abstract class LevelRendererSubLevelDebugBoundsMixin {
    // Sable's F3+B handler draws world bounds, plot bounds, and the pivot marker.
    @WrapOperation(
            method = "@aerocloakingcore:sabledebugbounds",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLineBox"
                    + "(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;DDDDDDFFFF)V"),
            remap = false,
            require = 0,
            expect = 3
    )
    private void aerocloakingcore$fadeShipDebugBounds(
            PoseStack pose, VertexConsumer vertices,
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
            float red, float green, float blue, float alpha, Operation<Void> original,
            @Local SubLevel subLevel
    ) {
        if (subLevel instanceof ClientSubLevel ship) {
            if (CloakingClient.shouldHideSubLevel(ship)) {
                return;
            }
            alpha *= CloakingClient.getRenderAlpha(ship);
        }
        original.call(pose, vertices, minX, minY, minZ, maxX, maxY, maxZ, red, green, blue, alpha);
    }
}
