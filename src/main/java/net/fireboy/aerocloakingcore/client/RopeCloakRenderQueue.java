package net.fireboy.aerocloakingcore.client;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;

import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.math.OrientedBoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.content.blocks.rope.RopeStrandHolderBehavior;
import dev.simulated_team.simulated.content.blocks.rope.strand.client.ClientLevelRopeManager;
import dev.simulated_team.simulated.content.blocks.rope.strand.client.ClientRopePoint;
import dev.simulated_team.simulated.content.blocks.rope.strand.client.ClientRopeStrand;
import dev.simulated_team.simulated.util.SimMathUtils;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import net.createmod.catnip.render.CachedBuffers;
import net.createmod.catnip.render.SuperByteBuffer;

import net.fireboy.aerocloakingcore.cloak.RopeCloakBehavior;
import net.fireboy.aerocloakingcore.network.CloakingClient;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.Mth;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Direction-independent cloak rendering for Simulated rope strands.
 *
 * Simulated normally renders a rope from the block entity that owns/started
 * the connection. That means the whole strand accidentally inherits that one
 * block entity's cloak state. This queue instead resolves both physical rope
 * endpoints and applies cloak strength along the strand itself.
 */
public final class RopeCloakRenderQueue {

    private static final int BUFFER_SIZE = 262_144;
    private static final double ENDPOINT_QUERY_RADIUS = 2.5;
    private static final int ENDPOINT_HOLDER_SEARCH_RADIUS = 2;
    private static final double OCCLUSION_LEVEL_DISCOVERY_RADIUS = 1024.0;

    /** Exact half-width of Simulated's rope model: 3 pixels wide = 3/16 block. */
    private static final float ROPE_HALF_WIDTH = 3.0F / 32.0F;

    /** Half-width of Simulated's 4-pixel rope knot model. */
    private static final float KNOT_HALF_WIDTH = 1.0F / 8.0F;

    /**
     * A shader-independent depth-only proxy used by OCCLUDED_ONLY.
     *
     * The previous attempts replayed Simulated's textured block-model rope.
     * That meant the mask still passed through the solid block shader and its
     * cloak/discard state. At full cloak the visible rope could disappear before
     * a useful depth fragment was ever written. This proxy uses only
     * POSITION_COLOR and DEPTH_WRITE, so cloak alpha/dither cannot affect it.
     */
    private static final RenderType ENTITY_OCCLUSION_DEPTH_TYPE =
            RenderType.create(
                    "aerocloakingcore_rope_entity_occlusion_proxy",
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.TRIANGLE_STRIP,
                    BUFFER_SIZE,
                    false,
                    false,
                    RenderType.CompositeState.builder()
                            .setShaderState(RenderStateShard.POSITION_COLOR_SHADER)
                            .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                            .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                            .setCullState(RenderStateShard.NO_CULL)
                            .setWriteMaskState(RenderStateShard.DEPTH_WRITE)
                            .setOutputState(RenderStateShard.MAIN_TARGET)
                            .createCompositeState(false)
            );

    private static final List<DeferredRope> ALPHA_QUEUE = new ArrayList<>();

    /**
     * Persistent rope strands used by OCCLUDED_ONLY.
     *
     * The visual rope/block-entity renderer is not a reliable lifetime source:
     * once a ship reaches full cloak that renderer may stop running entirely.
     * Keeping the actual ClientRopeStrand here means the invisible rope remains
     * available to the late depth mask for as long as Simulated still owns it.
     */
    private static final Map<UUID, TrackedRopeOccluder> ENTITY_OCCLUSION_ROPES =
            new LinkedHashMap<>();

    /** Client levels whose Simulated rope managers we have encountered. */
    private static final Set<Level> ENTITY_OCCLUSION_LEVELS =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private static Level trackedRootLevel;
    private static float currentPartialTick;

    /**
     * Nearby Sable sublevels do not need to be rediscovered multiple times
     * per frame. Keep registered levels/strands current each frame, but only
     * refresh the 1024-block spatial discovery once every ten render frames.
     * Root-level/world changes force immediate rediscovery.
     */
    private static final int LEVEL_DISCOVERY_INTERVAL_FRAMES = 10;
    private static int framesUntilLevelDiscovery;

    /**
     * Scratch registry reused instead of allocating a LinkedHashMap for every
     * render frame. Rendering, rope registration and refresh run on the client
     * render thread and never iterate this scratch map externally.
     */
    private static final Map<UUID, TrackedRopeOccluder> REFRESHED_ROPES =
            new LinkedHashMap<>();

    private static final ThreadLocal<ArrayDeque<BufferSlot>> BUFFER_POOL =
            ThreadLocal.withInitial(ArrayDeque::new);

    /**
     * Visible rope geometry and the OCCLUDED_ONLY depth proxy both need
     * Simulated's interpolated rope positions and segment orientations.
     * Reuse that work within a render frame, but never across frames: rope
     * physics and moving sublevel poses may change every frame.
     */
    private static final Map<ClientRopeStrand, CachedRopePoints> FRAME_ROPE_POINTS =
            new IdentityHashMap<>();

    /**
     * Discover the physical remote holder once, not on every render of every
     * strand. The cached BLOCK ENTITY is only an identity hint: its current
     * attachment point and its ship's render pose are checked every frame.
     * A periodic real search still handles newly attached/replaced holders.
     */
    private static final Map<ClientRopeStrand, CachedRemoteHolder> REMOTE_HOLDER_CACHE =
            new IdentityHashMap<>();
    private static final int REMOTE_HOLDER_RESCAN_FRAMES = 12;
    private static final int REMOTE_HOLDER_IDLE_FRAMES = 120;
    private static long ropeRenderFrame;

    private RopeCloakRenderQueue() {
    }

