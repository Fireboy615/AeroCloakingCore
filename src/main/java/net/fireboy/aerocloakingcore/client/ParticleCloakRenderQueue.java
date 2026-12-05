package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

/** Captures alpha sprites in their original particle pass and blends them over the finished world. */
public final class ParticleCloakRenderQueue {
    private static final Deque<Batch> BATCHES = new ArrayDeque<>();
    private static ByteBufferBuilder storage;
    private static BufferBuilder capture;
    private static VertexBuffer drawBuffer;

    private ParticleCloakRenderQueue() {
    }

    public static void beginFrame() {
        Batch batch;
        while ((batch = BATCHES.pollFirst()) != null) {
            batch.mesh().close();
        }
        if (capture != null) {
            storage.discard();
            capture = null;
        }
    }

    public static void capture(float strength, CloakRenderMode mode, Consumer<VertexConsumer> render) {
        if (capture == null) {
            if (storage == null) {
                storage = new ByteBufferBuilder(4096);
            }
            capture = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
        }

        EntityCloakRenderState.begin(strength, mode);
        try {
            render.accept(new CloakedParticleVertexConsumer(capture, strength, mode));
        } finally {
            EntityCloakRenderState.end();
        }
    }

    public static void finishBatch() {
        if (capture == null) {
            return;
        }
        MeshData mesh = capture.build();
        capture = null;
        if (mesh != null) {
            try {
                if (mesh.drawState().indexCount() > 6) {
                    mesh.sortQuads(storage, VertexSorting.DISTANCE_TO_ORIGIN);
                }
                BATCHES.addLast(new Batch(
                        mesh, new Matrix4f(RenderSystem.getModelViewMatrix()),
                        new Matrix4f(RenderSystem.getProjectionMatrix()), DrawState.capture()
                ));
            } catch (RuntimeException | Error error) {
                mesh.close();
                throw error;
            }
        }
    }

    public static void renderQueued(LightTexture lightTexture) {
        if (BATCHES.isEmpty()) {
            return;
        }
        var shader = ParticleCloakShader.get();
        if (shader == null) {
            beginFrame();
            return;
        }
        if (drawBuffer == null) {
            drawBuffer = new VertexBuffer(VertexBuffer.Usage.DYNAMIC);
        }

        var target = Minecraft.getInstance().getMainRenderTarget();
        DrawState previous = DrawState.capture();
        boolean blendWasEnabled = GL11C.glIsEnabled(GL11C.GL_BLEND);
        boolean depthTestWasEnabled = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        boolean depthMaskWasEnabled = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int previousDepthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        int srcRgb = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB);
        int dstRgb = GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB);
        int srcAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA);
        int dstAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA);

        try {
            target.bindWrite(false);
            lightTexture.turnOnLightLayer();
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11C.GL_LEQUAL);
            RenderSystem.depthMask(false);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();

            drawBuffer.bind();
            Batch batch;
            while ((batch = BATCHES.pollFirst()) != null) {
                batch.state().apply();
                drawBuffer.upload(batch.mesh());
                drawBuffer.drawWithShader(batch.modelView(), batch.projection(), shader);
            }
        } finally {
            beginFrame();
            VertexBuffer.unbind();
            lightTexture.turnOffLightLayer();
            previous.apply();
            RenderSystem.blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (!blendWasEnabled) {
                RenderSystem.disableBlend();
            }
            if (!depthTestWasEnabled) {
                RenderSystem.disableDepthTest();
            }
            RenderSystem.depthFunc(previousDepthFunc);
            RenderSystem.depthMask(depthMaskWasEnabled);
            target.bindWrite(false);
        }
    }

    private record Batch(MeshData mesh, Matrix4f modelView, Matrix4f projection, DrawState state) {
    }

    private record DrawState(int texture, float[] color, float fogStart, float fogEnd, float[] fogColor, FogShape fogShape) {
        private static DrawState capture() {
            return new DrawState(RenderSystem.getShaderTexture(0), RenderSystem.getShaderColor().clone(),
                    RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd(),
                    RenderSystem.getShaderFogColor().clone(), RenderSystem.getShaderFogShape());
        }

        private void apply() {
            RenderSystem.setShaderTexture(0, texture);
            RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            RenderSystem.setShaderFogStart(fogStart);
            RenderSystem.setShaderFogEnd(fogEnd);
            RenderSystem.setShaderFogColor(fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
            RenderSystem.setShaderFogShape(fogShape);
        }
    }
}
