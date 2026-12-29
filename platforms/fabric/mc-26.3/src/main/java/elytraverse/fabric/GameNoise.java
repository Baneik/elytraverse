package elytraverse.fabric;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

final class GameNoise {
    static final HolderLookup.Provider DATA = VanillaRegistries.createWorldLookup();

    static RandomState state(NoiseBasedChunkGenerator generator, LevelHeightAccessor height, long seed) {
        return RandomState.create(DATA.lookupOrThrow(Registries.NOISE), seed, generator.generatorSettings().value());
    }
}
