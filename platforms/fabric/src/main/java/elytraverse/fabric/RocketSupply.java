package elytraverse.fabric;

import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.*;

/** The ignition order is fixed at authorization, independently of the selected slot. */
final class RocketSupply {
    static final int MAX = (Inventory.INVENTORY_SIZE + 1) * Item.DEFAULT_MAX_STACK_SIZE;

    private record Source(int slot, ItemStack expected, int end) {}

    final int level;
    final boolean reusable;
    private final List<Source> stacks = new ArrayList<>();
    private final boolean restore = Settings.INSTANCE.restore;
    private final StringBuilder order = new StringBuilder();
    private int available, spent, index;
    private Source switched;
    private int returnSlot;
    private ItemStack held;

    private RocketSupply(int level, boolean reusable) {
        this.level = level;
        this.reusable = reusable;
    }

    static List<RocketSupply> options(Inventory inventory, int cap) {
        if (cap == 0) return List.of();
        int selected = GameData.selected(inventory);
        var tiers = new LinkedHashMap<Integer, RocketSupply>();
        include(tiers, inventory, selected, cap);
        for (int i = 0; i < GameData.HOTBAR; i++)
            if (i != selected) include(tiers, inventory, i, cap);
        include(tiers, inventory, Inventory.SLOT_OFFHAND, cap);
        for (int i = GameData.HOTBAR; i < Inventory.INVENTORY_SIZE; i++)
            include(tiers, inventory, i, cap);
        return List.copyOf(tiers.values());
    }

    private static void include(
            Map<Integer, RocketSupply> tiers, Inventory inventory, int slot, int cap) {
        var item = inventory.getItem(slot);
        int level = Controls.level(item);
        if (item.isEmpty() || level < 1 || level > 3 || item.getCount() > item.getMaxStackSize())
            return;
        var supply = tiers.computeIfAbsent(level,
                tier -> new RocketSupply(tier, inventory.player.hasInfiniteMaterials()));
        supply.available += item.getCount();
        supply.authorize(slot, item, cap);
    }

    private void authorize(int slot, ItemStack item, int cap) {
        // The first creative stack of each tier can supply the entire order.
        // Even the shortest burn cannot exhaust MAX uses within the flight clock.
        int left = (cap < 0 ? MAX : cap) - order.length();
        int count = reusable ? left : Math.min(item.getCount(), left);
        if (count <= 0) return;
        order.repeat('0' + Controls.level(item), count);
        stacks.add(new Source(slot, item.copy(), order.length()));
    }

    // Prefer the shortest burn, then keep the original order of the other
    // tiers. Fix this order before applying the cap, including in creative.
    static RocketSupply rolling(List<RocketSupply> options, int cap) {
        if (options.isEmpty() || cap == 0) return null;
        if (options.size() == 1) return options.getFirst();
        options = options.stream().sorted(Comparator.comparingInt(s -> s.level == 1 ? 0 : 1)).toList();
        if (options.getFirst().reusable) return options.getFirst();
        var combined = new RocketSupply(options.getFirst().level, false);
        for (var option : options) {
            combined.available += option.available;
            for (var source : option.stacks)
                combined.authorize(source.slot, source.expected, cap);
        }
        return combined;
    }

    String levels() {
        return order.substring(spent);
    }

    int lastLevel() {
        return order.charAt(spent - 1) - '0';
    }

    int available() {
        return available;
    }

    int remaining() {
        return order.length() - spent;
    }

    int slot() {
        return stacks.get(index).slot;
    }

    boolean reconcile(Inventory inventory) {
        if (inventory.player.hasInfiniteMaterials() != reusable) return false;
        for (int i = index; i < stacks.size(); i++) {
            var source = stacks.get(i);
            if (!ItemStack.matches(inventory.getItem(source.slot), source.expected))
                return relocate(inventory);
        }
        return true;
    }

    // Refill mods may split or merge stacks, including the offhand. Reassign only
    // the unspent order. Never substitute different components or increase the cap.
    private boolean relocate(Inventory inventory) {
        var candidates = options(inventory, -1).stream().flatMap(tier -> tier.stacks.stream()).toList();
        var next = new ArrayList<Source>();
        int[] reserved = new int[inventory.getContainerSize()];
        int cursor = spent;
        for (int i = index; i < stacks.size(); i++) {
            var wanted = stacks.get(i);
            for (var item : candidates) {
                if (!ItemStack.isSameItemSameComponents(item.expected, wanted.expected)) continue;
                int need = wanted.end - cursor;
                int left = item.expected.getCount() - reserved[item.slot];
                int count = reusable ? need : Math.min(need, left);
                if (count == 0) continue;
                reserved[item.slot] += count;
                cursor += count;
                // Fragments sharing a slot must also share its predicted count.
                next.add(new Source(item.slot, item.expected, cursor));
                if (cursor == wanted.end) break;
            }
            if (cursor != wanted.end) return false;
        }
        stacks.clear();
        stacks.addAll(next);
        index = 0;
        return true;
    }