    public static void beginFrame(float partialTick) {
        ALPHA_QUEUE.clear();
        FRAME_ROPE_POINTS.clear();
        currentPartialTick = partialTick;
        ropeRenderFrame++;
        // Remove holders for strands that stopped being rendered (destroyed
        // ropes, unloaded chunks and detached ships) without per-frame scans.
        if (ropeRenderFrame % 60 == 0) {
            REMOTE_HOLDER_CACHE.values().removeIf(
                    cached -> ropeRenderFrame - cached.lastUsedFrame
                            > REMOTE_HOLDER_IDLE_FRAMES
            );
        }

        Minecraft minecraft = Minecraft.getInstance();
        Level rootLevel = minecraft.level;

        if (rootLevel != trackedRootLevel) {
            REMOTE_HOLDER_CACHE.clear();
            ENTITY_OCCLUSION_ROPES.clear();
            ENTITY_OCCLUSION_LEVELS.clear();
            REFRESHED_ROPES.clear();
            framesUntilLevelDiscovery = 0;
            trackedRootLevel = rootLevel;
        }

        if (rootLevel != null) {
            ENTITY_OCCLUSION_LEVELS.add(rootLevel);
        }

        refreshEntityOcclusionRopes();
    }

    /**
     * @return true when Aero Cloaking Core handled the rope and Simulated's
     * normal whole-rope render should be cancelled.
     */
    public static boolean handle(
            SmartBlockEntity blockEntity,
            RopeStrandHolderBehavior ropeHolder,
            float partialTick,
            PoseStack poseStack
    ) {
        if (!ropeHolder.ownsRope()) {
            return false;
        }

        ClientRopeStrand strand = ropeHolder.getClientStrand();
        if (strand == null || strand.getPoints().size() <= 1) {
            return false;
        }

        var profiler = Minecraft.getInstance().getProfiler();
        profiler.push("aero_rope_endpoint_lookup");
        EndpointState endpoints;
        try {
            endpoints = resolveEndpointState(
                    blockEntity,
                    ropeHolder,
                    strand,
                    partialTick
            );
        } finally {
            profiler.pop();
        }

        if (endpoints == null || endpoints.maxStrength() <= 0.001F) {
            return false;
        }

        // Fallback registration for render paths that do reach Simulated's rope
        // renderer. BlockEntityRenderDispatcherCloakMixin also registers earlier
        // so full-cloak BE deferral/skips cannot make the rope disappear from
        // the entity mask. The identity set makes this call idempotent.
        queueEntityOcclusionDepth(blockEntity, ropeHolder, partialTick);

        if (endpoints.requiresLateAlphaPass()) {
            ALPHA_QUEUE.add(new DeferredRope(
                    blockEntity,
                    ropeHolder,
                    partialTick,
                    copyPoseStack(poseStack),
                    endpoints
            ));
        } else {
            renderRope(
                    blockEntity,
                    ropeHolder,
                    partialTick,
                    poseStack,
                    endpoints,
                    false
            );
        }

        return true;
    }

    /**
     * Registers a physical rope for the OCCLUDED_ONLY entity mask.
     *
     * This is intentionally callable before the rope's visual renderer. Fully
     * cloaked rope-holder block entities can be deferred or skipped by the
     * normal cloak path, but the rope must still exist as invisible occlusion
     * geometry.
     */
    public static void queueEntityOcclusionDepth(
            SmartBlockEntity blockEntity,
            RopeStrandHolderBehavior ropeHolder,
            float partialTick
    ) {
        if (!CloakingClient.usesEntityOcclusionMask()
                || blockEntity == null
                || ropeHolder == null
                || !ropeHolder.ownsRope()) {
            return;
        }

        Level level = blockEntity.getLevel();
        ClientRopeStrand strand = ropeHolder.getClientStrand();

        if (level == null || strand == null || strand.getPoints().size() <= 1) {
            return;
        }

        currentPartialTick = partialTick;
        ENTITY_OCCLUSION_LEVELS.add(level);
        ENTITY_OCCLUSION_ROPES.put(
                strand.getUuid(),
                new TrackedRopeOccluder(level, strand)
        );
    }

    /**
     * Refreshes the persistent registry from Simulated's real rope managers.
     * A strand therefore stays registered even on frames where its holder block
     * entity is fully cloaked and never reaches its visual renderer. Destroyed
     * ropes disappear as soon as their manager no longer contains them.
     */
    private static void refreshEntityOcclusionRopes() {
        if (!CloakingClient.usesEntityOcclusionMask()) {
            ENTITY_OCCLUSION_ROPES.clear();
            REFRESHED_ROPES.clear();
            return;
        }

        REFRESHED_ROPES.clear();

        /*
         * Discover nearby client sublevel Levels directly from Sable instead
         * of waiting for one of their block entities to render. This covers
         * joining a world while a ship/rope is already 100% cloaked.
         */
        Minecraft minecraft = Minecraft.getInstance();
        Level rootLevel = minecraft.level;
        if (rootLevel != null && framesUntilLevelDiscovery-- <= 0) {
            framesUntilLevelDiscovery = LEVEL_DISCOVERY_INTERVAL_FRAMES - 1;

            Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
            double radius = OCCLUSION_LEVEL_DISCOVERY_RADIUS;
            AABB query = new AABB(
                    camera.x - radius,
                    camera.y - radius,
                    camera.z - radius,
                    camera.x + radius,
                    camera.y + radius,
                    camera.z + radius
            );

            for (SubLevel subLevel : Sable.HELPER.getAllIntersecting(
                    rootLevel,
                    new BoundingBox3d(query)
            )) {
                if (subLevel instanceof ClientSubLevel clientSubLevel
                        && !clientSubLevel.isRemoved()) {
                    ENTITY_OCCLUSION_LEVELS.add(clientSubLevel.getLevel());
                }
            }
        }

        for (Level level : ENTITY_OCCLUSION_LEVELS) {
            if (level == null) {
                continue;
            }

            ClientLevelRopeManager manager = ClientLevelRopeManager.getOrCreate(level);
            for (ClientRopeStrand strand : manager.getAllStrands()) {
                if (strand == null || strand.getPoints().size() <= 1) {
                    continue;
                }

                UUID id = strand.getUuid();
                TrackedRopeOccluder existing = ENTITY_OCCLUSION_ROPES.get(id);
                // Most ropes persist unchanged across thousands of frames.
                // Reuse their tracked record rather than allocating a new
                // one every frame when both owner level and strand are stable.
                REFRESHED_ROPES.put(
                        id,
                        existing != null
                                && existing.level() == level
                                && existing.strand() == strand
                                ? existing
                                : new TrackedRopeOccluder(level, strand)
                );
            }
        }

        // Preserve a strand discovered directly from a holder this frame even
        // if Simulated has not exposed it through the manager iterator yet.
        for (Map.Entry<UUID, TrackedRopeOccluder> entry
                : ENTITY_OCCLUSION_ROPES.entrySet()) {
            TrackedRopeOccluder tracked = entry.getValue();
            ClientRopeStrand managerStrand =
                    ClientLevelRopeManager.getOrCreate(tracked.level())
                            .getStrand(entry.getKey());

            if (managerStrand == tracked.strand()) {
                REFRESHED_ROPES.putIfAbsent(entry.getKey(), tracked);
            }
        }

        ENTITY_OCCLUSION_ROPES.clear();
        ENTITY_OCCLUSION_ROPES.putAll(REFRESHED_ROPES);
    }

