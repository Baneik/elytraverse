package elytraverse.fabric.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import net.minecraft.client.MouseHandler;

@Mixin(MouseHandler.class)
abstract class PointerMixin {
    @Inject(method = {"resyncMousePosition"},
            at = @At("HEAD"), cancellable = true, require = 1)
    private void elytraverse$skip(CallbackInfo ci) {
        ci.cancel();
    }
}
