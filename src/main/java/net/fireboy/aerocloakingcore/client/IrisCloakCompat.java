package net.fireboy.aerocloakingcore.client;

import net.fireboy.aerocloakingcore.AeroCloakingCore;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;

import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;

/** Optional Iris API bridge. Query once per frame to handle shader-pack toggles. */
public final class IrisCloakCompat {
    private static BooleanSupplier shaderPackInUse;
    private static BooleanSupplier shadowPass = () -> false;
    private static boolean patched;
    private static boolean active;
    private static boolean latePassAvailable;
    private static boolean replayingAlpha;

    private IrisCloakCompat() {
    }

    public static void onFragmentPatched() {
        patched = true;
    }

    public static void beginFrame() {
        if (shaderPackInUse == null) {
            shaderPackInUse = findShaderPackQuery();
        }
        active = patched && shaderPackInUse.getAsBoolean();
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

    public static void afterComposite() {
        latePassAvailable = true;
        if (!active) {
            return;
        }
        var lightTexture = Minecraft.getInstance().gameRenderer.lightTexture();
        if (!AlphaSubLevelRenderQueue.isEmpty() || FlywheelAlphaRenderState.hasQueuedRender()
                || BlockEntityCloakRenderQueue.hasIrisAlphaQueued() || RopeCloakRenderQueue.hasQueuedAlpha()) {
            replayingAlpha = true;
            lightTexture.turnOnLightLayer();
            try {
                // Let Surface Alpha's hull occlude moving parts. Classic Alpha
                // can blend its terrain over already-drawn interior machinery.
                AlphaSubLevelRenderQueue.renderSurfaceDepthPrepass();
                FlywheelAlphaRenderState.renderQueued();
                BlockEntityCloakRenderQueue.renderIrisAlphaQueued();
                AlphaSubLevelRenderQueue.renderQueued();
                // Exterior Surface Alpha parts blend over the hull color while
                // the hull's depth still rejects parts on the inside.
                BlockEntityCloakRenderQueue.renderIrisSurfaceQueued();
                RopeCloakRenderQueue.renderQueued();
            } finally {
                lightTexture.turnOffLightLayer();
                AlphaSubLevelRenderQueue.clear();
                replayingAlpha = false;
            }
        }
        ParticleCloakRenderQueue.renderQueued(lightTexture);
        AeroCloakingCoreClient.renderPendingAlphaOutline();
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
