package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import dev.ryanhcode.sable.compatibility.SableIrisCompat;
import dev.ryanhcode.sable.sublevel.render.dispatcher.VanillaSubLevelRenderDispatcher;
import net.fireboy.aerocloakingcore.network.CloakingClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Draws Surface Alpha terrain and block-atlas models through supported Iris programs. */
public final class IrisNativeAlphaTerrain {
    private static final String CUTOUT = "AeroCloakNativeCutout";
    private static final String OPAQUE_THRESHOLD = "AeroCloakOpaqueThreshold";
    public static final String FRAGMENT_NOISE = "fract(52.9829189 * fract("
            + "dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))))";
    private static final float REVEAL_TRANSITION = 0.06F;
    private static final Map<ShaderInstance, Program> PROGRAMS = new WeakHashMap<>();
    private static boolean drawing;
    private static boolean nativePassSeen;
    private static boolean nativePassAvailable;

    private IrisNativeAlphaTerrain() {
    }

    public static boolean isDrawing() {
        return drawing;
    }

    static void beginFrame() {
        nativePassAvailable = nativePassSeen;
        nativePassSeen = false;
    }

    public static float opaqueThreshold(RenderType layer, float strength) {
        if (!nativePassAvailable || strength <= 0.0001F || strength >= REVEAL_TRANSITION
                || !IrisCloakCompat.canQueueAlpha() || IrisCloakCompat.isReplayingAlpha()
                || !isModelLayer(layer)) {
            return 0.0F;
        }
        float t = strength / REVEAL_TRANSITION;
        float translucentShare = t * t * (3.0F - 2.0F * t);
        // Only pixels below this threshold use the translucent shader. Budget
        // the transparency over those pixels so average visibility is 1 - strength.
        return strength + (1.0F - strength) * translucentShare;
    }

    /**
     * Iris has already converted legacy fragment outputs to named variables.
     * Only wrap known layouts, since other packs can use these slots for
     * unrelated material data or use a different alpha representation.
     */
    public static String patchFragment(String source, int mainStart, int mainEnd) {
        for (Profile profile : Profile.values()) {
            if (profile.matches(source)) {
                return source.substring(0, mainStart)
                        + "void aeroCloakPackMain() {" + source.substring(mainEnd)
                        + "\nuniform float " + profile.uniform + ";\n"
                        + "uniform float " + CUTOUT + ";\n"
                        + "uniform float " + OPAQUE_THRESHOLD + ";\n"
                        + "void main() {\n"
                        + "    if (" + OPAQUE_THRESHOLD + " > 0.0 && " + FRAGMENT_NOISE
                        + " >= " + OPAQUE_THRESHOLD + ") discard;\n"
                        + "    aeroCloakPackMain();\n"
                        + "    if (" + profile.uniform + " > 0.0) {\n"
                        + "        float aeroOpacity = 1.0 - " + profile.uniform + ";\n"
                        + profile.fade + "\n"
                        + "    }\n"
                        + "}\n";
            }
        }
        return source;
    }

