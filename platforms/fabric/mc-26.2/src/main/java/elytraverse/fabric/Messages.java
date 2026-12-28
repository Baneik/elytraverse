package elytraverse.fabric;

import net.minecraft.client.resources.language.I18n;

final class Messages {
    private Messages() {}

    // Resolve at display time. Enum constants outlive language and resource reloads.
    static String tr(String key, Object... args) {
        return I18n.get("elytraverse." + key, args);
    }
}
