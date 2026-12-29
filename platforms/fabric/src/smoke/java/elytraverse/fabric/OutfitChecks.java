package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Scenario;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

import static elytraverse.fabric.Elytraverse.*;
import static net.minecraft.world.entity.EquipmentSlot.CHEST;

final class OutfitChecks {
    private enum Case {
        PACK, EMPTY, OFFHAND, MOVED, AMBIGUOUS, FILLED, EXTERNAL,
        OPEN_MAIN, OPEN_OFFHAND, OPEN_PACK, TAKEOVER
    }

    static void run(ClientGameTestContext ctx, TestSingleplayerContext world) {
        for (var test : Case.values()) fly(ctx, world, test);
    }

    private static void fly(ClientGameTestContext ctx, TestSingleplayerContext world, Case test) {
        int refill = switch (test) {
            case MOVED -> 8;
            case OPEN_MAIN -> 0;
            case OPEN_OFFHAND -> Inventory.SLOT_OFFHAND;
            case OPEN_PACK -> 15;
            default -> -1;
        };
        boolean climb = refill >= 0;
        boolean empty = test == Case.EMPTY || test == Case.OFFHAND || test == Case.FILLED;
        int distance = climb ? 144 : 64;
        int y = climb ? 245 : 145;
        int x = climb ? 32 : 0;
        int source = test == Case.OFFHAND ? Inventory.SLOT_OFFHAND : 14;
        var goal = new Place("Gear", x, y, distance, 0, null);
        world.getServer().runOnServer(server -> {
            var p = server.getPlayerList().getPlayers().getFirst();
            p.setGameMode(GameType.SURVIVAL);
            var stone = Blocks.STONE.defaultBlockState();
            for (int i = -4; i <= 4; i++)
                for (int j = -4; j <= 4; j++) {
                    server.overworld().setBlock(new BlockPos(x + i, 144, j), stone, 2);
                    server.overworld().setBlock(new BlockPos(x + i, y - 1, distance + j), stone, 2);
                }
            p.teleportTo(x + .5, 145, .5);
            p.setItemSlot(CHEST, empty ? ItemStack.EMPTY : new ItemStack(Items.DIAMOND_CHESTPLATE));
            var inv = p.getInventory();
            for (int i = 0; i < Inventory.INVENTORY_SIZE; i++)
                inv.setItem(i, new ItemStack(Items.STONE, 64));
            inv.setItem(Inventory.SLOT_OFFHAND, ItemStack.EMPTY);
            inv.setItem(source, new ItemStack(Items.ELYTRA));
            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 8);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            inv.setItem(15, rockets);
            inv.setItem(4, new ItemStack(Items.SNOWBALL, 3));
            if (test == Case.AMBIGUOUS) inv.setItem(18, new ItemStack(Items.DIAMOND_CHESTPLATE));
            if (test == Case.EXTERNAL) inv.setItem(5, new ItemStack(Items.IRON_CHESTPLATE));
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.player.onGround() && mc.player.getY() == 145
                && mc.level.getBlockState(new BlockPos(x, y - 1, distance)).is(Blocks.STONE)
                && mc.player.getInventory().getItem(source).is(Items.ELYTRA), 300);
        ctx.waitTicks(10);
        if (test == Case.PACK) {
            ctx.runOnClient(mc -> {
                Settings.INSTANCE.delay = 80;
                depart(mc, goal);
            });
            ctx.waitFor(mc -> ready() || lastResult != null, 40);
            ctx.runOnClient(mc -> {
                if (!ready() || active.flying() || !mc.player.getItemBySlot(CHEST).is(Items.DIAMOND_CHESTPLATE))
                    throw new AssertionError("changed equipment while planning");
                stop("CANCELLED");
            });
        }
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.delay = 0;
            Settings.INSTANCE.cap = 6;
            depart(mc, goal);
        });
        ctx.waitFor(mc -> lastResult != null || mc.player.isFallFlying()
                && mc.player.getInventory().getItem(15).getCount() == 7, 180);
        ctx.runOnClient(mc -> {
            if (lastResult != null || !WingSupply.wearing(mc.player))
                throw new AssertionError(test + " launch " + lastResult);
            var inv = mc.player.getInventory();
            var menu = mc.player.inventoryMenu;
            if (test == Case.MOVED || test == Case.AMBIGUOUS || test == Case.FILLED)
                Game.swap(mc, menu.findSlot(inv, source).orElseThrow(), 4);
            if (climb) {
                if (refill != 15) Game.swap(mc, menu.findSlot(inv, 15).orElseThrow(), refill);
                Game.open(mc, new InventoryScreen(mc.player));
                if (test == Case.OPEN_MAIN) checkBusy(mc);
            }
            if (test == Case.TAKEOVER) stop("CANCELLED");
        });
        if (climb) {
            ctx.waitFor(mc -> lastResult != null || mc.player.getInventory().getItem(refill).getCount() < 7, 300);
            ctx.runOnClient(mc -> {
                boolean held = test == Case.OPEN_MAIN || test == Case.OPEN_OFFHAND;
                if (lastResult != null || (held ? !Controls.closeInventory(mc) : Game.screen(mc) != null))
                    throw new AssertionError(test + " inventory during second burn " + lastResult);
            });
        }
        if (test == Case.EXTERNAL) {
            ctx.waitFor(mc -> lastResult != null || active.current().mode() == Scenario.Mode.LANDING, 450);
            ctx.runOnClient(mc -> {
                var inv = mc.player.getInventory();
                Game.swap(mc, mc.player.inventoryMenu.findSlot(inv, CHEST.getIndex(Inventory.INVENTORY_SIZE))
                        .orElseThrow(), 5);
            });
        }
        ctx.waitFor(mc -> lastResult != null, 600);
        if (!(test == Case.TAKEOVER ? "CANCELLED" : "SUCCESS").equals(lastResult))
            throw new AssertionError(test + " outcome " + lastResult);
        world.getConnection().waitForClientboundPackets();
        ctx.waitTicks(5);
        ctx.runOnClient(mc -> check(mc.player.getInventory(), source, test, refill));
        world.getServer().runOnServer(server ->
                check(server.getPlayerList().getPlayers().getFirst().getInventory(), source, test, refill));
        System.out.println("OUTFIT VERIFIED " + test);
    }

    private static void checkBusy(Minecraft mc) {
        var inv = mc.player.getInventory();
        var menu = mc.player.inventoryMenu;
        int from = menu.findSlot(inv, 4).orElseThrow();
        int grid = InventoryMenu.CRAFT_SLOT_START;
        var probe = RocketSupply.rolling(RocketSupply.options(inv, 1), 1);
        for (int slot : new int[] {from, grid, grid}) {
            mc.gameMode.handleContainerInput(menu.containerId, slot, 0, ContainerInput.PICKUP, mc.player);
            if ((!menu.getCarried().is(Items.SNOWBALL) && !menu.getSlot(grid).getItem().is(Items.SNOWBALL))
                    || !"INVENTORY_BUSY".equals(probe.ignite(mc, active.log)) || probe.remaining() != 1
                    || Controls.closeForHandoff(mc) || !(Game.screen(mc) instanceof InventoryScreen))
                throw new AssertionError("ignition or handoff disturbed a busy inventory");
        }
        mc.gameMode.handleContainerInput(menu.containerId, from, 0, ContainerInput.PICKUP, mc.player);
        if (!Controls.idleInventory(mc) || !inv.getItem(4).is(Items.SNOWBALL) || inv.getItem(4).getCount() != 3)
            throw new AssertionError("inventory not restored after cursor and crafting checks");
    }

    private static void check(Inventory inv, int source, Case test, int refill) {
        var chest = inv.player.getItemBySlot(CHEST);
        var stored = inv.getItem(source);
        var fourth = inv.getItem(4);
        boolean ok = switch (test) {
            case PACK, OPEN_OFFHAND, OPEN_PACK ->
                    chest.is(Items.DIAMOND_CHESTPLATE) && stored.is(Items.ELYTRA);
            case OPEN_MAIN -> chest.is(Items.DIAMOND_CHESTPLATE) && stored.is(Items.ELYTRA)
                    && fourth.is(Items.SNOWBALL) && fourth.getCount() == 3;
            case EMPTY, OFFHAND -> chest.isEmpty() && stored.is(Items.ELYTRA);
            case MOVED -> chest.is(Items.DIAMOND_CHESTPLATE) && stored.is(Items.SNOWBALL)
                    && fourth.is(Items.ELYTRA) && inv.getItem(15).is(Items.STONE);
            case AMBIGUOUS -> chest.is(Items.ELYTRA) && stored.is(Items.SNOWBALL)
                    && fourth.is(Items.DIAMOND_CHESTPLATE) && inv.getItem(18).is(Items.DIAMOND_CHESTPLATE);
            case FILLED -> chest.is(Items.ELYTRA) && stored.is(Items.SNOWBALL) && fourth.isEmpty();
            case EXTERNAL -> chest.is(Items.IRON_CHESTPLATE) && stored.is(Items.DIAMOND_CHESTPLATE)
                    && inv.getItem(5).is(Items.ELYTRA);
            case TAKEOVER -> chest.is(Items.ELYTRA) && stored.is(Items.DIAMOND_CHESTPLATE);
        };
        var rockets = inv.getItem(refill < 0 ? 15 : refill);
        var stone = inv.getItem(test == Case.OPEN_MAIN ? 15 : 0);
        if (!ok || GameData.selected(inv) != 0 || !stone.is(Items.STONE)
                || stone.getCount() != 64 || !inv.getItem(1).is(Items.STONE)
                || inv.getItem(1).getCount() != 64 || Controls.level(rockets) != 1
                || test == Case.OPEN_OFFHAND && !inv.getItem(15).isEmpty()
                || (refill >= 0 ? rockets.getCount() >= 7 || rockets.getCount() < 2 : rockets.getCount() != 7))
            throw new AssertionError(test + " chest=" + chest + " source=" + stored
                    + " slot4=" + fourth + " rockets=" + rockets);
    }
}
