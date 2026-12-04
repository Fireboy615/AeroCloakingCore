package net.fireboy.aerocloakingcore.mixin.client;

import net.fireboy.aerocloakingcore.client.IrisCloakCompat;
import net.fireboy.aerocloakingcore.client.IrisNativeAlphaTerrain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Give Iris world shaders the same per-draw dither uniform as the vanilla renderer. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.transform.TransformPatcher", remap = false)
public abstract class IrisTransformPatcherMixin {
    @Unique
    private static final Pattern aerocloakingcore$main = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");

    @Inject(method = "patchVanilla", at = @At("RETURN"), cancellable = true, require = 0)
    private static void aerocloakingcore$addCloakDiscard(CallbackInfoReturnable<Map<?, String>> callback) {
        Map<?, String> sources = callback.getReturnValue();
        if (sources == null) {
            return;
        }
        for (var entry : sources.entrySet()) {
            String source = entry.getValue();
            if (!(entry.getKey() instanceof Enum<?> stage) || !stage.name().equals("FRAGMENT")
                    || source == null) {
                continue;
            }
            var main = aerocloakingcore$main.matcher(source);
            if (main.find() && !source.contains("AeroCloakStrength")) {
                source = IrisNativeAlphaTerrain.patchFragment(source, main.start(), main.end());
                main = aerocloakingcore$main.matcher(source);
                if (!main.find()) {
                    return;
                }
                // Work on a copy because Iris may reuse the transformed sources across shader variants.
                Map<Object, String> patched = new HashMap<>(sources);
                patched.put(entry.getKey(), source.substring(0, main.start())
                        + "\nuniform float AeroCloakStrength;\n"
                        + source.substring(main.start(), main.end())
                        + """
                        if (AeroCloakStrength > 0.0 && fract(52.9829189 * fract(
                                dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715)))) < AeroCloakStrength) {
                            discard;
                        }
                        """
                        + source.substring(main.end()));
                callback.setReturnValue(patched);
                IrisCloakCompat.onFragmentPatched();
            }
            return;
        }
    }
}
