package elytraverse.fabric.mixin;

import elytraverse.fabric.Elytraverse;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class LevelMixin {
    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void elytraverse$blockChanged(
            BlockPos pos, BlockState before, BlockState after, CallbackInfo ci) {
        if (before != after) Elytraverse.changed((ClientLevel) (Object) this, pos);
    }
}
