package elytraverse.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import elytraverse.fabric.FlightCamera;
import elytraverse.fabric.FlightKeys;

import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseMixin {
    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void elytraverse$wheel(long window, double dx, double dy, CallbackInfo ci) {
        if (FlightKeys.scroll(window, dy)) ci.cancel();
    }

    @WrapOperation(
            method = "turnPlayer",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
    private void elytraverse$observe(
            LocalPlayer player, double dx, double dy, Operation<Void> original) {
        var camera = FlightCamera.forEntity(player);
        if (camera == null) original.call(player, dx, dy);
        else camera.turn(dx, dy);
    }
}
