package elytraverse.fabric;

import static com.mojang.blaze3d.platform.InputConstants.*;

import java.util.List;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;

/** Exercise the menu before the first batch teleport, without native input. */
public final class LegacyInputChecks implements ClientModInitializer {
    private int tick;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(this::verify);
    }

    private static void tap(long window, int code) {
        FlightKeys.key(window, PRESS, code);
        FlightKeys.key(window, RELEASE, code);
    }

    private void verify(Minecraft mc) {
        if (tick >= 18 || mc.player == null || Game.overlay(mc)) return;
        if (tick == 0 && Game.screen(mc) != null) return;
        long window = GameData.window(mc);
        switch (++tick) {
            case 2 -> tap(window, KEY_G);
            case 5 -> {
                if (!(Game.screen(mc) instanceof NavigationScreen screen))
                    throw new AssertionError("Settings did not open");
                FlightKeys.INTERRUPT.bind(List.of(KEY_H));
                if (Settings.load().interrupt != KEY_H) throw new AssertionError("Key did not persist");
                FlightKeys.INTERRUPT.restore();
                screen.onClose();
            }
            case 7 -> FlightKeys.key(window, PRESS, KEY_GRAVE);
            case 15 -> {
                if (FlightKeys.wheel == null) throw new AssertionError("Missing wheel");
                tap(window, KEY_ESCAPE);
                FlightKeys.key(window, RELEASE, KEY_GRAVE);
            }
            case 18 -> {
                if (Game.screen(mc) != null || mc.isPaused() || FlightKeys.wheel != null)
                    throw new AssertionError("Escape did not cancel cleanly");
                System.out.println("Legacy navigation checks passed");
            }
        }
    }
}
