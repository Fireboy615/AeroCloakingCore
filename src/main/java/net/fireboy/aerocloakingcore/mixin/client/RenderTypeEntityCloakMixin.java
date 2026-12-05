package net.fireboy.aerocloakingcore.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import net.fireboy.aerocloakingcore.client.EntityCloakRenderState;
import net.minecraft.client.renderer.RenderType;
import org.lwjgl.opengl.EXTBlendColor;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.system.MemoryStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(RenderType.class)
public abstract class RenderTypeEntityCloakMixin {
    @WrapOperation(method = "draw", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/BufferUploader;drawWithShader(Lcom/mojang/blaze3d/vertex/MeshData;)V"))
    private void aerocloakingcore$drawAlpha(MeshData mesh, Operation<Void> original) {
        float alpha = EntityCloakRenderState.getAlphaMultiplier();
        if (alpha >= 0.999F || EntityCloakRenderState.isDepthOnly()) {
            original.call(mesh);
            return;
        }

        RenderType layer = (RenderType) (Object) this;
        if (layer == RenderType.cutout() || layer == RenderType.cutoutMipped()) {
            // Create's kinetic fallback models use these chunk layers. Their
            // fragment shaders test texture alpha after applying ColorModulator.
            // Apply cloak opacity in the blend instead so valid texels keep
            // drawing all the way to full cloak.
            aerocloakingcore$blendCutout(mesh, original, alpha);
            return;
        }

        float[] color = RenderSystem.getShaderColor();
        float red = color[0];
        float green = color[1];
        float blue = color[2];
        float previousAlpha = color[3];
        boolean blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        RenderSystem.setShaderColor(red, green, blue, previousAlpha * alpha);
        if (!blend) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
        }
        try {
            original.call(mesh);
        } finally {
            RenderSystem.setShaderColor(red, green, blue, previousAlpha);
            if (!blend) {
                RenderSystem.disableBlend();
                RenderSystem.defaultBlendFunc();
            }
        }
    }

    @Unique
    private static void aerocloakingcore$blendCutout(MeshData mesh, Operation<Void> original, float alpha) {
        boolean blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        int srcRgb = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB);
        int dstRgb = GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB);
        int srcAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA);
        int dstAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA);
        try (var stack = MemoryStack.stackPush()) {
            var blendColor = stack.mallocFloat(4);
            GL11C.glGetFloatv(EXTBlendColor.GL_BLEND_COLOR_EXT, blendColor);
            GL14C.glBlendColor(0.0F, 0.0F, 0.0F, RenderSystem.getShaderColor()[3] * alpha);
            RenderSystem.enableBlend();
            RenderSystem.blendFuncSeparate(GL14C.GL_CONSTANT_ALPHA, GL14C.GL_ONE_MINUS_CONSTANT_ALPHA,
                    GL14C.GL_CONSTANT_ALPHA, GL14C.GL_ONE_MINUS_CONSTANT_ALPHA);
            try {
                original.call(mesh);
            } finally {
                RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
                GL14C.glBlendColor(blendColor.get(0), blendColor.get(1), blendColor.get(2), blendColor.get(3));
                if (!blend) {
                    RenderSystem.disableBlend();
                }
            }
        }
    }
}
