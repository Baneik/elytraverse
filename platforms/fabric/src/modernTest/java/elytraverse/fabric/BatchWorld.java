package elytraverse.fabric;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;

final class BatchWorld {
    static BlockPos center(ServerLevel world) { return world.getRespawnData().pos(); }

    static LevelSettings settings() {
        return new LevelSettings("Batch", GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), false,
                WorldDataConfiguration.DEFAULT);
    }
}
