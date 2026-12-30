package elytraverse.fabric.mixin;

import com.mojang.realmsclient.dto.RealmsServer;
import elytraverse.fabric.ServerScope;
import net.minecraft.client.multiplayer.ServerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(RealmsServer.class)
abstract class RealmMixin {
    @Inject(method = "toServerData", at = @At("RETURN"))
    private void elytraverse$identify(String address, CallbackInfoReturnable<ServerData> result) {
        var realm = (RealmsServer) (Object) this;
        ServerScope.rememberRealm(result.getReturnValue(), realm.id, realm.activeSlot);
    }
}
