package elytraverse.fabric;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;

import java.util.List;

final class NaturalTrials {

    // Select a full support before asking the solver. Never retry a different goal based on its
    // result.
    private static BlockPos surface(net.minecraft.server.level.ServerLevel world, int x, int z) {
        for (int r = 0; r <= 16; r++)
            for (int i = -r; i <= r; i++)
                for (int j = -r; j <= r; j++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) != r) continue;
                    world.getChunk((x + i) >> 4, (z + j) >> 4);
                    int y =
                            world.getHeight(
                                    net.minecraft.world.level.levelgen.Heightmap.Types
                                            .MOTION_BLOCKING,
                                    x + i,
                                    z + j);
                    BlockPos point = new BlockPos(x + i, y, z + j);
                    var state = world.getBlockState(point.below());
                    if (!state.getFluidState().isEmpty()
                            || !state.isCollisionShapeFullBlock(world, point.below())) continue;
                    return point;
                }
        return null;
    }

    static void run(ClientGameTestContext ctx, String seed) {
        int distance = Integer.getInteger("elytraverse.distance", 100);
        String[] fractions = System.getProperty("elytraverse.offset", ".5,.5").split(",");
        double fx = Double.parseDouble(fractions[0]), fz = Double.parseDouble(fractions[1]);
        try (var world =
                ctx.worldBuilder()
                        .setUseConsistentSettings(false)
                        .adjustSettings(s -> s.setSeed(seed))
                        .create()) {
            world.getConnection().waitForChunksDownload();
            ctx.runOnClient(
                    mc -> {
                        mc.options.renderDistance().set(Integer.getInteger("elytraverse.sight", 7));
                        mc.options.broadcastOptions();
                    });
            ctx.waitTicks(60);
            var origin =
                    world.getServer()
                            .computeOnServer(
                                    s -> {
                                        var p = s.getPlayerList().getPlayers().getFirst();
                                        var anchor = System.getProperty("elytraverse.origin");
                                        if (anchor == null)
                                            return surface(
                                                    s.overworld(), p.getBlockX(), p.getBlockZ());
                                        var a = anchor.split(",");
                                        if (a.length == 3)
                                            return new BlockPos(
                                                    Integer.parseInt(a[0]),
                                                    Integer.parseInt(a[1]),
                                                    Integer.parseInt(a[2]));
                                        return surface(
                                                s.overworld(),
                                                Integer.parseInt(a[0]),
                                                Integer.parseInt(a[1]));
                                    });
            System.out.println("NATURAL START " + origin);
            if (origin == null) return;
            world.getServer()
                    .runOnServer(
                            s ->
                                    System.out.println(
                                            "NATURAL SUPPORT "
                                                    + s.overworld().getBlockState(origin.below())
                                                    + " FEET "
                                                    + s.overworld().getBlockState(origin)
                                                    + " HEAD "
                                                    + s.overworld().getBlockState(origin.above())));
            var chosen = System.getProperty("elytraverse.goal");
            double angle = Math.toRadians(Integer.getInteger("elytraverse.angle", 0));
            int dx = (int) Math.round(distance * Math.sin(angle)),
                    dz = (int) Math.round(distance * Math.cos(angle));
            int[][] offsets = {{dx, dz}, {dz, -dx}, {-dx, -dz}, {-dz, dx}};
            if (chosen != null) offsets = new int[][] {{0, 0}};
            for (int[] offset : offsets) {
                var goal =
                        world.getServer()
                                .computeOnServer(
                                        s -> {
                                            var p = s.getPlayerList().getPlayers().getFirst();
                                            p.setGameMode(GameType.SURVIVAL);
                                            p.teleportTo(
                                                    origin.getX() + fx,
                                                    origin.getY(),
                                                    origin.getZ() + fz);
                                            p.setItemSlot(
                                                    EquipmentSlot.CHEST,
                                                    new ItemStack(Items.ELYTRA));
                                            var stack = new ItemStack(Items.FIREWORK_ROCKET, 32);
                                            stack.set(
                                                    DataComponents.FIREWORKS,
                                                    new Fireworks(
                                                            Integer.getInteger(
                                                                    "elytraverse.level", 1),
                                                            List.of()));
                                            p.setItemSlot(EquipmentSlot.MAINHAND, stack);
                                            if (chosen != null) {
                                                var coords = chosen.split(",");
                                                var fixed =
                                                        new BlockPos(
                                                                Integer.parseInt(coords[0]),
                                                                Integer.parseInt(coords[1]),
                                                                Integer.parseInt(coords[2]));
                                                s.overworld()
                                                        .getChunk(
                                                                fixed.getX() >> 4,
                                                                fixed.getZ() >> 4);
                                                return fixed;
                                            }
                                            return surface(
                                                    s.overworld(),
                                                    origin.getX() + offset[0],
                                                    origin.getZ() + offset[1]);
                                        });
                world.getConnection().waitForClientboundPackets();
                ctx.waitTicks(Integer.getInteger("elytraverse.settle", 55));
                System.out.println("NATURAL GOAL " + goal);
                if (goal == null) continue;
                world.getServer()
                        .runOnServer(
                                s ->
                                        System.out.println(
                                                "NATURAL PAD "
                                                        + s.overworld().getBlockState(goal.below())
                                                        + " FEET "
                                                        + s.overworld().getBlockState(goal)
                                                        + " HEAD "
                                                        + s.overworld()
                                                                .getBlockState(goal.above())));
                if (Math.hypot(goal.getX() - origin.getX(), goal.getZ() - origin.getZ()) > 240)
                    ctx.runOnClient(
                            mc -> {
                                if (mc.level
                                                .getChunkSource()
                                                .getChunk(
                                                        goal.getX() >> 4,
                                                        goal.getZ() >> 4,
                                                        net.minecraft.world.level.chunk.status
                                                                .ChunkStatus.FULL,
                                                        false)
                                        != null) throw new AssertionError("Target already loaded");
                            });
                boolean ui = Boolean.getBoolean("elytraverse.ui");
                if (ui) NavigationChecks.select(ctx, goal);
                else
                    ctx.runOnClient(
                            mc ->
                                    mc.getConnection()
                                            .sendCommand(
                                                    "et plan "
                                                            + goal.getX()
                                                            + " "
                                                            + goal.getY()
                                                            + " "
                                                            + goal.getZ()
                                                            + " 16"));
                ctx.waitFor(mc -> Elytraverse.ready() || Elytraverse.lastResult != null, 500);
                if (!ui && ctx.computeOnClient(mc -> Elytraverse.ready()))
                    ctx.runOnClient(
                            mc ->
                                    mc.getConnection()
                                            .sendCommand(
                                                    Boolean.getBoolean("elytraverse.divert")
                                                            ? "et start divert"
                                                            : "et start"));
                ctx.waitFor(mc -> Elytraverse.lastResult != null, 3000);
                ctx.waitTicks(8);
                ctx.runOnClient(
                        mc ->
                                System.out.println(
                                        "NATURAL RESULT "
                                                + Elytraverse.lastResult
                                                + " "
                                                + Elytraverse.lastDirectory.getFileName()));
                if (ctx.computeOnClient(
                        mc -> !mc.player.onGround() || "DIVERTED".equals(Elytraverse.lastResult))) {
                    FlightSmoke.verifyPause(ctx);
                    break;
                }
            }
        }
    }
}
