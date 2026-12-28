package elytraverse.fabric.mixin;

import elytraverse.fabric.FlightKeys;

import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
abstract class KeyboardMixin {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void elytraverse$handle(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (FlightKeys.key(window, action, event.key())) ci.cancel();
    }
}
