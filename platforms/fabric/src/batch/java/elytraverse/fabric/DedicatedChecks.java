package elytraverse.fabric;

import com.google.gson.Gson;
import elytraverse.client.Place;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import static elytraverse.fabric.Messages.tr;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** The external server process owns setup. Only ordinary client observations reach the pilot. */
public final class DedicatedChecks implements ClientModInitializer {
    private record Site(int x, int y, int z) {}
    private record Trial(String name, Site start, Site goal, int wings, int stock, boolean logout,
            boolean watchIgnition, int timeoutTicks) {}

    private final int port = Integer.getInteger("elytraverse.testPort");
    private final Path root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
    private final Gson json = new Gson();
    private Trial trial;
    private boolean connecting, joined, submitted, ignited, signalled, touched, manual;
    private int age, settle, ended, index, resumeAt;
    private int minAhead = -1;
    private Journal.Sample last;

    @Override
    public void onInitializeClient() {
        if (!root.endsWith(Path.of("dedicated", Integer.toString(port), "game")))
            throw new IllegalStateException("Wrong dedicated test directory");
        Settings.INSTANCE.diagnostics = Settings.INSTANCE.batch = true;
        Settings.INSTANCE.delay = 10;
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            try {
                tick(mc);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private void report(String stage, Object data) throws IOException {
        Path temp = root.resolve("staging.tmp");
        Files.writeString(temp, json.toJson(data));
        Files.move(temp, root.resolve(index + "." + stage));
    }

    private int stock(Minecraft mc) {
        var inv = mc.player.getInventory();
        int count = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var item = inv.getItem(i);
            if (item.is(Items.FIREWORK_ROCKET) && Controls.level(item) == 1) count += item.getCount();
        }
        return count;
    }

    private void press(NavigationScreen screen, String label) {
        var button = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && b.getMessage().getString().equals(label)).findFirst()
                .orElseThrow();
        BatchWorld.press(button);
    }

    private EditBox seedField(NavigationScreen screen) {
        return screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .toList().getLast();
    }

    private void serverSettings(Minecraft mc) {
        String address = mc.getCurrentServer().ip;
        var here = ServerScope.address(address);
        // Exercise all 64 bits without using the actual test world's seed.
        Long sample = Long.MIN_VALUE + 1;
        var screen = new NavigationScreen(null, NavigationScreen.Page.STRATEGY);
        Game.open(mc, screen);
        var input = seedField(screen);
        input.setFocused(true);
        input.setValue("0");
        screen.tick();
        if (here.seed().value() != null)
            throw new AssertionError("Persisted a partial seed while typing");
        input.setFocused(false);
        screen.tick();
        if (!Long.valueOf(0).equals(here.seed().value()))
            throw new AssertionError("Seed not saved on focus loss");
        input.setValue(sample.toString());
        screen.onClose();
        if (Game.screen(mc) != null || !sample.equals(here.seed().value()))
            throw new AssertionError("Server seed not saved on close");
        if (!sample.equals(ServerScope.address(" " + address + " ").seed().value())
                || ServerScope.address("other.invalid").seed().value() != null)
            throw new AssertionError("Incorrect server seed scope");
        if (Elytraverse.available(mc) || Places.get(mc) != null || Elytraverse.active != null)
            throw new AssertionError("Editing the seed enabled navigation");

        screen = new NavigationScreen(null, NavigationScreen.Page.STRATEGY);
        Game.open(mc, screen);
        if (!sample.toString().equals(seedField(screen).getValue()))
            throw new AssertionError("Server seed did not round-trip");
        seedField(screen).setValue("9223372036854775808");
        screen.onClose();
        if (Game.screen(mc) != screen || !sample.equals(here.seed().value()))
            throw new AssertionError("Out-of-range seed accepted or overwrote the previous value");
        seedField(screen).setValue(sample.toString());
        press(screen, tr("strategy.server", tr("common.off")));
        if (!Elytraverse.available(mc) || !sample.equals(Places.get(mc).seed()))
            throw new AssertionError("Saved seed unavailable after opt-in");
        if (!Settings.load().enabled(here) || Settings.load().enabled(ServerScope.address("other.invalid")))
            throw new AssertionError("Server preference was not isolated");
        press(screen, tr("strategy.server", tr("common.on")));
        if (Settings.load().enabled(here) || Places.get(mc) != null)
            throw new AssertionError("Opt-out not saved");
        press(screen, tr("strategy.server", tr("common.off")));
        press(screen, tr("strategy.logout", tr("common.off")));
        screen.onClose();
        if (!here.seed().save(0L)) throw new AssertionError("Cannot update seed fixture");
        screen = new NavigationScreen(null, NavigationScreen.Page.STRATEGY);
        Game.open(mc, screen);
        if (!"0".equals(seedField(screen).getValue()) || !Long.valueOf(0).equals(Places.get(mc).seed()))
            throw new AssertionError("Displayed seed disagrees with navigation");
        seedField(screen).setValue("");
        press(screen, tr("menu.display"));
        var cleared = here.seed();
        if (cleared.readOnly() || cleared.value() != null || Places.get(mc).seed() != null)
            throw new AssertionError("Switching tabs did not clear the server seed");
        screen.onClose();
        if (!Settings.load().disconnectOnDiversion) throw new AssertionError("Exit setting not saved");
    }

