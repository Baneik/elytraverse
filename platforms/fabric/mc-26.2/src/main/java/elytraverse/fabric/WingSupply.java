package elytraverse.fabric;

import static net.minecraft.world.entity.EquipmentSlot.CHEST;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/** Each retired pair keeps a margin for wear before the exchange reaches the server. */
record WingSupply(int durability, int source) {
    static final int CHANGE_AT = 5;
    private static final int ARMOR = CHEST.getIndex(Inventory.INVENTORY_SIZE);

    static WingSupply inspect(LocalPlayer player) {
        var current = player.getItemBySlot(CHEST);
        if (!current.is(Items.ELYTRA) || !LivingEntity.canGlideUsing(current, CHEST))
            return new WingSupply(0, -1);
        var inv = player.getInventory();
        int worn = Controls.wings(player);
        var menu = player.inventoryMenu;
        int chest = menu.findSlot(inv, ARMOR).orElse(-1);
        if (chest < 0 || !menu.getSlot(chest).mayPickup(player)) return new WingSupply(worn, -1);
        int source = -1, best = CHANGE_AT, budget = worn;
        for (int i = 0; i <= Inventory.INVENTORY_SIZE; i++) {
            int slot = i == Inventory.INVENTORY_SIZE ? Inventory.SLOT_OFFHAND : i;
            var item = inv.getItem(slot);
            if (!item.is(Items.ELYTRA) || item.getCount() != 1
                    || !LivingEntity.canGlideUsing(item, CHEST)
                    || !menu.getSlot(chest).mayPlace(item)
                    || EnchantmentHelper.has(item, EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE))
                continue;
            int life = item.getMaxDamage() - item.getDamageValue();
            if (life <= CHANGE_AT) continue;
            budget += life - CHANGE_AT;
            if (life > best) {
                source = slot;
                best = life;
            }
        }
        return new WingSupply(budget, source);
    }

    private static void swap(Minecraft mc, int slot, int button) {
        mc.gameMode.handleContainerInput(mc.player.inventoryMenu.containerId, slot, button,
                ContainerInput.SWAP, mc.player);
    }

    // SWAP replaces the chest item in a single vanilla click. A backpack item
    // first borrows an unselected hotbar slot, even with a full inventory.
    boolean equip(Minecraft mc) {
        if (source < 0 || !Controls.inventoryFree(mc)) return false;
        var player = mc.player;
        var inv = player.getInventory();
        var menu = player.inventoryMenu;
        int chest = menu.findSlot(inv, ARMOR).orElseThrow();
        int from = menu.findSlot(inv, source).orElseThrow();
        var old = player.getItemBySlot(CHEST).copy();
        var next = inv.getItem(source).copy();
        boolean bridge = !Inventory.isHotbarSlot(source) && source != Inventory.SLOT_OFFHAND;
        int button = bridge ? (inv.getSelectedSlot() + 1) % Inventory.SELECTION_SIZE : source;
        var held = inv.getItem(button).copy();
        if (bridge) {
            var slot = menu.getSlot(from);
            if (!slot.mayPickup(player) || !slot.mayPlace(held)
                    || held.getCount() > slot.getMaxStackSize(held)) return false;
            swap(mc, from, button);
        }
        try {
            if (!ItemStack.matches(inv.getItem(button), next)) return false;
            swap(mc, chest, button);
        } finally {
            if (bridge && player.containerMenu == menu && ItemStack.matches(inv.getItem(source), held)
                    && (ItemStack.matches(inv.getItem(button), old)
                            || ItemStack.matches(inv.getItem(button), next)))
                swap(mc, from, button);
        }
        return ItemStack.matches(player.getItemBySlot(CHEST), next)
                && ItemStack.matches(inv.getItem(source), old)
                && (!bridge || ItemStack.matches(inv.getItem(button), held));
    }
}
