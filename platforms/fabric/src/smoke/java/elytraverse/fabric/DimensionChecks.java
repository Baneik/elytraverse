package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Endurance;
import elytraverse.core.Replay;
import elytraverse.core.Terrain;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static elytraverse.fabric.Elytraverse.*;

final class DimensionChecks {
    private static final int X = 512;

    static void run(ClientGameTestContext ctx) {
        try (var world = ctx.worldBuilder().setUseConsistentSettings(false)
                .adjustSettings(s -> s.setSeed("20261230")).create()) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(mc -> {
                mc.options.renderDistance().set(12);
                mc.options.broadcastOptions();
                var settings = Settings.INSTANCE;
                settings.delay = 0;
                settings.cap = -1;
                settings.endurance = true;
                settings.cycleFloor = Endurance.DEFAULT_FLOOR;
                settings.netherFloor = Settings.DEFAULT_NETHER_FLOOR;
            });
            fly(ctx, world, true, 128, 1792);
            fly(ctx, world, false, 160, 2304);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static Place point(int y, int z) {
        return new Place("Destination", X, y, z, 0, null);
    }

    private static void roof(Minecraft mc) {
        var level = mc.level;
        if (!level.getBlockState(new BlockPos(X, 127, 0)).is(Blocks.BEDROCK)
                || Survey.allowsEndurance(level, 127.99, point(128, 2000).target())
                || Survey.allowsEndurance(level, 128, point(127, 2000).target())
                || Survey.allowsEndurance(level, 128, point(126, 2000).target())
                || !Survey.allowsEndurance(level, 128, point(128, 2000).target()))
            throw new AssertionError("Nether roof boundary");

        var menu = new NavigationScreen(null, NavigationScreen.Page.STRATEGY);
        Game.open(mc, menu);
        var field = menu.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .toList().getLast();
        if (!field.getValue().equals("160")) throw new AssertionError("roof preset");
        field.setValue("127");
        menu.onClose();
        if (Game.screen(mc) != menu) throw new AssertionError("unsafe roof floor");
        field.setValue("176");
        menu.onClose();
        var saved = Settings.load();
        if (Game.screen(mc) != null || saved.netherFloor != 176 || saved.cycleFloor != Endurance.DEFAULT_FLOOR)
            throw new AssertionError("shared or lost roof floor");
        Settings.INSTANCE.netherFloor = Settings.DEFAULT_NETHER_FLOOR;
        Settings.INSTANCE.save();
        depart(mc, point(128, 64));
        if (active == null || active.survey.cycleFloor != null) throw new AssertionError("short roof leg");
        stop("CANCELLED");
    }

    private static void fly(ClientGameTestContext ctx, TestSingleplayerContext world,
            boolean nether, int y, int distance) throws IOException {
        var dimension = nether ? Level.NETHER : Level.END;
        world.getServer().runOnServer(server -> {
            server.setDifficulty(Difficulty.PEACEFUL, true);
            var level = server.getLevel(dimension);
            var player = server.getPlayerList().getPlayers().getFirst();
            // Leave the natural bedrock intact. Only the End needs two test platforms.
            if (!nether) {
                for (int z : new int[]{0, distance})
                    for (int dx = -4; dx <= 4; dx++)
                        for (int dz = -4; dz <= 4; dz++)
                            level.setBlock(new BlockPos(X + dx, y - 1, z + dz), Blocks.END_STONE.defaultBlockState(), 2);
            }
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(level, X + .5, y, .5, Set.of(), 0, 0, false);
            player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            var rockets = new ItemStack(Items.FIREWORK_ROCKET, 16);
            rockets.set(DataComponents.FIREWORKS, new Fireworks(1, List.of()));
            player.setItemSlot(EquipmentSlot.MAINHAND, rockets);
        });
        world.getConnection().waitForClientboundPackets();
        ctx.waitFor(mc -> mc.level != null && mc.level.dimension() == dimension && mc.player != null
                && mc.player.onGround() && mc.player.distanceToSqr(X + .5, y, .5) < .001
                && mc.level.hasChunkAt(new BlockPos(X, y, 96)), 600);
        ctx.waitTicks(30);
        int floor = nether ? Settings.DEFAULT_NETHER_FLOOR : Endurance.DEFAULT_FLOOR;
        ctx.runOnClient(mc -> {
            if (nether) roof(mc);
            depart(mc, point(y, distance));
            if (active == null || active.survey.cycleFloor == null || active.survey.cycleFloor != floor
                    || nether && active.survey.target.drop() != 0
                    || active.survey.read(new Terrain.Cell(X, y, distance)) != Terrain.Block.UNKNOWN)
                throw new AssertionError("long-range departure " + lastResult);
            if (!nether) {
                var view = new Survey(mc.level, active.survey.start, point(y, 64).target(), active.survey.gear,
                        active.survey.count, true);
                if (view.read(new Terrain.Cell(X, y - 1, 64)) != Terrain.Block.AIR
                        || NavigationScreen.standable(new Terrain(view.bounds, view::read), view.target))
                    throw new AssertionError("accepted an unsupported End destination");
            }
        });
        ctx.waitFor(mc -> lastResult != null, 4000);
        var dir = ctx.computeOnClient(mc -> lastDirectory);
        if (!"SUCCESS".equals(lastResult)) throw new AssertionError(dimension + " " + lastResult + " " + dir);
        ctx.waitFor(mc -> dir.equals(Journal.latest), 200);
        var flight = Files.readString(dir.resolve("selected.flight"));
        var end = CruiseAudit.check(flight, 1);
        if (end.result() != Replay.Result.SUCCESS || !flight.contains("# cycle-floor " + floor)
                || !Files.readString(dir.resolve("events.jsonl")).contains("\"CYCLE\""))
            throw new AssertionError("missing cycle or replay failure " + dir);
        System.out.println("DIMENSION VERIFIED " + (nether ? "NETHER" : "END") + " floor=" + floor
                + " ticks=" + end.tick() + " rockets=" + end.requested());
    }
}