    // Only inspect chunks the client already has. Never feed the measurement
    // back into the controller or request terrain from the test server.
    private void sampleAhead(Minecraft mc) {
        if (mc.level == null || !last.gliding() || last.v().horizontal() < .5) return;
        var dir = last.v().scale(1 / last.v().horizontal());
        int distance = 0;
        while (distance < 128) {
            var p = last.p().add(dir.scale(distance + 8));
            if (mc.level.getChunkSource().getChunk((int) Math.floor(p.x()) >> 4,
                    (int) Math.floor(p.z()) >> 4, ChunkStatus.FULL, false) == null) break;
            distance += 8;
        }
        minAhead = minAhead < 0 ? distance : Math.min(minAhead, distance);
    }

    private void tick(Minecraft mc) throws IOException {
        if (++age > (submitted ? trial.timeoutTicks() : 600))
            throw new IllegalStateException("Stalled at " + index + " screen="
                    + Game.screen(mc) + " last=" + last);
        if (Files.exists(root.resolve("stop"))) {
            mc.stop();
            return;
        }
        if (!connecting) {
            var screen = Game.screen(mc);
            if (screen == null || Game.overlay(mc)) return;
            if (index == 0 ? !(screen instanceof TitleScreen) : !Files.exists(root.resolve("rejoin"))) return;
            connecting = true;
            String address = "127.0.0.1:" + port;
            ConnectScreen.startConnecting(screen, mc, ServerAddress.parseString(address),
                    new ServerData("Loopback", address, ServerData.Type.OTHER), false, null);
            return;
        }
        if (!joined) {
            if (!Elytraverse.remote(mc) || Game.screen(mc) != null || Game.overlay(mc)) return;
            if (Elytraverse.active != null || Elytraverse.available(mc) != (index > 0)
                    || (Places.get(mc) != null) != (index > 0))
                throw new AssertionError("Unexpected server flight preference on join " + index);
            if (index > 0) {
                // Reconnect only in this harness, after the server observed the logout.
                if (mc.player.tickCount < 20) return;
                report("rejoined", Map.of("last", Journal.Sample.capture(mc.player), "stock", stock(mc)));
                joined = true;
                return;
            }
            serverSettings(mc);
            var test = new Place("Test", 0, 80, 0, 0, null);
            var book = Places.get(mc);
            String address = mc.getCurrentServer().ip;
            String dimension = GameData.dimension(mc.level);
            if (!book.file.equals(ServerScope.address(" " + address + " ").places(dimension))
                    || book.file.equals(ServerScope.address("other.invalid").places(dimension))
                    || book.file.equals(ServerScope.address(address).places("minecraft:the_nether")))
                throw new AssertionError("Incorrect server or dimension scope");
            if (!book.replace(null, test)) throw new AssertionError("Cannot save place");
            Places.reset();
            if (Places.get(mc).seed() != null) throw new AssertionError("Cleared seed reappeared on reload");
            if (!Places.get(mc).ordered().equals(java.util.List.of(test)))
                throw new AssertionError("Cannot reload place");
            joined = true;
            report("ready", true);
        }
        if (trial == null) {
            Path input = root.resolve(index + ".trial");
            if (!Files.exists(input)) return;
            trial = json.fromJson(Files.readString(input), Trial.class);
            age = 0;
        }
        if (mc.isPaused() || Game.screen(mc) instanceof PauseScreen) throw new AssertionError("Paused a remote session");
        if (mc.player != null) last = Journal.Sample.capture(mc.player);
        if (!submitted) {
            // A second world generation can change the sampled canopy. Keep
            // the original coordinates and report a setup failure separately.
            if (trial.name.startsWith("natural-") && age == 120) {
                report("result", Map.of("reason", "SETUP_FAILED", "last", last));
                trial = null;
                index++;
                age = settle = 0;
                return;
            }
            if (!Elytraverse.available(mc) || Game.screen(mc) != null || Game.overlay(mc)
                    || !mc.player.onGround() || mc.player.isFallFlying()
                    || mc.player.distanceToSqr(trial.start.x + .5, trial.start.y, trial.start.z + .5) > 1e-6
                    || stock(mc) != trial.stock || Controls.wings(mc.player) != trial.wings) {
                settle = 0;
                return;
            }
            if (++settle < 35) return;
            if (trial.name.startsWith("natural-")) {
                var feet = new BlockPos(trial.start.x, trial.start.y, trial.start.z);
                report("site", Map.of("feet", mc.level.getBlockState(feet).toString(),
                        "head", mc.level.getBlockState(feet.above()).toString(),
                        "floor", mc.level.getBlockState(feet.below()).toString()));
            }
            Settings.INSTANCE.disconnectOnDiversion = trial.logout;
            minAhead = -1;
            Elytraverse.depart(mc, new Place(trial.name, trial.goal.x, trial.goal.y, trial.goal.z, 0, null));
            submitted = true;
            age = 0;
            return;
        }
        var active = Elytraverse.active;
        if (trial.name.startsWith("natural-") && age % 5 == 0) sampleAhead(mc);
        if (trial.watchIgnition && !ignited && active != null && active.flying() && active.current().requested() > 0) {
            report("ignition", last);
            ignited = true;
        }
        if (!signalled && last.gliding()
                && Math.hypot(last.p().x() - trial.start.x - .5, last.p().z() - trial.start.z - .5) > 6) {
            report("air", Map.of("run", Elytraverse.lastDirectory.getFileName().toString(), "last", last));
            signalled = true;
            if (trial.name.equals("redirect"))
                Elytraverse.choose(mc, new Place("New", 40, trial.start.y, 160, 0, null), Elytraverse.active);
            if (trial.name.equals("resume")) {
                resumeAt = mc.player.tickCount + active.current().boostLeft();
                Elytraverse.stop("CANCELLED");
                Elytraverse.toggleServer(mc);
                if (Elytraverse.available(mc) || Places.get(mc) != null)
                    throw new AssertionError("Opt-out did not disable navigation");
                manual = true;
                return; // Let the normal client tick observe a disabled connection.
            }
        }
        if (manual) {
            if (!Elytraverse.available(mc)) Elytraverse.toggleServer(mc);
            if (!Elytraverse.available(mc) || !last.gliding()) throw new AssertionError("Lost manual glide");
            if (!GlideWatch.ready(mc.player)) return;
            if (mc.player.tickCount < resumeAt) throw new AssertionError("Opt-out shortened rocket hold");
            Elytraverse.depart(mc, new Place("Resume", 40, trial.start.y, 160, 0, null));
            manual = false;
        }
        active = Elytraverse.active;
        if (!touched && active != null && active.diverting() && active.standing()) {
            report("touch", last);
            touched = true;
            if (trial.name.equals("divert-cancel")) Elytraverse.stop("CANCELLED");
        }
        String reason = Elytraverse.lastResult;
        if (reason == null) return;
        if (++ended < 12) return;
        boolean left = mc.level == null && mc.getConnection() == null;
        report("result", Map.of("reason", reason, "left", left, "last", last,
                "stock", left ? -1 : stock(mc), "minAhead", minAhead,
                "run", Elytraverse.lastDirectory.getFileName().toString()));
        System.out.println("DEDICATED " + trial.name + " " + reason + " disconnected=" + left);
        if (left && trial.name.endsWith("-exit")) connecting = joined = false;
        trial = null;
        submitted = ignited = signalled = touched = false;
        index++;
        age = settle = ended = 0;
    }
}
