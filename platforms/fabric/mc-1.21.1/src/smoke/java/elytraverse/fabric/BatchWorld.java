package elytraverse.fabric;

import net.minecraft.client.gui.components.Button;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;

final class BatchWorld {
    static void press(Button button) { button.onPress(); }

    static BlockPos center(ServerLevel world) { return world.getSharedSpawnPos(); }

    static LevelSettings settings() {
        return new LevelSettings("Batch", GameType.SURVIVAL,
                false, Difficulty.PEACEFUL, false, new GameRules(),
                WorldDataConfiguration.DEFAULT);
    }
}
