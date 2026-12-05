package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.fireboy.aerocloakingcore.AeroCloakingCore;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/** Optional Iris API bridge. Query once per frame to handle shader-pack toggles. */
public final class IrisCloakCompat {
    private static BooleanSupplier shaderPackInUse;
    private static BooleanSupplier shadowPass = () -> false;
    private static boolean patched;
    private static boolean active;
    private static boolean overrideClassicAlpha;
    private static boolean latePassAvailable;
    private static boolean replayingAlpha;
    private static boolean replayingSurfaceAttachments;
    private static AttachmentView attachmentView;

    private IrisCloakCompat() {
    }

    public static void onFragmentPatched() {
        patched = true;
    }

    public static void beginFrame() {
        attachmentView = null;
        IrisNativeAlphaTerrain.beginFrame();
        if (shaderPackInUse == null) {
            shaderPackInUse = findShaderPackQuery();
        }
        boolean shaderPackEnabled = shaderPackInUse.getAsBoolean();
        active = patched && shaderPackEnabled;
        overrideClassicAlpha = shaderPackEnabled
                && AeroCloakingCoreClientConfig.OVERRIDE_CLASSIC_ALPHA_WITH_SHADERS.get();
    }

    public static CloakRenderMode applyClassicAlphaOverride(CloakRenderMode configured) {
        return overrideClassicAlpha && configured == CloakRenderMode.ALPHA ? CloakRenderMode.DITHER : configured;
    }

    public static boolean isActive() {
        return active;
    }

    public static boolean hasLateAlphaPass() {
        return active && latePassAvailable;
    }

    public static boolean canQueueAlpha() {
        return hasLateAlphaPass() && !shadowPass.getAsBoolean();
    }

    public static boolean isReplayingAlpha() {
        return replayingAlpha;
    }

    public static boolean isReplayingSurfaceAttachments() {
        return replayingSurfaceAttachments;
    }

    static void captureAttachmentView() {
        if (attachmentView == null && !replayingAlpha && canQueueAlpha()) {
            attachmentView = new AttachmentView(new Matrix4f(RenderSystem.getModelViewMatrix()),
                    new Matrix4f(RenderSystem.getProjectionMatrix()), RenderSystem.getVertexSorting());
        }
    }

    static Matrix4f attachmentModelView() {
        return attachmentView == null ? null : attachmentView.modelView();
    }

    public static void afterComposite() {
        latePassAvailable = true;
        if (!active) {
            return;
        }
        var lightTexture = Minecraft.getInstance().gameRenderer.lightTexture();
        if (!AlphaSubLevelRenderQueue.isEmpty() || FlywheelAlphaRenderState.hasQueuedRender()
                || BlockEntityCloakRenderQueue.hasIrisAlphaQueued() || RopeCloakRenderQueue.hasQueuedAlpha()) {
            var view = attachmentView;
            var viewStack = RenderSystem.getModelViewStack();
            var previousProjection = RenderSystem.getProjectionMatrix();
            var previousSorting = RenderSystem.getVertexSorting();
            if (view != null) {
                // Sable's queued poses are relative to the camera during its
                // world draw. Iris can reset the global matrices before replay.
                viewStack.pushMatrix().set(view.modelView());
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setProjectionMatrix(view.projection(), view.sorting());
            }
            replayingAlpha = true;
            try {
                lightTexture.turnOnLightLayer();
                // Let Surface Alpha's hull occlude moving parts. Classic Alpha
                // can blend its terrain over already-drawn interior machinery.
                AlphaSubLevelRenderQueue.renderSurfaceDepthPrepass();
                FlywheelAlphaRenderState.renderQueued();
                BlockEntityCloakRenderQueue.renderIrisAlphaQueued();
                AlphaSubLevelRenderQueue.renderQueued();
                // Exterior Surface Alpha parts blend over the hull color while
                // the hull's depth still rejects parts on the inside.
                replayingSurfaceAttachments = true;
                try {
                    BlockEntityCloakRenderQueue.renderIrisSurfaceQueued();
                    RopeCloakRenderQueue.renderQueued();
                } finally {
                    replayingSurfaceAttachments = false;
                }
            } finally {
                lightTexture.turnOffLightLayer();
                AlphaSubLevelRenderQueue.clear();
                IrisSurfaceAlphaBuffers.clear();
                replayingAlpha = false;
                if (view != null) {
                    viewStack.popMatrix();
                    RenderSystem.applyModelViewMatrix();
                    RenderSystem.setProjectionMatrix(previousProjection, previousSorting);
                }
            }
        }
        ParticleCloakRenderQueue.renderQueued(lightTexture);
        AeroCloakingCoreClient.renderPendingAlphaOutline();
    }

    private record AttachmentView(Matrix4f modelView, Matrix4f projection, VertexSorting sorting) {
    }

    private static BooleanSupplier findShaderPackQuery() {
        if (ModList.get() != null && ModList.get().isLoaded("iris")) {
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Object instance = api.getMethod("getInstance").invoke(null);
                shadowPass = query(instance, api.getMethod("isRenderingShadowPass"));
                return query(instance, api.getMethod("isShaderPackInUse"));
            } catch (ReflectiveOperationException | LinkageError exception) {
                AeroCloakingCore.LOGGER.warn("Could not initialize Aero Cloaking Core's Iris bridge", exception);
            }
        }
        return () -> false;
    }

    private static BooleanSupplier query(Object instance, Method method) {
        return new BooleanSupplier() {
            private boolean failed;

            @Override
            public boolean getAsBoolean() {
                if (!failed) {
                    try {
                        return (boolean) method.invoke(instance);
                    } catch (ReflectiveOperationException exception) {
                        failed = true;
                        AeroCloakingCore.LOGGER.warn("Could not query Iris {}", method.getName(), exception);
                    }
                }
                return false;
            }
        };
    }
}
