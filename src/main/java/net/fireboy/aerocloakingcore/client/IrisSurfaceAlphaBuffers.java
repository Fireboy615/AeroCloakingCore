package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Keeps the original material of every buffered Surface Alpha draw until the shader pass is known. */
public final class IrisSurfaceAlphaBuffers {
    private static final ArrayDeque<Draw> QUEUE = new ArrayDeque<>();
    private static final ArrayDeque<ByteBufferBuilder> BUFFER_POOL = new ArrayDeque<>();
    private static int captureDepth;

    private IrisSurfaceAlphaBuffers() {
    }

    public static boolean isCapturing() {
        return captureDepth > 0;
    }

    static boolean hasDraws() {
        return !QUEUE.isEmpty();
    }

    static void capture(float strength, float dither, float opacity, Consumer<MultiBufferSource> render) {
        captureDepth++;
        try (var source = new Capture()) {
            render.accept(source::getBuffer);
            source.finish(strength, dither, opacity);
        } finally {
            captureDepth--;
        }
    }

    static void renderNative(boolean supportsDither, NativeDraw draw) {
        for (var iterator = QUEUE.iterator(); iterator.hasNext();) {
            Draw entry = iterator.next();
            if ((!supportsDither && entry.dither() > 0.0F) || !IrisNativeAlphaTerrain.isModelLayer(entry.layer())) {
                continue;
            }
            iterator.remove();
            try {
                draw.draw(entry.mesh(), entry.layer(), entry.opacity(), entry.dither(), entry.opaqueThreshold());
            } finally {
                release(entry.backing());
            }
        }
    }

    static void renderLate() {
        Draw entry;
        while ((entry = QUEUE.pollFirst()) != null) {
            EntityCloakRenderState.beginComposite(entry.strength(), entry.dither(), entry.opacity());
            try {
                entry.layer().draw(entry.mesh());
            } finally {
                EntityCloakRenderState.end();
                release(entry.backing());
            }
        }
    }

    static void clear() {
        Draw entry;
        while ((entry = QUEUE.pollFirst()) != null) {
            entry.mesh().close();
            release(entry.backing());
        }
    }

    private static void release(ByteBufferBuilder backing) {
        backing.discard();
        BUFFER_POOL.addFirst(backing);
    }

    @FunctionalInterface
    interface NativeDraw {
        void draw(MeshData mesh, RenderType layer, float opacity, float dither, float opaqueThreshold);
    }

    private record Draw(RenderType layer, MeshData mesh, ByteBufferBuilder backing,
                        float strength, float dither, float opacity, float opaqueThreshold) {
    }

    private static void renderOpaquePart(RenderType layer, MeshData mesh, float threshold) {
        ByteBufferBuilder backing = BUFFER_POOL.isEmpty() ? new ByteBufferBuilder(4096) : BUFFER_POOL.removeFirst();
        var previousShader = RenderSystem.getShader();
        EntityCloakRenderState.begin(threshold, CloakRenderMode.DITHER);
        try {
            // These opaque block-atlas layers use sequential indices. Duplicate
            // only their vertices so the same captured pose can draw in both passes.
            var vertices = mesh.vertexBuffer();
            long copy = backing.reserve(vertices.remaining());
            MemoryUtil.memCopy(MemoryUtil.memAddress(vertices), copy, vertices.remaining());
            layer.draw(new MeshData(backing.build(), mesh.drawState()));
        } finally {
            RenderSystem.setShader(() -> previousShader);
            EntityCloakRenderState.end();
            release(backing);
        }
    }

    private record LayerBuffer(RenderType layer, ByteBufferBuilder backing, BufferBuilder builder) {
        LayerBuffer(RenderType layer) {
            this(layer, BUFFER_POOL.isEmpty() ? new ByteBufferBuilder(4096) : BUFFER_POOL.removeFirst());
        }

        private LayerBuffer(RenderType layer, ByteBufferBuilder backing) {
            this(layer, backing, new BufferBuilder(backing, layer.mode(), layer.format()));
        }
    }

    private static final class Capture implements AutoCloseable {
        private final Map<RenderType, LayerBuffer> sharedLayers = new IdentityHashMap<>();
        private final List<LayerBuffer> buffers = new ArrayList<>();

        BufferBuilder getBuffer(RenderType layer) {
            LayerBuffer buffer = layer.canConsolidateConsecutiveGeometry()
                    ? sharedLayers.computeIfAbsent(layer, this::addLayer)
                    : addLayer(layer);
            return buffer.builder();
        }

        private LayerBuffer addLayer(RenderType layer) {
            var buffer = new LayerBuffer(layer);
            buffers.add(buffer);
            return buffer;
        }

        void finish(float strength, float dither, float opacity) {
            for (var iterator = buffers.iterator(); iterator.hasNext();) {
                LayerBuffer buffer = iterator.next();
                ByteBufferBuilder backing = buffer.backing();
                MeshData mesh = buffer.builder().build();
                if (mesh == null) {
                    release(backing);
                } else if (opacity <= 0.001F) {
                    // A fully hidden rope holder can still emit a visible
                    // strand. Keep the strand's draws without its housing depth.
                    mesh.close();
                    release(backing);
                } else {
                    if (buffer.layer().sortOnUpload()) {
                        mesh.sortQuads(backing, RenderSystem.getVertexSorting());
                    }
                    float threshold = dither == 0.0F
                            ? IrisNativeAlphaTerrain.opaqueThreshold(buffer.layer(), 1.0F - opacity) : 0.0F;
                    if (threshold > 0.0F && mesh.indexBuffer() == null) {
                        renderOpaquePart(buffer.layer(), mesh, threshold);
                    } else {
                        threshold = 0.0F;
                    }
                    QUEUE.addLast(new Draw(buffer.layer(), mesh, backing, strength, dither, opacity, threshold));
                }
                iterator.remove();
            }
        }

        @Override
        public void close() {
            for (LayerBuffer buffer : buffers) {
                // A failed renderer may have left unfinished vertex data.
                buffer.backing().close();
            }
        }
    }
}
