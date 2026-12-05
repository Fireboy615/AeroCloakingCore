package net.fireboy.aerocloakingcore.client;

import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import net.fireboy.aerocloakingcore.mixin.client.FlywheelVisualizationManagerAccessor;
import net.minecraft.client.Minecraft;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Small client-render state bridge for Flywheel ALPHA cloaking.
 *
 * <p>Sable updates embedded Flywheel environments during Flywheel's frame
 * preparation.  Those updates can happen on Flywheel worker threads, so the
 * "an alpha cloak exists this frame" bit is atomic.  The late-pass bit is
 * render-thread only.</p>
 */
public final class FlywheelAlphaRenderState {

    private static final AtomicBoolean ALPHA_ACTIVE_THIS_FRAME =
            new AtomicBoolean(false);

    private static volatile boolean lateAlphaPass;
    private static FlywheelLateRenderContext pendingRender;

    private FlywheelAlphaRenderState() {
    }

    public static void beginFrame() {
        ALPHA_ACTIVE_THIS_FRAME.set(false);
        lateAlphaPass = false;
        pendingRender = null;
    }

    public static void markAlphaActive() {
        ALPHA_ACTIVE_THIS_FRAME.set(true);
    }

    public static boolean isAlphaActive() {
        return ALPHA_ACTIVE_THIS_FRAME.get();
    }

    public static boolean isLateAlphaPass() {
        return lateAlphaPass;
    }

    public static void enqueue(FlywheelLateRenderContext context) {
        pendingRender = context;
    }

    static boolean hasQueuedRender() {
        return pendingRender != null;
    }

    static void renderQueued() {
        FlywheelLateRenderContext context = pendingRender;
        pendingRender = null;
        if (context != null) {
            renderLate(context);
        }
    }

    public static void renderLate(FlywheelLateRenderContext context) {
        if (!(VisualizationManager.get(context.level()) instanceof FlywheelVisualizationManagerAccessor accessor)) {
            return;
        }
        var profiler = Minecraft.getInstance().getProfiler();
        profiler.push("aero_flywheel_alpha");
        lateAlphaPass = true;
        try {
            // Reuse the prepared visuals without firing Flywheel's render event again.
            accessor.aerocloakingcore$renderPreparedFrame(context);
        } finally {
            lateAlphaPass = false;
            profiler.pop();
        }
    }
}
