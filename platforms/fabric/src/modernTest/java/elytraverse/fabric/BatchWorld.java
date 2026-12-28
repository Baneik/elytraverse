package elytraverse.fabric;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;

final class BatchWorld {
    static void press(Button button) { button.onPress(new MouseButtonInfo(0, 0)); }

    static BlockPos center(ServerLevel world) { return world.getRespawnData().pos(); }

    static LevelSettings settings() {
        return new LevelSettings("Batch", GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), false,
                WorldDataConfiguration.DEFAULT);
    }
}
