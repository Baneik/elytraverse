package elytraverse.fabric;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;

import java.util.Set;
import java.util.stream.Collectors;

final class FlightEffects {
    // Registry names are stable across versions. Unknown effects stay blocked, even if beneficial.
    private static final Set<ResourceKey<MobEffect>> SUPPORTED = Set.of(
            vanilla("night_vision"), vanilla("haste"), vanilla("resistance"), vanilla("fire_resistance"),
            vanilla("strength"), vanilla("regeneration"), vanilla("water_breathing"), vanilla("invisibility"),
            vanilla("speed"), vanilla("slowness"), vanilla("jump_boost"), vanilla("slow_falling"));

    private static ResourceKey<MobEffect> vanilla(String name) {
        return ResourceKey.create(Registries.MOB_EFFECT, GameData.id("minecraft", name));
    }

    private static boolean unsupported(Holder<MobEffect> effect) {
        var key = effect.unwrapKey();
        return key.isEmpty() || !SUPPORTED.contains(key.get());
    }

    static int slowFallingTicks(LocalPlayer player) {
        var effect = player.getEffect(MobEffects.SLOW_FALLING);
        if (effect == null) return 0;
        return effect.isInfiniteDuration() ? Integer.MAX_VALUE : effect.getDuration();
    }

    static boolean blocked(LocalPlayer player) {
        for (var effect : player.getActiveEffectsMap().keySet())
            if (unsupported(effect)) return true;
        return false;
    }

    static String blockers(LocalPlayer player) {
        return player.getActiveEffectsMap().keySet().stream().filter(FlightEffects::unsupported)
                .map(effect -> effect.value().getDisplayName().getString()).sorted().collect(Collectors.joining(", "));
    }
}
