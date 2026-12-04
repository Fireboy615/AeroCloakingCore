package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Uses Iris's shader with the original particle sheet's textures and render state. */
public final class IrisParticleBatches {
    private static final int STRENGTH_STEPS = 32;
    private final Map<Integer, List<Consumer<VertexConsumer>>> batches = new LinkedHashMap<>();

    public void add(float strength, Consumer<VertexConsumer> render) {
        int step = Math.clamp(Math.round(strength * STRENGTH_STEPS), 1, STRENGTH_STEPS - 1);
        batches.computeIfAbsent(step, ignored -> new ArrayList<>()).add(render);
    }

    public void clear() {
        batches.clear();
    }

    public void draw() {
        if (batches.isEmpty()) {
            return;
        }
        try (ByteBufferBuilder storage = new ByteBufferBuilder(4096)) {
            for (var batch : batches.entrySet()) {
                BufferBuilder builder = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                float strength = batch.getKey() / (float) STRENGTH_STEPS;
                EntityCloakRenderState.begin(strength, CloakRenderMode.DITHER);
                try {
                    for (var render : batch.getValue()) {
                        render.accept(builder);
                    }
                    var mesh = builder.build();
                    if (mesh != null) {
                        BufferUploader.drawWithShader(mesh);
                    }
                } finally {
                    EntityCloakRenderState.end();
                }
            }
        } finally {
            clear();
        }
    }
}