    static void render(ShaderInstance shader, List<DeferredSubLevelAlphaRender> queue) {
        Program program = PROGRAMS.computeIfAbsent(shader, IrisNativeAlphaTerrain::findProgram);
        if (program.profile == null || GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM) != shader.getId()
                || GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING)
                        == Minecraft.getInstance().getMainRenderTarget().frameBufferId
                || !program.profile.hasCompatibleBlend()) {
            return;
        }
        nativePassSeen = program.opaqueThresholdLocation >= 0;
        if (queue.isEmpty() && !IrisSurfaceAlphaBuffers.hasDraws()) {
            return;
        }

        List<DeferredSubLevelAlphaRender> nativeLayers = new ArrayList<>();
        for (DeferredSubLevelAlphaRender deferred : queue) {
            var ship = deferred.renderData().getSubLevel();
            if (isModelLayer(deferred.renderType())
                    && CloakingClient.getWorldAlphaRenderMode(ship).usesSurfaceDepthPrepass()) {
                nativeLayers.add(deferred);
            }
        }
        if (nativeLayers.isEmpty() && !IrisSurfaceAlphaBuffers.hasDraws()) {
            return;
        }

        // Solas has already drawn the water behind the hull. Replace its
        // refraction data where the hull passes depth, while blending color.
        int[] previousMasks = colorMasks(program.profile.outputCount);
        boolean depthWrite = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int refractionOutput = program.profile.refractionOutput;
        boolean refractionBlended = refractionOutput >= 0 && GL30C.glIsEnabledi(GL11C.GL_BLEND, refractionOutput);
        drawing = true;
        try {
            setColorMasks(previousMasks, 0);
            RenderSystem.depthMask(true);
            draw(shader, program, nativeLayers);

            int outputs = program.profile.colorOutputs;
            if (refractionOutput >= 0) {
                if (refractionBlended) {
                    GL30C.glDisablei(GL11C.GL_BLEND, refractionOutput);
                }
                outputs |= 1 << refractionOutput;
            }
            setColorMasks(previousMasks, outputs);
            RenderSystem.depthMask(false);
            draw(shader, program, nativeLayers);
            queue.removeAll(nativeLayers);
            drawModels(shader, program);
        } finally {
            GL20C.glUniform1f(program.location, 0.0F);
            GL20C.glUniform1f(program.cutoutLocation, 0.0F);
            GL20C.glUniform1f(program.opaqueThresholdLocation, 0.0F);
            if (refractionBlended) {
                GL30C.glEnablei(GL11C.GL_BLEND, refractionOutput);
            }
            RenderSystem.depthMask(depthWrite);
            setColorMasks(previousMasks, -1);
            drawing = false;
        }
    }

    private static void drawModels(ShaderInstance shader, Program program) {
        var modelView = IrisCloakCompat.attachmentModelView();
        if (modelView == null || shader.MODEL_VIEW_MATRIX == null || !IrisSurfaceAlphaBuffers.hasDraws()) {
            return;
        }

        // A block-entity mesh already includes the ship pose and camera offset.
        // Use the camera-only view with the same shaded program as the hull.
        shader.MODEL_VIEW_MATRIX.set(modelView);
        shader.MODEL_VIEW_MATRIX.upload();
        SableIrisCompat.refreshModelMatrices(shader);
        if (shader.CHUNK_OFFSET != null) {
            shader.CHUNK_OFFSET.set(0.0F, 0.0F, 0.0F);
            shader.CHUNK_OFFSET.upload();
        }
        VanillaSubLevelRenderDispatcher.setupDynamicEffects(shader, false, true);
        RenderSystem.depthMask(true);
        int ditherLocation = GL20C.glGetUniformLocation(shader.getId(), "AeroCloakStrength");
        try {
            IrisSurfaceAlphaBuffers.renderNative(ditherLocation >= 0, (mesh, layer, opacity, dither, threshold) -> {
                setOpacity(program, layer, Math.max(0.00001F, 1.0F - opacity), threshold);
                if (ditherLocation >= 0) {
                    GL20C.glUniform1f(ditherLocation, dither);
                }
                BufferUploader.draw(mesh);
            });
        } finally {
            if (ditherLocation >= 0) {
                GL20C.glUniform1f(ditherLocation, 0.0F);
            }
        }
    }

    public static boolean isModelLayer(RenderType layer) {
        return layer == RenderType.solid() || layer == RenderType.cutout() || layer == RenderType.cutoutMipped();
    }

    private static void draw(
            ShaderInstance shader, Program program, List<DeferredSubLevelAlphaRender> layers
    ) {
        for (DeferredSubLevelAlphaRender deferred : layers) {
            var data = deferred.renderData();
            var layer = deferred.renderType();
            float strength = CloakingClient.getViewerCloakStrength(data.getSubLevel());
            setOpacity(program, layer, strength, opaqueThreshold(layer, strength));
            data.renderChunkedSubLevel(layer, shader, deferred.modelView(),
                    deferred.cameraX(), deferred.cameraY(), deferred.cameraZ());
        }
    }

    private static void setOpacity(Program program, RenderType layer, float strength, float threshold) {
        GL20C.glUniform1f(program.location, threshold == 0.0F ? strength : Math.min(1.0F, strength / threshold));
        GL20C.glUniform1f(program.cutoutLocation, layer == RenderType.solid() ? 0.0F : 0.1F);
        GL20C.glUniform1f(program.opaqueThresholdLocation, threshold);
    }

    private static Program findProgram(ShaderInstance shader) {
        for (Profile profile : Profile.values()) {
            int location = GL20C.glGetUniformLocation(shader.getId(), profile.uniform);
            if (location >= 0) {
                return new Program(profile, location, GL20C.glGetUniformLocation(shader.getId(), CUTOUT),
                        GL20C.glGetUniformLocation(shader.getId(), OPAQUE_THRESHOLD));
            }
        }
        return new Program(null, -1, -1, -1);
    }

    private static int[] colorMasks(int outputs) {
        int[] masks = new int[outputs];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var channels = stack.malloc(4);
            for (int output = 0; output < outputs; output++) {
                GL30C.glGetBooleani_v(GL11C.GL_COLOR_WRITEMASK, output, channels);
                for (int channel = 0; channel < 4; channel++) {
                    if (channels.get(channel) != 0) {
                        masks[output] |= 1 << channel;
                    }
                }
            }
        }
        return masks;
    }

    private static void setColorMasks(int[] masks, int enabledOutputs) {
        for (int output = 0; output < masks.length; output++) {
            int mask = (enabledOutputs & (1 << output)) != 0 ? masks[output] : 0;
            GL30C.glColorMaski(output, (mask & 1) != 0, (mask & 2) != 0,
                    (mask & 4) != 0, (mask & 8) != 0);
        }
    }

    private record Program(Profile profile, int location, int cutoutLocation, int opaqueThresholdLocation) {
    }

    private enum Profile {
        COMPLEMENTARY("AeroCloakComplementary", 5, 1, -1, GL11C.GL_SRC_ALPHA,
                """
                    if (iris_FragData0.a <= AeroCloakNativeCutout) discard;
                    iris_FragData0.a *= aeroOpacity;
                """),
        SOLAS("AeroCloakSolas", 3, 3, 2, GL11C.GL_SRC_ALPHA, """
                    if (iris_FragData0.a <= AeroCloakNativeCutout) discard;
                    iris_FragData0.a *= aeroOpacity;
                    iris_FragData1.a *= aeroOpacity;
                    iris_FragData2 = vec4(0.0, 0.0, 0.4, 1.0);
                """),
        PHOTON("AeroCloakPhoton", 2, 2, -1, GL11C.GL_ONE,
                """
                    if (fragment_color.a <= AeroCloakNativeCutout) discard;
                    fragment_color *= aeroOpacity;
                """);

        private final String uniform;
        private final int outputCount;
        private final int colorOutputs;
        private final int refractionOutput;
        private final int sourceBlend;
        private final String fade;

        Profile(String uniform, int outputCount, int colorOutputs, int refractionOutput,
                int sourceBlend, String fade) {
            this.uniform = uniform;
            this.outputCount = outputCount;
            this.colorOutputs = colorOutputs;
            this.refractionOutput = refractionOutput;
            this.sourceBlend = sourceBlend;
            this.fade = fade;
        }

        boolean matches(String source) {
            return switch (this) {
                case COMPLEMENTARY -> source.contains("translucentMult")
                        && source.contains("skyLightFactor") && source.contains("iris_FragData0")
                        && source.contains("iris_FragData1");
                case SOLAS -> source.contains("cloudBlendOpacity") && source.contains("vec2 refraction")
                        && source.contains("iris_FragData0") && source.contains("iris_FragData1")
                        && source.contains("iris_FragData2");
                case PHOTON -> source.contains("out vec4 fragment_color") && source.contains("out vec4 refraction_data")
                        && source.contains("water_absorption_approx") && source.contains("purkinje_shift");
            };
        }

        boolean hasCompatibleBlend() {
            for (int output = 0; output < outputCount; output++) {
                if ((colorOutputs & (1 << output)) != 0
                        && (GL11C.glGetInteger(GL20C.GL_DRAW_BUFFER0 + output) == GL11C.GL_NONE
                        || !GL30C.glIsEnabledi(GL11C.GL_BLEND, output)
                        || GL30C.glGetIntegeri(GL14C.GL_BLEND_SRC_RGB, output) != sourceBlend
                        || GL30C.glGetIntegeri(GL14C.GL_BLEND_DST_RGB, output) != GL11C.GL_ONE_MINUS_SRC_ALPHA)) {
                    return false;
                }
            }
            return true;
        }
    }
}
