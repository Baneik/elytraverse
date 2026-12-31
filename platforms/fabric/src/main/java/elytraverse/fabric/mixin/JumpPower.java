package elytraverse.fabric.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface JumpPower {
    // Use the same attribute, block factor and effect calculation as jumpFromGround.
    @Invoker("getJumpPower")
    float elytraverse$jumpPower();
}
