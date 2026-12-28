package elytraverse.fabric;

import static net.minecraft.world.entity.EquipmentSlot.CHEST;

import elytraverse.client.Unbreaking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

/** Each retired pair keeps a margin for wear before the exchange reaches the server. */
record WingSupply(int durability, int source, int launchLife, int bonus) {
    static final int CHANGE_AT = 5;
    private static final int ARMOR = CHEST.getIndex(Inventory.INVENTORY_SIZE);

    static boolean wearing(LocalPlayer player) {
        var item = player.getItemBySlot(CHEST);
        return item.is(Items.ELYTRA) && GameData.canGlide(item);
    }

    private static int bonus(ItemStack wings, int life) {
        if (life <= CHANGE_AT || wings.is(ItemTags.ARMOR_ENCHANTABLE)) return 0;
        for (var entry : wings.getEnchantments().entrySet())
            if (entry.getKey().is(Enchantments.UNBREAKING))
                return Unbreaking.bonus(life - CHANGE_AT, entry.getIntValue());
        return 0;
    }

    static WingSupply inspect(LocalPlayer player) {
        var inv = player.getInventory();
        int worn = wearing(player) ? Controls.wings(player) : 0;
        int extra = bonus(player.getItemBySlot(CHEST), worn);
        var menu = player.inventoryMenu;
        int chest = menu.findSlot(inv, ARMOR).orElse(-1);
        if (chest < 0 || !menu.getSlot(chest).mayPickup(player))
            return new WingSupply(worn, -1, worn, extra);
        int source = -1, best = CHANGE_AT, budget = worn;
        for (int i = 0; i <= Inventory.INVENTORY_SIZE; i++) {
            int slot = i == Inventory.INVENTORY_SIZE ? Inventory.SLOT_OFFHAND : i;
            var item = inv.getItem(slot);
            if (!item.is(Items.ELYTRA) || item.getCount() != 1
                    || !GameData.canGlide(item)
                    || !menu.getSlot(chest).mayPlace(item)
                    || EnchantmentHelper.has(item, EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE))
                continue;
            int life = item.getMaxDamage() - item.getDamageValue();
            if (life <= CHANGE_AT) continue;
            budget += life - CHANGE_AT;
            extra += bonus(item, life);
            if (life > best) {
                source = slot;
                best = life;
            }
        }
        // The first pair goes straight onto the chest, so only the subsequent
        // changes cost a wear margin. Previewing this state never moves an item.
        if (worn == 0 && source >= 0) return new WingSupply(budget + CHANGE_AT, source, best, extra);
        return new WingSupply(budget, source, worn, extra);
    }

    // Remember just the exchange we own. The player may sort the pack,
    // another mod may put armor on, and a spare may replace the launch wings.
    record Outfit(int slot, ItemStack original, ItemStack wings) {
        private boolean stillWorn(LocalPlayer player) {
            var item = player.getItemBySlot(CHEST);
            if (!item.is(Items.ELYTRA)) return false;
            var copy = item.copy();
            copy.setDamageValue(wings.getDamageValue());
            return ItemStack.matches(copy, wings);
        }

        Outfit replacement(LocalPlayer player, int source) {
            if (!stillWorn(player)) return null;
            return new Outfit(slot, original, player.getInventory().getItem(source).copy());
        }

        private int locate(Inventory inv) {
            if (ItemStack.matches(inv.getItem(slot), original)) return slot;
            // An empty slot has no identity. Never evict the new occupant.
            if (original.isEmpty()) return -1;
            int found = -1;
            for (int i = 0; i <= Inventory.INVENTORY_SIZE; i++) {
                int index = i == Inventory.INVENTORY_SIZE ? Inventory.SLOT_OFFHAND : i;
                if (!ItemStack.matches(inv.getItem(index), original)) continue;
                if (found >= 0) return -1;
                found = index;
            }
            return found;
        }

        boolean restore(Minecraft mc) {
            var p = mc.player;
            if (!p.onGround() || p.isFallFlying() || !stillWorn(p)) return false;
            return exchange(mc, locate(p.getInventory()), original);
        }
    }

    Outfit dress(Minecraft mc) {
        if (source < 0 || wearing(mc.player)) return null;
        var outfit = new Outfit(source, mc.player.getItemBySlot(CHEST).copy(),
                mc.player.getInventory().getItem(source).copy());
        return equip(mc) ? outfit : null;
    }

    boolean equip(Minecraft mc) {
        if (source < 0) return false;
        var next = mc.player.getInventory().getItem(source);
        return next.is(Items.ELYTRA) && GameData.canGlide(next)
                && exchange(mc, source, next.copy());
    }

    // SWAP replaces the chest item in a single vanilla click. A backpack item
    // first borrows an unselected hotbar slot, even with a full inventory.
    private static boolean exchange(Minecraft mc, int source, ItemStack next) {
        if (source < 0 || !Controls.inventoryFree(mc)) return false;
        var player = mc.player;
        var inv = player.getInventory();
        var menu = player.inventoryMenu;
        int chest = menu.findSlot(inv, ARMOR).orElse(-1);
        int from = menu.findSlot(inv, source).orElse(-1);
        if (chest < 0 || from < 0 || !ItemStack.matches(inv.getItem(source), next)
                || !menu.getSlot(chest).mayPickup(player)
                || !next.isEmpty() && (!menu.getSlot(chest).mayPlace(next) || next.getCount() != 1))
            return false;
        var old = player.getItemBySlot(CHEST).copy();
        if (!old.isEmpty() && old.getCount() != 1) return false;
        boolean bridge = !Inventory.isHotbarSlot(source) && source != Inventory.SLOT_OFFHAND;
        int button = bridge ? (GameData.selected(inv) + 1) % GameData.HOTBAR : source;
        var held = inv.getItem(button).copy();
        if (bridge) {
            var slot = menu.getSlot(from);
            if (!slot.mayPickup(player) || !slot.mayPlace(held)
                    || held.getCount() > slot.getMaxStackSize(held)) return false;
            Game.swap(mc, from, button);
        }
        try {
            if (!ItemStack.matches(inv.getItem(button), next)) return false;
            Game.swap(mc, chest, button);
        } finally {
            if (bridge && player.containerMenu == menu && ItemStack.matches(inv.getItem(source), held)
                    && (ItemStack.matches(inv.getItem(button), old)
                            || ItemStack.matches(inv.getItem(button), next)))
                Game.swap(mc, from, button);
        }
        return ItemStack.matches(player.getItemBySlot(CHEST), next)
                && ItemStack.matches(inv.getItem(source), old)
                && (!bridge || ItemStack.matches(inv.getItem(button), held));
    }
}