    static boolean hasQueuedAlpha() {
        return !ALPHA_QUEUE.isEmpty();
    }

    public static void renderQueued() {
        if (ALPHA_QUEUE.isEmpty()) {
            return;
        }

        try {
            Minecraft.getInstance().getMainRenderTarget().bindWrite(false);

            for (DeferredRope rope : ALPHA_QUEUE) {
                renderRope(
                        rope.blockEntity(),
                        rope.ropeHolder(),
                        rope.partialTick(),
                        rope.poseStack(),
                        rope.endpoints(),
                        false
                );
            }
        } finally {
            ALPHA_QUEUE.clear();
            Minecraft.getInstance().getMainRenderTarget().bindWrite(false);
        }
    }

    public static boolean hasEntityOcclusionDepth() {
        // beginFrame() already refreshed the registry, and BER registration
        // may have added a strand since then. Another refresh here only repeats
        // Sable discovery and can invalidate the newly registered rope.
        return !ENTITY_OCCLUSION_ROPES.isEmpty();
    }

    /**
     * Replays handled rope geometry into depth only for the late entity mask.
     *
     * <p>Unlike the visible rope pass, this deliberately does not skip segments
     * whose cloak strength reached 1.0. The physical rope remains an occluder
     * even when its colour is completely invisible.</p>
     */
    public static void renderEntityOcclusionDepthPrepass() {
        if (ENTITY_OCCLUSION_ROPES.isEmpty()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        Vec3 cameraPosition = minecraft.gameRenderer.getMainCamera().getPosition();

        BufferSlot slot = acquireBuffer();
        var profiler = minecraft.getProfiler();
        try {
            VertexConsumer consumer = slot.source.getBuffer(ENTITY_OCCLUSION_DEPTH_TYPE);
            profiler.push("aero_rope_depth_geometry");
            try {
                for (TrackedRopeOccluder rope : ENTITY_OCCLUSION_ROPES.values()) {
                    ClientRopeStrand strand = rope.strand();
                    if (strand == null || strand.getPoints().size() <= 1) {
                        continue;
                    }

                    ObjectArrayList<RopeRenderPoint> points =
                            renderPointsFor(strand, currentPartialTick);

                    renderDepthProxy(points, cameraPosition, consumer);
                }
            } finally {
                profiler.pop();
            }
        } finally {
            try {
                // One private depth-proxy buffer, one flush. The old code
                // called endBatch() again after an explicit per-type flush.
                profiler.push("aero_rope_depth_flush");
                try {
                    slot.source.endBatch();
                } finally {
                    profiler.pop();
                }
            } finally {
                releaseBuffer(slot);
            }
        }
    }

    /**
     * Draws a simple prism along every physical Simulated rope segment.
     *
     * The dimensions match Simulated's rope JSON (6.5 -> 9.5 pixels) and knot
     * JSON (6 -> 10 pixels). Because this geometry is submitted through a plain
     * POSITION_COLOR depth-only RenderType, it is completely independent of the
     * rope's visible alpha/dither/cloak shader state.
     */
    private static void renderDepthProxy(
            ObjectArrayList<RopeRenderPoint> points,
            Vec3 cameraPosition,
            VertexConsumer consumer
    ) {
        if (points.size() <= 1) {
            return;
        }

        // The entire proxy can reuse one PoseStack. Each segment uses a
        // push/pop around the same transform that used to be built with a
        // brand new PoseStack (and copied Quaternionf) every iteration.
        PoseStack segmentPose = new PoseStack();
        for (int i = 1; i < points.size(); i++) {
            RopeRenderPoint point0 = points.get(i - 1);
            RopeRenderPoint point1 = points.get(i);
            double length = point1.position().distance(point0.position());

            if (length <= 1.0E-6) {
                continue;
            }

            segmentPose.pushPose();
            try {
                segmentPose.translate(
                        point0.position().x - cameraPosition.x,
                        point0.position().y - cameraPosition.y,
                        point0.position().z - cameraPosition.z
                );
                segmentPose.mulPose(point0.orientation());

                if (i > 1) {
                    LevelRenderer.addChainedFilledBoxVertices(
                            segmentPose,
                            consumer,
                            -KNOT_HALF_WIDTH,
                            -KNOT_HALF_WIDTH,
                            -KNOT_HALF_WIDTH,
                            KNOT_HALF_WIDTH,
                            KNOT_HALF_WIDTH,
                            KNOT_HALF_WIDTH,
                            1.0F, 1.0F, 1.0F, 1.0F
                    );
                }

                LevelRenderer.addChainedFilledBoxVertices(
                        segmentPose,
                        consumer,
                        -ROPE_HALF_WIDTH,
                        0.0,
                        -ROPE_HALF_WIDTH,
                        ROPE_HALF_WIDTH,
                        length,
                        ROPE_HALF_WIDTH,
                        1.0F, 1.0F, 1.0F, 1.0F
                );
            } finally {
                segmentPose.popPose();
            }
        }
    }

    private static void renderRope(
            SmartBlockEntity blockEntity,
            RopeStrandHolderBehavior ropeHolder,
            float partialTick,
            PoseStack poseStack,
            EndpointState endpoints,
            boolean depthOnly
    ) {
        Level level = blockEntity.getLevel();
        ClientRopeStrand strand = ropeHolder.getClientStrand();

        if (level == null || strand == null) {
            return;
        }

        var profiler = Minecraft.getInstance().getProfiler();
        profiler.push("aero_rope_point_build");
        ObjectArrayList<RopeRenderPoint> renderPoints;
        try {
            renderPoints = renderPointsFor(strand, partialTick);
        } finally {
            profiler.pop();
        }

        if (renderPoints.size() <= 1) {
            return;
        }

        BlockPos ownerPos = blockEntity.getBlockPos();

        Pose3dc containingPose = null;
        SubLevel containing = Sable.HELPER.getContaining(blockEntity);
        if (containing instanceof ClientSubLevel clientSubLevel) {
            containingPose = clientSubLevel.renderPose();
        }

        // Moving sublevel orientation is constant for this rope draw. Do the
        // inverse/conjugate once rather than once for each rope segment.
        Quaternionf containingInverseRotation = containingPose != null
                ? new Quaternionf(containingPose.orientation()).conjugate()
                : null;
        BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();

        // Our custom per-segment cloak renderer bypasses Dyeable Ropes'
        // original renderer mixin. Reuse its greyscale models and strand tint
        // here so a dyed strand never turns back into vanilla rope mid-fade.
        DyeableRopeCloakCompat.RopeAppearance appearance =
                DyeableRopeCloakCompat.appearance(ropeHolder);

        SuperByteBuffer middle = CachedBuffers.partialFacing(
                appearance.rope(),
                AllBlocks.ROPE.getDefaultState(),
                Direction.NORTH
        );
        SuperByteBuffer knot = CachedBuffers.partialFacing(
                appearance.knot(),
                AllBlocks.ROPE.getDefaultState(),
                Direction.NORTH
        );
        // Dyeable Ropes tints the SuperByteBuffer AFTER light() has been
        // applied. Calling color() here would get reset by a later light()
        // call during per-segment rendering.

        // Use physical rope distance rather than point index for the gradient.
        // Simulated's first segment can be shorter than the others, so an
        // index-based lerp visibly changes when the strand is created from
        // the opposite endpoint.
        double totalLength = 0.0;
        for (int i = 1; i < renderPoints.size(); i++) {
            totalLength += renderPoints.get(i).position()
                    .distance(renderPoints.get(i - 1).position());
        }

        if (totalLength <= 1.0E-6) {
            return;
        }

        double distanceFromStart = 0.0;

        profiler.push("aero_rope_visible_segments");
        poseStack.pushPose();
        try {
            for (int i = 1; i < renderPoints.size(); i++) {
                RopeRenderPoint point0 = renderPoints.get(i - 1);
                RopeRenderPoint point1 = renderPoints.get(i);

                double length = point1.position().distance(point0.position());
                double segmentT = (distanceFromStart + length * 0.5) / totalLength;
                distanceFromStart += length;

                SegmentVisual segmentVisual = endpoints.visualAt(segmentT);
                float segmentStrength = segmentVisual.logicalStrength();

                if (!depthOnly && segmentStrength >= 0.999F) {
                    continue;
                }

                // The cached world position is read-only here. Only the local
                // render-space copy and orientation copy are transformed.
                Vector3dc globalRenderPos = point0.position();
                Vector3d renderPos = new Vector3d(globalRenderPos);
                Quaternionf orientation = new Quaternionf(point0.orientation());

                if (containingPose != null) {
                    containingPose.transformPositionInverse(renderPos);
                    orientation.premul(containingInverseRotation);
                }

                poseStack.pushPose();
                try {
                    poseStack.translate(
                            renderPos.x - ownerPos.getX(),
                            renderPos.y - ownerPos.getY(),
                            renderPos.z - ownerPos.getZ()
                    );
                    poseStack.mulPose(orientation);
                    poseStack.translate(-0.5, -0.5, -0.5);

                    // Query the same block light as before without allocating
                    // a BlockPos for every rope segment.
                    lightPos.set(
                            Mth.floor(globalRenderPos.x()),
                            Mth.floor(globalRenderPos.y()),
                            Mth.floor(globalRenderPos.z())
                    );
                    int worldLight = LevelRenderer.getLightColor(level, lightPos);

                    BufferSlot slot = acquireBuffer();
                    EntityCloakRenderState.beginComposite(
                            segmentStrength,
                            segmentVisual.ditherStrength(),
                            segmentVisual.alphaMultiplier()
                    );
                    try {
                        VertexConsumer vb = slot.source.getBuffer(RenderType.solid());

                        if (i > 1) {
                            SuperByteBuffer litKnot = knot.light(worldLight);
                            if (appearance.dyed()) {
                                litKnot = litKnot.color(appearance.tint());
                            }
                            litKnot.renderInto(poseStack, vb);
                        }

                        poseStack.translate(0.0, 0.5, 0.0);
                        poseStack.scale(1.0F, (float) length, 1.0F);
                        SuperByteBuffer litMiddle = middle.light(worldLight);
                        if (appearance.dyed()) {
                            litMiddle = litMiddle.color(appearance.tint());
                        }
                        litMiddle.renderInto(poseStack, vb);
                    } finally {
                        try {
                            // Submit this segment once under its own gradient
                            // state, even if vertex generation throws.
                            slot.source.endBatch();
                        } finally {
                            EntityCloakRenderState.end();
                            releaseBuffer(slot);
                        }
                    }
                } finally {
                    poseStack.popPose();
                }
            }
        } finally {
            try {
                poseStack.popPose();
            } finally {
                profiler.pop();
            }
        }
    }

    private static EndpointState resolveEndpointState(
            SmartBlockEntity owner,
            RopeStrandHolderBehavior ownerHolder,
            ClientRopeStrand strand,
            float partialTick
    ) {
        Level ownerLevel = owner.getLevel();
        Level rootLevel = Minecraft.getInstance().level;
        List<ClientRopePoint> points = strand.getPoints();

        if (ownerLevel == null || rootLevel == null || points.size() <= 1) {
            return null;
        }

        Vector3d firstRenderedPoint = points.getFirst().renderPos(
                partialTick,
                new Vector3d()
        );
        Vector3d lastRenderedPoint = points.getLast().renderPos(
                partialTick,
                new Vector3d()
        );

        /*
         * Do not trust ClientRopeStrand.startAttachment/endAttachment here.
         * Simulated's client packet only carries each holder's BlockPos, not
         * the sublevel UUID that BlockPos belongs to.  Resolving those positions
         * through the owner's Level is therefore inherently ambiguous for
         * world<->sublevel and sublevel<->sublevel ropes.
         *
         * The owner itself is unambiguous, so anchor one rendered endpoint to
         * the owner's real holder.  Then locate the holder at the other physical
         * endpoint in the root world and nearby client sublevels.  This lets
         * both world<->sublevel gradients and sublevel<->sublevel inheritance
         * coexist without special-casing one at the expense of the other.
         */
        ResolvedAttachment ownerAttachment = resolveOwnerAttachment(
                owner,
                ownerHolder
        );

        boolean ownerIsFirst = true;
        if (ownerAttachment.hasWorldPosition()) {
            double firstError = firstRenderedPoint.distance(
                    ownerAttachment.worldPosition()
            );
            double lastError = lastRenderedPoint.distance(
                    ownerAttachment.worldPosition()
            );
            ownerIsFirst = firstError <= lastError;
        }

        Vector3dc remoteRenderedPoint = ownerIsFirst
                ? lastRenderedPoint
                : firstRenderedPoint;

        // First validate the last real remote rope holder. Its current world
        // position and sublevel cloak state are ALWAYS refreshed; only the
        // expensive search through nearby block entities is amortized.
        HolderCandidate remoteCandidate = cachedRemoteHolder(
                strand, rootLevel, owner, remoteRenderedPoint
        );

        if (remoteCandidate == null) {
            var profiler = Minecraft.getInstance().getProfiler();
            profiler.push("aero_rope_endpoint_full_search");
            try {
                remoteCandidate = findPhysicalRopeHolderEndpoint(
                        rootLevel, owner, remoteRenderedPoint
                );
            } finally {
                profiler.pop();
            }

            if (remoteCandidate != null) {
                REMOTE_HOLDER_CACHE.put(
                        strand,
                        new CachedRemoteHolder(
                                owner,
                                remoteCandidate.holder(),
                                remoteCandidate.holder().getLevel(),
                                remoteCandidate.subLevel(),
                                ropeRenderFrame
                        )
                );
            } else {
                REMOTE_HOLDER_CACHE.remove(strand);
            }
        }

        ResolvedAttachment remoteAttachment = remoteCandidate != null
                ? new ResolvedAttachment(
                        EndpointVisual.of(remoteCandidate.subLevel()),
                        remoteCandidate.worldPosition(),
                        true,
                        remoteCandidate.subLevel() != null,
                        remoteCandidate.subLevel()
                )
                : null;

        if (remoteAttachment == null) {
            ClientSubLevel fallback = findEndpointSubLevel(
                    rootLevel,
                    remoteRenderedPoint
            );
            remoteAttachment = new ResolvedAttachment(
                    EndpointVisual.of(fallback),
                    new Vector3d(remoteRenderedPoint),
                    true,
                    fallback != null,
                    fallback
            );
        }

        ResolvedAttachment firstResolved = ownerIsFirst
                ? ownerAttachment
                : remoteAttachment;
        ResolvedAttachment lastResolved = ownerIsFirst
                ? remoteAttachment
                : ownerAttachment;

        EndpointVisual firstVisual = firstResolved.visual();
        EndpointVisual lastVisual = lastResolved.visual();
        boolean firstIsSublevel = firstResolved.sublevelEndpoint();
        boolean lastIsSublevel = lastResolved.sublevelEndpoint();

        /*
         * World has no cloak technique of its own.  For a world<->sublevel
         * rope the world end remains strength 0, but it uses the connected
         * sublevel's rendering mode so the gradient is a pure alpha or pure
         * dither gradient.  Sublevel<->sublevel ropes retain independent modes
         * and the existing interpolation below is deliberately unchanged.
         */
        if (firstIsSublevel != lastIsSublevel) {
            if (firstIsSublevel) {
                lastVisual = new EndpointVisual(
                        lastVisual.strength(),
                        firstVisual.mode()
                );
            } else {
                firstVisual = new EndpointVisual(
                        firstVisual.strength(),
                        lastVisual.mode()
                );
            }
        }

        if (firstVisual.strength() <= 0.001F
                && lastVisual.strength() <= 0.001F) {
            return null;
        }

        return new EndpointState(
                firstVisual.strength(),
                lastVisual.strength(),
                firstVisual.mode(),
                lastVisual.mode(),
                CloakingClient.getRopeCloakBehavior()
        );
    }

    private static ResolvedAttachment resolveOwnerAttachment(
            SmartBlockEntity owner,
            RopeStrandHolderBehavior holder
    ) {
        SubLevel containing = Sable.HELPER.getContaining(owner);
        ClientSubLevel subLevel = containing instanceof ClientSubLevel client
                && !client.isRemoved()
                ? client
                : null;

        net.minecraft.world.phys.Vec3 localAttachment = holder.getAttachmentPoint();
        Vector3d worldPosition = toRootWorld(
                owner.getLevel(),
                subLevel,
                localAttachment
        );

        return new ResolvedAttachment(
                EndpointVisual.of(subLevel),
                worldPosition,
                true,
                subLevel != null,
                subLevel
        );
    }

    /**
     * Validate the remote block entity without scanning 125 positions per
     * candidate level or querying Sable's sublevel spatial index. This never
     * caches world positions or render modes: both can change each frame as
     * ships move, rotate or fade.
     *
     * Re-running the full search every 12 frames also catches a closer newly
     * attached rope holder, or a connection moved to another level.
     */
    private static HolderCandidate cachedRemoteHolder(
            ClientRopeStrand strand,
            Level rootLevel,
            SmartBlockEntity owner,
            Vector3dc renderedEndpoint
    ) {
        CachedRemoteHolder cached = REMOTE_HOLDER_CACHE.get(strand);
        if (cached == null || cached.owner != owner
                || ropeRenderFrame - cached.scanFrame >= REMOTE_HOLDER_RESCAN_FRAMES) {
            return null;
        }

        SmartBlockEntity remote = cached.remote;
        Level level = cached.level;
        ClientSubLevel subLevel = cached.subLevel;
        if (remote == owner || remote.isRemoved() || remote.getLevel() != level
                || (subLevel == null && level != rootLevel)
                || (subLevel != null && (subLevel.isRemoved()
                        || subLevel.getLevel() != level))
                || level.getBlockEntity(remote.getBlockPos()) != remote) {
            return null;
        }

        RopeStrandHolderBehavior holder = remote.getBehaviour(
                RopeStrandHolderBehavior.TYPE
        );
        if (holder == null || !holder.isAttached()) {
            return null;
        }

        // Owning holders expose an actual client strand. The non-owning end
        // often does not, so only reject a *known* conflicting strand here.
        ClientRopeStrand attached = holder.getClientStrand();
        if (attached != null && !strand.getUuid().equals(attached.getUuid())) {
            return null;
        }

        Vector3d worldAttachment = toRootWorld(
                level, subLevel, holder.getAttachmentPoint()
        );
        double distanceSquared = worldAttachment.distanceSquared(renderedEndpoint);
        if (distanceSquared > 25.0) {
            // The endpoint teleported/detached or the rope now connects to a
            // different holder: discover its real owner immediately.
            return null;
        }

        cached.lastUsedFrame = ropeRenderFrame;
        return new HolderCandidate(remote, subLevel, worldAttachment, distanceSquared);
    }

    /**
     * Finds the actual rope-holder block entity nearest a rendered endpoint.
     * This is intentionally based on real client block entities rather than
     * Simulated's lossy client attachment BlockPos values.
     */
    private static HolderCandidate findPhysicalRopeHolderEndpoint(
            Level rootLevel,
            SmartBlockEntity owner,
            Vector3dc renderedEndpoint
    ) {
        HolderCandidate best = findHolderInLevel(
                rootLevel,
                null,
                owner,
                renderedEndpoint
        );

        AABB query = new AABB(
                renderedEndpoint.x() - ENDPOINT_QUERY_RADIUS,
                renderedEndpoint.y() - ENDPOINT_QUERY_RADIUS,
                renderedEndpoint.z() - ENDPOINT_QUERY_RADIUS,
                renderedEndpoint.x() + ENDPOINT_QUERY_RADIUS,
                renderedEndpoint.y() + ENDPOINT_QUERY_RADIUS,
                renderedEndpoint.z() + ENDPOINT_QUERY_RADIUS
        );

        for (SubLevel candidate : Sable.HELPER.getAllIntersecting(
                rootLevel,
                new BoundingBox3d(query)
        )) {
            if (!(candidate instanceof ClientSubLevel clientSubLevel)
                    || clientSubLevel.isRemoved()) {
                continue;
            }

            HolderCandidate sublevelCandidate = findHolderInLevel(
                    clientSubLevel.getLevel(),
                    clientSubLevel,
                    owner,
                    renderedEndpoint
            );

            if (sublevelCandidate != null
                    && (best == null
                    || sublevelCandidate.distanceSquared() < best.distanceSquared())) {
                best = sublevelCandidate;
            }
        }

        return best;
    }

    private static HolderCandidate findHolderInLevel(
            Level candidateLevel,
            ClientSubLevel candidateSubLevel,
            SmartBlockEntity owner,
            Vector3dc renderedEndpoint
    ) {
        Vector3d localEndpoint = new Vector3d(renderedEndpoint);
        if (candidateSubLevel != null) {
            candidateSubLevel.renderPose().transformPositionInverse(localEndpoint);
        }

        BlockPos center = BlockPos.containing(
                localEndpoint.x,
                localEndpoint.y,
                localEndpoint.z
        );

        HolderCandidate best = null;
        BlockPos.MutableBlockPos probePos = new BlockPos.MutableBlockPos();

        for (int dx = -ENDPOINT_HOLDER_SEARCH_RADIUS;
             dx <= ENDPOINT_HOLDER_SEARCH_RADIUS;
             dx++) {
            for (int dy = -ENDPOINT_HOLDER_SEARCH_RADIUS;
                 dy <= ENDPOINT_HOLDER_SEARCH_RADIUS;
                 dy++) {
                for (int dz = -ENDPOINT_HOLDER_SEARCH_RADIUS;
                     dz <= ENDPOINT_HOLDER_SEARCH_RADIUS;
                     dz++) {
                    // 5x5x5 nearby-holder search: reuse a single probe
                    // instead of allocating 125 BlockPos objects per level.
                    probePos.setWithOffset(center, dx, dy, dz);
                    var candidateBlockEntity = candidateLevel.getBlockEntity(probePos);

                    if (!(candidateBlockEntity instanceof SmartBlockEntity smart)
                            || smart == owner) {
                        continue;
                    }

                    RopeStrandHolderBehavior holder = smart.getBehaviour(
                            RopeStrandHolderBehavior.TYPE
                    );

                    if (holder == null || !holder.isAttached()) {
                        continue;
                    }

                    net.minecraft.world.phys.Vec3 localAttachment =
                            holder.getAttachmentPoint();
                    Vector3d worldAttachment = toRootWorld(
                            candidateLevel,
                            candidateSubLevel,
                            localAttachment
                    );
                    double distanceSquared = worldAttachment.distanceSquared(
                            renderedEndpoint
                    );

                    if (best == null
                            || distanceSquared < best.distanceSquared()) {
                        best = new HolderCandidate(
                                smart,
                                candidateSubLevel,
                                worldAttachment,
                                distanceSquared
                        );
                    }
                }
            }
        }

        return best;
    }

    private static Vector3d toRootWorld(
            Level level,
            ClientSubLevel subLevel,
            net.minecraft.world.phys.Vec3 localPosition
    ) {
        if (subLevel == null) {
            return new Vector3d(
                    localPosition.x,
                    localPosition.y,
                    localPosition.z
            );
        }

        net.minecraft.world.phys.Vec3 projected =
                Sable.HELPER.projectOutOfSubLevel(level, localPosition);

        if (projected == null) {
            return new Vector3d(
                    localPosition.x,
                    localPosition.y,
                    localPosition.z
            );
        }

        return new Vector3d(projected.x, projected.y, projected.z);
    }

    private static ClientSubLevel findEndpointSubLevel(
            Level level,
            Vector3dc position
    ) {
        AABB query = new AABB(
                position.x() - ENDPOINT_QUERY_RADIUS,
                position.y() - ENDPOINT_QUERY_RADIUS,
                position.z() - ENDPOINT_QUERY_RADIUS,
                position.x() + ENDPOINT_QUERY_RADIUS,
                position.y() + ENDPOINT_QUERY_RADIUS,
                position.z() + ENDPOINT_QUERY_RADIUS
        );

        ClientSubLevel best = null;
        double bestDistanceSquared = Double.POSITIVE_INFINITY;

        for (SubLevel subLevel : Sable.HELPER.getAllIntersecting(
                level,
                new BoundingBox3d(query)
        )) {
            if (!(subLevel instanceof ClientSubLevel clientSubLevel)
                    || clientSubLevel.isRemoved()) {
                continue;
            }

            Vector3d local = new Vector3d(position);
            clientSubLevel.renderPose().transformPositionInverse(local);

            // Prefer the sublevel whose local-space endpoint is nearest to a
            // real rope holder.  If none can be found, use bounds proximity as
            // a last-resort classification only.
            HolderCandidate holder = findHolderInLevel(
                    clientSubLevel.getLevel(),
                    clientSubLevel,
                    null,
                    position
            );
            if (holder != null && holder.distanceSquared() < bestDistanceSquared) {
                best = clientSubLevel;
                bestDistanceSquared = holder.distanceSquared();
            } else if (best == null) {
                best = clientSubLevel;
            }
        }

        return best;
    }

    private static ObjectArrayList<RopeRenderPoint> renderPointsFor(
            ClientRopeStrand strand,
            float partialTick
    ) {
        CachedRopePoints cached = FRAME_ROPE_POINTS.get(strand);
        if (cached != null && Float.floatToIntBits(cached.partialTick())
                == Float.floatToIntBits(partialTick)) {
            return cached.points();
        }

        ObjectArrayList<RopeRenderPoint> points =
                buildRenderPoints(partialTick, strand.getPoints());
        FRAME_ROPE_POINTS.put(strand, new CachedRopePoints(partialTick, points));
        return points;
    }

    private static ObjectArrayList<RopeRenderPoint> buildRenderPoints(
            float partialTick,
            List<ClientRopePoint> points
    ) {
        ObjectArrayList<RopeRenderPoint> renderPoints = new ObjectArrayList<>();

        // Simulated discards duplicate leading control points. Walk past them
        // without first cloning the complete ClientRopePoint list and shifting
        // its front repeatedly; all input control points remain unchanged.
        int start = 0;
        while (start + 1 < points.size()
                && points.get(start).position().distanceSquared(
                        points.get(start + 1).position()
                ) < 1.0E-3) {
            start++;
        }

        if (points.size() - start <= 1) {
            return renderPoints;
        }

        Vector3dc pointZeroPosition = points.get(start).renderPos(
                partialTick,
                new Vector3d()
        );
        Vector3dc pointOnePosition = points.get(start + 1).renderPos(
                partialTick,
                new Vector3d()
        );

        Vector3d normal = pointOnePosition
                .sub(pointZeroPosition, new Vector3d())
                .normalize();

        Quaternionf runningRotation;
        if (normal.dot(OrientedBoundingBox3d.UP) < 0) {
            runningRotation = SimMathUtils.getQuaternionfFromVectorRotation(
                    new Vector3d(0, -1, 0),
                    normal
            );
            runningRotation.rotateZ((float) Math.PI);
        } else {
            runningRotation = SimMathUtils.getQuaternionfFromVectorRotation(
                    new Vector3d(0, 1, 0),
                    normal
            );
        }

        renderPoints.add(new RopeRenderPoint(
                new Quaternionf(runningRotation),
                new Vector3d(pointZeroPosition)
        ));

        Vector3d runningNormal = new Vector3d();
        Vector3d bPos = new Vector3d();
        Vector3d aPos = new Vector3d();

        for (int i = start + 2; i < points.size(); i++) {
            ClientRopePoint pointA = points.get(i - 1);
            ClientRopePoint pointB = points.get(i);

            runningNormal.set(pointB.renderPos(partialTick, bPos))
                    .sub(pointA.renderPos(partialTick, aPos))
                    .normalize();

            if (runningNormal.dot(OrientedBoundingBox3d.UP) < -0.15) {
                runningRotation.set(
                        SimMathUtils.getQuaternionfFromVectorRotation(
                                new Vector3d(0, -1, 0),
                                runningNormal
                        )
                );
                runningRotation.rotateZ((float) Math.PI);
            } else {
                runningRotation.set(
                        SimMathUtils.getQuaternionfFromVectorRotation(
                                new Vector3d(0, 1, 0),
                                runningNormal
                        )
                );
            }

            renderPoints.add(new RopeRenderPoint(
                    new Quaternionf(runningRotation),
                    pointA.renderPos(partialTick, new Vector3d())
            ));
            normal.set(runningNormal);
        }

        renderPoints.add(new RopeRenderPoint(
                new Quaternionf(runningRotation),
                points.getLast().renderPos(partialTick, new Vector3d())
        ));

        return renderPoints;
    }

    private static BufferSlot acquireBuffer() {
        ArrayDeque<BufferSlot> pool = BUFFER_POOL.get();
        BufferSlot slot = pool.pollFirst();
        return slot != null ? slot : new BufferSlot();
    }

    private static void releaseBuffer(BufferSlot slot) {
        BUFFER_POOL.get().addFirst(slot);
    }

    private static PoseStack copyPoseStack(PoseStack source) {
        PoseStack copy = new PoseStack();
        copy.setIdentity();
        copy.mulPose(new Matrix4f(source.last().pose()));
        return copy;
    }

    private record RopeRenderPoint(
            Quaternionf orientation,
            Vector3d position
    ) {
    }

    private record CachedRopePoints(
            float partialTick,
            ObjectArrayList<RopeRenderPoint> points
    ) {
    }

    private record HolderCandidate(
            SmartBlockEntity holder,
            ClientSubLevel subLevel,
            Vector3d worldPosition,
            double distanceSquared
    ) {
    }

    /**
     * Remember only which remote holder belongs to the strand, never the
     * holder's coordinates or its cloak state. The latter are recomputed
     * against the current Sable render pose on every cache hit.
     */
    private static final class CachedRemoteHolder {
        private final SmartBlockEntity owner;
        private final SmartBlockEntity remote;
        private final Level level;
        private final ClientSubLevel subLevel;
        private final long scanFrame;
        private long lastUsedFrame;

        private CachedRemoteHolder(
                SmartBlockEntity owner,
                SmartBlockEntity remote,
                Level level,
                ClientSubLevel subLevel,
                long scanFrame
        ) {
            this.owner = owner;
            this.remote = remote;
            this.level = level;
            this.subLevel = subLevel;
            this.scanFrame = scanFrame;
            this.lastUsedFrame = scanFrame;
        }
    }

    private record ResolvedAttachment(
            EndpointVisual visual,
            Vector3d worldPosition,
            boolean hasWorldPosition,
            boolean sublevelEndpoint,
            ClientSubLevel subLevel
    ) {
    }

    private record EndpointVisual(
            float strength,
            CloakRenderMode mode
    ) {
        static EndpointVisual of(ClientSubLevel subLevel) {
            if (subLevel == null) {
                return new EndpointVisual(0.0F, CloakRenderMode.DITHER);
            }

            return new EndpointVisual(
                    CloakingClient.getViewerCloakStrength(subLevel),
                    CloakingClient.getWorldAlphaRenderMode(subLevel)
            );
        }
    }

    /**
     * The two physical rope ends keep their own render modes.  This is
     * important for DITHER <-> ALPHA ropes: forcing the whole rope into one
     * mode made the endpoint on the other sublevel look wrong.
     */
    private record EndpointState(
            float startStrength,
            float endStrength,
            CloakRenderMode startMode,
            CloakRenderMode endMode,
            RopeCloakBehavior behavior
    ) {
        float maxStrength() {
            return Math.max(startStrength, endStrength);
        }

        boolean requiresLateAlphaPass() {
            if (behavior == RopeCloakBehavior.INHERIT_STRONGEST) {
                return strongestVisual().mode().isAlpha();
            }

            // If either endpoint is alpha, at least part of the gradient can
            // have alpha blending and therefore belongs in the late pass.
            return startMode.isAlpha() || endMode.isAlpha();
        }

        SegmentVisual visualAt(double progress) {
            if (behavior == RopeCloakBehavior.INHERIT_STRONGEST) {
                EndpointVisual strongest = strongestVisual();
                return pureVisual(strongest.strength(), strongest.mode());
            }

            double t = Math.max(0.0, Math.min(1.0, progress));
            float strength = (float) (
                    startStrength
                            + (endStrength - startStrength) * t
            );

            float startAlphaMix = startMode.isAlpha() ? 1.0F : 0.0F;
            float endAlphaMix = endMode.isAlpha() ? 1.0F : 0.0F;
            float alphaMix = (float) (
                    startAlphaMix
                            + (endAlphaMix - startAlphaMix) * t
            );

            return compositeVisual(strength, alphaMix);
        }

        private EndpointVisual strongestVisual() {
            if (endStrength > startStrength + 1.0E-4F) {
                return new EndpointVisual(endStrength, endMode);
            }

            if (startStrength > endStrength + 1.0E-4F) {
                return new EndpointVisual(startStrength, startMode);
            }

            // Equal strength: prefer alpha if only one endpoint is alpha so
            // INHERIT_STRONGEST is deterministic and never placement-order
            // dependent.  Otherwise the modes are equivalent for ropes.
            if (endMode.isAlpha() && !startMode.isAlpha()) {
                return new EndpointVisual(endStrength, endMode);
            }

            return new EndpointVisual(startStrength, startMode);
        }

        private static SegmentVisual pureVisual(
                float strength,
                CloakRenderMode mode
        ) {
            float clampedStrength = clamp01(strength);

            if (mode.isAlpha()) {
                return new SegmentVisual(
                        clampedStrength,
                        0.0F,
                        1.0F - clampedStrength
                );
            }

            return new SegmentVisual(
                    clampedStrength,
                    clampedStrength,
                    1.0F
            );
        }

        /**
         * Smoothly morphs the cloak technique while keeping the rope's
         * expected visibility equal to 1-strength.
         *
         * alphaMix=0 -> pure dither
         * alphaMix=1 -> pure alpha
         * values between use both.  We reduce dither coverage as alpha takes
         * over, then choose alpha so (surviving coverage * alpha) still equals
         * the requested visibility.  This avoids a dark/double-faded band in
         * the middle of a DITHER <-> ALPHA rope.
         */
        private static SegmentVisual compositeVisual(
                float strength,
                float alphaMix
        ) {
            float s = clamp01(strength);
            float mix = clamp01(alphaMix);

            if (mix <= 0.001F) {
                return pureVisual(s, CloakRenderMode.DITHER);
            }

            if (mix >= 0.999F) {
                return pureVisual(s, CloakRenderMode.ALPHA);
            }

            float ditherStrength = s * (1.0F - mix);
            float survivingCoverage = 1.0F - ditherStrength;
            float targetVisibility = 1.0F - s;

            float alphaMultiplier = survivingCoverage <= 1.0E-5F
                    ? 0.0F
                    : targetVisibility / survivingCoverage;

            return new SegmentVisual(
                    s,
                    clamp01(ditherStrength),
                    clamp01(alphaMultiplier)
            );
        }

        private static float clamp01(float value) {
            return Math.max(0.0F, Math.min(1.0F, value));
        }
    }

    private record SegmentVisual(
            float logicalStrength,
            float ditherStrength,
            float alphaMultiplier
    ) {
    }

    private static final class BufferSlot {
        private final ByteBufferBuilder backing =
                new ByteBufferBuilder(BUFFER_SIZE);

        private final MultiBufferSource.BufferSource source =
                MultiBufferSource.immediate(backing);
    }

    private record TrackedRopeOccluder(
            Level level,
            ClientRopeStrand strand
    ) {
    }

    private record DeferredRope(
            SmartBlockEntity blockEntity,
            RopeStrandHolderBehavior ropeHolder,
            float partialTick,
            PoseStack poseStack,
            EndpointState endpoints
    ) {
    }
}
