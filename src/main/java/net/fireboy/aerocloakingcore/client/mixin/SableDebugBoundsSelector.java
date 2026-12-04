package net.fireboy.aerocloakingcore.client.mixin;

import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.injection.selectors.ElementNode;
import org.spongepowered.asm.mixin.injection.selectors.ISelectorContext;
import org.spongepowered.asm.mixin.injection.selectors.ITargetSelector;
import org.spongepowered.asm.mixin.injection.selectors.ITargetSelectorDynamic;
import org.spongepowered.asm.mixin.injection.selectors.MatchResult;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.spongepowered.asm.util.Annotations;

@ITargetSelectorDynamic.SelectorId(namespace = "aerocloakingcore", value = "sabledebugbounds")
public final class SableDebugBoundsSelector implements ITargetSelectorDynamic {
    private static final String SABLE_DEBUG_MIXIN = "dev.ryanhcode.sable.mixin.debug_render.LevelRendererMixin";

    public static SableDebugBoundsSelector parse(String input, ISelectorContext context) {
        return new SableDebugBoundsSelector();
    }

    @Override
    public <T> MatchResult match(ElementNode<T> node) {
        MethodNode method = node.getMethod();
        if (method == null || !method.name.endsWith("$renderLevel")) {
            return MatchResult.NONE;
        }
        var merged = Annotations.getVisible(method, MixinMerged.class);
        return merged != null && SABLE_DEBUG_MIXIN.equals(Annotations.getValue(merged, "mixin"))
                ? MatchResult.EXACT_MATCH
                : MatchResult.NONE;
    }

    @Override
    public int getMinMatchCount() {
        return 0;
    }

    @Override
    public int getMaxMatchCount() {
        // Mixin permits targeting an injected handler only with a single-match selector.
        return 1;
    }

    @Override
    public ITargetSelector next() {
        return null;
    }

    @Override
    public ITargetSelector attach(ISelectorContext context) {
        return this;
    }

    @Override
    public ITargetSelector configure(Configure request, String... args) {
        return this;
    }

    @Override
    public ITargetSelector validate() {
        return this;
    }
}
