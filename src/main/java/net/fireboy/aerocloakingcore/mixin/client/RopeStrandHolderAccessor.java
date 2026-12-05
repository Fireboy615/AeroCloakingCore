package net.fireboy.aerocloakingcore.mixin.client;

import dev.simulated_team.simulated.content.blocks.rope.RopeStrandHolderBehavior;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.UUID;

@Mixin(value = RopeStrandHolderBehavior.class, remap = false)
public interface RopeStrandHolderAccessor {
    @Accessor("attachedRopeID")
    UUID aerocloakingcore$attachedRopeId();
}
