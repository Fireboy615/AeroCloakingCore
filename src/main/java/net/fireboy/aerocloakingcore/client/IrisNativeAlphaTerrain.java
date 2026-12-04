package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.systems.RenderSystem;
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

/** Draws solid Surface Alpha terrain through recognized Iris translucent shader outputs. */
public final class IrisNativeAlphaTerrain {
    private static final Map<ShaderInstance, Program> PROGRAMS = new WeakHashMap<>();
    private static boolean drawing;

    private IrisNativeAlphaTerrain() {
    }

    public static boolean isDrawing() {
        return drawing;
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
                        + "void main() {\n"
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
        if (queue.isEmpty()) {
            return;
        }
        Program program = PROGRAMS.computeIfAbsent(shader, IrisNativeAlphaTerrain::findProgram);
        if (program.profile == null) {
            return;
        }

        List<DeferredSubLevelAlphaRender> solidLayers = new ArrayList<>();
        for (DeferredSubLevelAlphaRender deferred : queue) {
            var ship = deferred.renderData().getSubLevel();
            if (deferred.renderType() == RenderType.solid()
                    && CloakingClient.getWorldAlphaRenderMode(ship).usesSurfaceDepthPrepass()) {
                solidLayers.add(deferred);
            }
        }
        if (solidLayers.isEmpty() || GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM) != shader.getId()
                || GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING)
                        == Minecraft.getInstance().getMainRenderTarget().frameBufferId
                || !program.profile.hasCompatibleBlend()) {
            return;
        }

        // Preserve the pack's auxiliary material/refraction buffers. The hull
        // has native shaded color and depth, without being marked as water.
        int[] previousMasks = colorMasks(program.profile.outputCount);
        boolean depthWrite = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        drawing = true;
        try {
            setColorMasks(previousMasks, 0);
            RenderSystem.depthMask(true);
            draw(shader, program.location, solidLayers);

            setColorMasks(previousMasks, program.profile.colorOutputs);
            RenderSystem.depthMask(false);
            draw(shader, program.location, solidLayers);
            queue.removeAll(solidLayers);
        } finally {
            GL20C.glUniform1f(program.location, 0.0F);
            RenderSystem.depthMask(depthWrite);
            setColorMasks(previousMasks, -1);
            drawing = false;
        }
    }

    private static void draw(
            ShaderInstance shader, int location, List<DeferredSubLevelAlphaRender> layers
    ) {
        for (DeferredSubLevelAlphaRender deferred : layers) {
            var data = deferred.renderData();
            GL20C.glUniform1f(location, CloakingClient.getViewerCloakStrength(data.getSubLevel()));
            data.renderChunkedSubLevel(RenderType.solid(), shader, deferred.modelView(),
                    deferred.cameraX(), deferred.cameraY(), deferred.cameraZ());
        }
    }

    private static Program findProgram(ShaderInstance shader) {
        for (Profile profile : Profile.values()) {
            int location = GL20C.glGetUniformLocation(shader.getId(), profile.uniform);
            if (location >= 0) {
                return new Program(profile, location);
            }
        }
        return new Program(null, -1);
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

    private record Program(Profile profile, int location) {
    }

    private enum Profile {
        COMPLEMENTARY("AeroCloakComplementary", 5, 1, GL11C.GL_SRC_ALPHA,
                "        iris_FragData0.a *= aeroOpacity;"),
        SOLAS("AeroCloakSolas", 3, 3, GL11C.GL_SRC_ALPHA,
                "        iris_FragData0.a *= aeroOpacity;\n        iris_FragData1.a *= aeroOpacity;"),
        PHOTON("AeroCloakPhoton", 2, 2, GL11C.GL_ONE,
                "        fragment_color *= aeroOpacity;");

        private final String uniform;
        private final int outputCount;
        private final int colorOutputs;
        private final int sourceBlend;
        private final String fade;

        Profile(String uniform, int outputCount, int colorOutputs, int sourceBlend, String fade) {
            this.uniform = uniform;
            this.outputCount = outputCount;
            this.colorOutputs = colorOutputs;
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