    // Manual input cancels a pending restore. Chained automatic switches keep
    // the last manual selection, even when the previous rocket stack ran out.
    void observe(Inventory inventory) {
        if (switched != null && GameData.selected(inventory) != switched.slot) switched = null;
    }

    boolean restore(Inventory inventory) {
        if (!restore
                || switched == null
                || GameData.selected(inventory) != switched.slot
                || !ItemStack.matches(inventory.getItem(GameData.selected(inventory)), switched.expected)
                || !ItemStack.matches(inventory.getItem(returnSlot), held)) return false;
        GameData.select(inventory, returnSlot);
        switched = null;
        return true;
    }

    String ignite(Minecraft mc, Journal log) {
        var player = mc.player;
        var inventory = player.getInventory();
        if (!player.isFallFlying()) return "USE_REJECTED";
        if (remaining() <= 0 || !reconcile(inventory)) return "ROCKET_CHANGED";
        var source = stacks.get(index);
        if (!Controls.inventoryFree(mc)) {
            if (source.slot == GameData.selected(inventory) || source.slot == Inventory.SLOT_OFFHAND) {
                if (!Controls.idleInventory(mc)) return "INVENTORY_BUSY";
            } else {
                // Never select or swap under the cursor. Closing the screen can
                // trigger other mods' inventory callbacks before this same burn.
                if (!Controls.closeInventory(mc)) return "INVENTORY_BUSY";
                if (mc.gameMode == null || !player.isFallFlying() || player.isUsingItem()) return "USE_REJECTED";
                if (!reconcile(inventory)) return "ROCKET_CHANGED";
                source = stacks.get(index);
            }
        }
        String failure = fire(mc, log, source);
        if (failure != null) return failure;
        spent++;
        log.event(
                "ignite",
                "source",
                source.slot,
                "level",
                lastLevel(),
                "count",
                source.expected.getCount(),
                "remaining",
                remaining());
        if (!reusable) source.expected.shrink(1);
        // Creative use still consumes one authorization, although the item remains.
        if (spent == source.end) index++;
        return null;
    }

    private String fire(Minecraft mc, Journal log, Source source) {
        if (source.slot == Inventory.SLOT_OFFHAND)
            return use(mc, InteractionHand.OFF_HAND, source.expected);
        var player = mc.player;
        var inventory = player.getInventory();
        int selected = GameData.selected(inventory);
        if (Inventory.isHotbarSlot(source.slot)) {
            if (source.slot != selected) {
                if (switched == null) {
                    returnSlot = selected;
                    held = inventory.getItem(GameData.selected(inventory)).copy();
                }
                GameData.select(inventory, source.slot);
                log.event("hotbar", "from", selected, "to", source.slot);
            }
            // A refill may have replaced the prediction for our selected slot.
            if (source.slot != selected || switched != null) switched = source;
            return use(mc, InteractionHand.MAIN_HAND, source.expected);
        }

        var menu = player.inventoryMenu;
        int exchange = menu.findSlot(inventory, source.slot).orElse(-1);
        if (exchange < 0) return "INVENTORY_BUSY";
        var slot = menu.getSlot(exchange);
        var hand = inventory.getItem(GameData.selected(inventory)).copy();
        if (!slot.mayPickup(player)
                || !slot.mayPlace(hand)
                || hand.getCount() > slot.getMaxStackSize(hand)
                || source.expected.getCount() > slot.getMaxStackSize(source.expected))
            return "INVENTORY_BUSY";

        // Vanilla syncs the selected slot before use. Fireworks shrink only on
        // the server. Queue the inverse swap in order, without faking a decrement.
        Game.swap(mc, exchange, selected);
        String failure;
        try {
            if (GameData.selected(inventory) != selected
                    || !ItemStack.matches(inventory.getItem(source.slot), hand))
                return "ROCKET_CHANGED";
            failure = use(mc, InteractionHand.MAIN_HAND, source.expected);
        } finally {
            if (player.containerMenu == menu
                    && ItemStack.matches(inventory.getItem(source.slot), hand)
                    && ItemStack.matches(inventory.getItem(selected), source.expected))
                Game.swap(mc, exchange, selected);
        }
        return ItemStack.matches(inventory.getItem(selected), hand) ? failure : "INVENTORY_BUSY";
    }

    private static String use(Minecraft mc, InteractionHand hand, ItemStack expected) {
        if (!ItemStack.matches(mc.player.getItemInHand(hand), expected)) return "ROCKET_CHANGED";
        return mc.gameMode.useItem(mc.player, hand).consumesAction() ? null : "USE_REJECTED";
    }
}
