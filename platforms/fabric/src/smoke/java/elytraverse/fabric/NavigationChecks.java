package elytraverse.fabric;

import elytraverse.client.FlightMonitor;

import elytraverse.client.Place;
import elytraverse.core.CruiseAudit;
import elytraverse.core.Endurance;
import elytraverse.core.Guidance;
import elytraverse.core.Physics;
import elytraverse.core.Replay;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;

import static elytraverse.fabric.Messages.tr;
import static elytraverse.fabric.Elytraverse.*;

import static com.mojang.blaze3d.platform.InputConstants.*;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

final class NavigationChecks {
    static void select(ClientGameTestContext ctx, BlockPos goal) {
        String label = goal.getX() + " / " + goal.getY() + " / " + goal.getZ();
        ctx.getInput().pressKey(KEY_GRAVE);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton(tr("menu.manage"));
        ctx.clickScreenButton(tr("menu.strategy"));
        fields(ctx, "2", "16");
        ctx.clickScreenButton(tr("menu.places"));
        ctx.clickScreenButton(tr("places.add"));
        fields(ctx, label, "" + goal.getX(), "" + goal.getY(), "" + goal.getZ());
        ctx.clickScreenButton(tr("places.save"));
        ctx.clickScreenButton(tr("common.done"));
        ctx.clickScreenButton(label);
        ctx.waitTicks(3);
        ctx.takeScreenshot("lab-natural");
    }

    static void menu(ClientGameTestContext ctx) {
        if (!FabricLoader.getInstance().isModLoaded("modmenu")) return;
        ctx.runOnClient(
                mc -> {
                    try {
                        var api = Class.forName("com.terraformersmc.modmenu.api.ModMenuApi");
                        var entry =
                                FabricLoader.getInstance().getEntrypoints("modmenu", api).stream()
                                        .filter(
                                                e ->
                                                        e.getClass()
                                                                .getName()
                                                                .equals("elytraverse.fabric.MenuIntegration"))
                                        .findFirst()
                                        .orElseThrow();
                        var factory = api.getMethod("getModConfigScreenFactory").invoke(entry);
                        var create =
                                Class.forName("com.terraformersmc.modmenu.api.ConfigScreenFactory")
                                        .getMethod("create", Screen.class);
                        mc.gui.setScreen((Screen) create.invoke(factory, mc.gui.screen()));
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton(tr("menu.places"));
        ctx.clickScreenButton(tr("common.done"));
        ctx.waitForScreen(TitleScreen.class);
        System.out.println("MOD MENU verified");
    }

    // Only populate the disposable client test world's in-memory group.
    private static void map(ClientGameTestContext ctx) {
        ctx.runOnClient(
                mc -> {
                    try {
                        Object group =
                                Class.forName("xaero.hud.minimap.BuiltInHudModules")
                                        .getField("MINIMAP")
                                        .get(null);
                        for (String method :
                                List.of(
                                        "getCurrentSession",
                                        "getWorldManager",
                                        "getAutoWorld",
                                        "getCurrentWaypointSet"))
                            group = group.getClass().getMethod(method).invoke(group);
                        var type = Class.forName("xaero.common.minimap.waypoints.Waypoint");
                        var constructor =
                                type.getConstructor(
                                        int.class,
                                        int.class,
                                        int.class,
                                        String.class,
                                        String.class,
                                        int.class);
                        for (String label : List.of("地图落点", "无高度", "已禁用")) {
                            var marker = constructor.newInstance(0, 220, 55, label, "A", 1);
                            if (label.equals("无高度"))
                                type.getMethod("setYIncluded", boolean.class).invoke(marker, false);
                            if (label.equals("已禁用"))
                                type.getMethod("setDisabled", boolean.class).invoke(marker, true);
                            group.getClass().getMethod("add", type).invoke(group, marker);
                        }
                        var points = MapPoints.read(mc.level);
                        if (points.items().size() != 2
                                || !points.items().getFirst().name().equals("地图落点")
                                || points.items().getLast().y() != null
                                || Places.get(mc).choices().size() != 1)
                            throw new AssertionError(points);
                    } catch (ReflectiveOperationException e) {
                        throw new AssertionError(e);
                    }
                });
        ctx.getInput().pressKey(KEY_GRAVE);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton("地图落点");
        ctx.waitFor(mc -> ready(), 12);
        interrupt(ctx);
        ctx.waitTicks(3);
        safe(ctx);
        System.out.println("XAERO verified");
    }

    private static void fields(ClientGameTestContext ctx, String... values) {
        ctx.runOnClient(
                mc -> {
                    var boxes =
                            mc.gui.screen().children().stream()
                                    .filter(EditBox.class::isInstance)
                                    .map(EditBox.class::cast)
                                    .toList();
                    for (int i = 0; i < values.length; i++) boxes.get(i).setValue(values[i]);
                });
    }

    private static void clearBindings(ClientGameTestContext ctx) {
        var keys = ctx.getInput();
        for (var key : FlightKeys.values()) {
            ctx.clickScreenButton(ctx.computeOnClient(mc -> key.label()));
            keys.pressKey(KEY_ESCAPE);
            ctx.waitTick();
            ctx.runOnClient(
                    mc -> {
                        if (!(mc.gui.screen() instanceof NavigationScreen menu)
                                || menu.binding()
                                || !key.unbound())
                            throw new AssertionError("Esc failed to clear " + key);
                    });
        }
        ctx.takeScreenshot("lab-unbound");
        ctx.clickScreenButton(tr("common.done"));
        ctx.runOnClient(
                mc -> {
                    for (var key : mc.options.keyMappings)
                        if (key.getName().startsWith("key.elytraverse."))
                            key.setKey(key.getDefaultKey());
                    mc.options.load();
                    var saved = Settings.load();
                    if (saved.interrupt != Settings.UNBOUND
                            || !saved.modifiers.isEmpty()
                            || !FlightKeys.SETTINGS.unbound()
                            || !FlightKeys.DESTINATION.unbound()
                            || !FlightKeys.INTERRUPT.instruction().equals("/et stop")
                            || !FlightKeys.DESTINATION.instruction().equals("/et start"))
                        throw new AssertionError("unbound state lost on reload");
                });
        keys.pressKey(KEY_G);
        keys.pressKey(KEY_GRAVE);
        ctx.waitTicks(2);
        safe(ctx);
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.diagnostics = false;
            mc.getConnection().sendCommand("elytraverse record");
        });
        ctx.waitTick();
        interrupt(ctx);
        ctx.waitTicks(2);
        ctx.runOnClient(
                mc -> {
                    if (active == null || !active.recording || !active.log.detailed)
                        throw new AssertionError("manual recording requires a detailed trace");
                    mc.getConnection().sendCommand("et stop");
                });
        ctx.waitTicks(2);
        safe(ctx);
        ctx.runOnClient(
                mc -> {
                    Settings.INSTANCE.diagnostics = true;
                    for (var key : FlightKeys.values()) key.restore();
                });
        keys.pressKey(KEY_G);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton(tr("menu.keys"));
    }

    static void interrupt(ClientGameTestContext ctx) {
        var keys = ctx.getInput();
        keys.pressKey(KEY_LCONTROL);
        ctx.waitTick();
        keys.pressKey(KEY_LCONTROL);
    }

    private static void safe(ClientGameTestContext ctx) {
        ctx.runOnClient(
                mc -> {
                    if (mc.gui.screen() != null
                            || active != null
                            || !mc.player.onGround()
                            || mc.player.getInventory().getSelectedSlot() != 0
                            || mc.player.getInventory().getItem(1).getCount() != 8)
                        throw new AssertionError("Unexpected launch, item use or menu");
                });
    }

    static void cancelWheel(ClientGameTestContext ctx, boolean escape) {
        var keys = ctx.getInput();
        keys.holdKey(KEY_GRAVE);
        ctx.waitTicks(6);
        ctx.runOnClient(mc -> {
            var wheel = FlightKeys.wheel;
            if (wheel == null || !wheel.cancelRow(0) || !tr("common.cancel").equals(wheel.row(0)))
                throw new AssertionError("expected cancel as the initial choice");
        });
        keys.scroll(-1);
        ctx.waitTick();
        ctx.runOnClient(mc -> {
            if (FlightKeys.wheel.chosen() == null || !FlightKeys.wheel.cancelRow(-1))
                throw new AssertionError("missing cancel above the first place");
        });
        if (escape) keys.pressKey(KEY_ESCAPE);
        else keys.scroll(1);
        ctx.waitTicks(2);
        if (!escape) ctx.takeScreenshot("lab-wheel-cancel");
        keys.releaseKey(KEY_GRAVE);
        ctx.waitTicks(3);
        ctx.runOnClient(mc -> {
            if (FlightKeys.wheel != null || mc.gui.screen() != null || mc.isPaused())
                throw new AssertionError("cancel opened a menu or paused the game");
        });
    }

    static void checkView(Minecraft mc, CameraType mode, Physics.Look expected) {
        var camera = mc.gameRenderer.mainCamera();
        if (mc.options.getCameraType() != mode
                || Math.abs(Math.IEEEremainder(camera.yRot() - expected.yaw(), 360)) > .001
                || Math.abs(camera.xRot() - expected.pitch()) > .001)
            throw new AssertionError(
                    "expected "
                            + mode
                            + " "
                            + expected
                            + ", rendered "
                            + mc.options.getCameraType()
                            + " "
                            + camera.yRot()
                            + " "
                            + camera.xRot());
    }

    // Exercise the integrated server's real isPublished() branch without
    // advertising the test world or opening a port on the host machine.
    private static void lan(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        var book = Places.get(mc);
        if (!canPause(mc)) throw new AssertionError("singleplayer pause unavailable");
        try {
            var scope = server.getClass().getDeclaredField("multiplayerScope");
            scope.setAccessible(true);
            var original = scope.get(server);
            try {
                scope.set(server, net.minecraft.server.MinecraftServer.MultiplayerScope.LAN);
                if (!server.isPublished() || !available(mc) || remote(mc) || canPause(mc)
                        || Places.get(mc) != book || book.seed() != server.overworld().getSeed())
                    throw new AssertionError("LAN host lost local navigation or can pause");
            } finally {
                scope.set(server, original);
            }
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static void seeds(Minecraft mc) {
        var book = Places.get(mc);
        if (book == null || book.seed() == null || book.seed() != mc.getSingleplayerServer().overworld().getSeed())
            throw new AssertionError("missing integrated world seed");
        var realm = new com.mojang.realmsclient.dto.RealmsServer();
        realm.id = 42;
        realm.activeSlot = 1;
        var first = ServerScope.of(realm.toServerData("first.invalid"));
        var moved = ServerScope.of(realm.toServerData("other.invalid"));
        realm.activeSlot = 2;
        var second = ServerScope.of(realm.toServerData("first.invalid"));
        realm.id++;
        var unrelated = ServerScope.of(realm.toServerData("first.invalid"));
        if (first == null || !first.id.equals(moved.id) || first.id.equals(second.id)
                || second.id.equals(unrelated.id) || first.id.equals(ServerScope.address("first.invalid").id)
                || !first.places("overworld").equals(moved.places("overworld"))
                || first.places("overworld").equals(second.places("overworld"))
                || first.seed().file().equals(second.seed().file()))
            throw new AssertionError("Realm scope");
        var address = java.util.UUID.randomUUID() + ".invalid";
        var store = ServerScope.address(address).seed();
        var path = store.file();
        if (store.readOnly() || store.value() != null || Files.exists(path)
                || !path.equals(ServerScope.address("  " + address.toUpperCase(java.util.Locale.ROOT) + " ").seed().file())
                || path.equals(ServerScope.address(address + ":25566").seed().file())
                || path.toString().contains(address))
            throw new AssertionError("seed scope");
        try {
            try {
                for (long n : new long[] {Long.MIN_VALUE, Long.MAX_VALUE, 0}) {
                    if (!store.save(n) || !Long.valueOf(n).equals(ServerScope.address(address).seed().value()))
                        throw new AssertionError("server seed round trip");
                }
                var stale = ServerScope.address(address).seed();
                if (!store.save(null) || ServerScope.address(address).seed().value() != null)
                    throw new AssertionError("seed clear");
                if (stale.save(1L) || !stale.readOnly() || stale.value() != null
                        || ServerScope.address(address).seed().value() != null)
                    throw new AssertionError("stale editor restored an externally cleared seed");
                for (String invalid : List.of("", "1.0", "2e4", "9223372036854775808", "[]", "4".repeat(129))) {
                    Files.writeString(path, invalid);
                    var damaged = ServerScope.address(address).seed();
                    if (!damaged.readOnly() || damaged.value() != null || damaged.save(2L)
                            || !Files.readString(path).equals(invalid))
                        throw new AssertionError("damaged seed file");
                }
                if (store.save(1L)) throw new AssertionError("overwritten external change");
            } finally {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        System.out.println("SEED storage and integrated server verified");
    }

    private static void placeFiles(Minecraft mc) {
        try {
            var file = Files.createTempFile("elytraverse-places-", ".json");
            try {
                var zero = new Place("zero", 0, 0, 0, 0, null);
                if (!Settings.write(file, List.of(zero))) throw new AssertionError("write place fixture");
                String valid = Files.readString(file);
                var book = new Places(mc.level, file);
                if (!book.ordered().equals(List.of(zero))) throw new AssertionError("explicit zero coordinates");
                for (String axis : List.of("x", "y", "z")) {
                    var rows = JsonParser.parseString(valid).getAsJsonArray();
                    rows.get(0).getAsJsonObject().remove(axis);
                    String invalid = rows.toString();
                    Files.writeString(file, invalid);
                    book.reload();
                    if (book.warning().isEmpty() || !book.ordered().isEmpty() || book.replace(null, zero)
                            || !Files.readString(file).equals(invalid))
                        throw new AssertionError("missing " + axis + " did not protect the file");
                }
                Files.writeString(file, valid);
                book.reload();
                if (!book.warning().isEmpty() || !book.replace(book.ordered().getFirst(), zero.withPin(1)))
                    throw new AssertionError("repaired place file stayed read-only");
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void placeSupport() {
        var target = new Place("slab", 0, 177, 24, 0, null).target();
        var map = new Terrain(new Terrain.Box(new Terrain.Cell(0, 174, 24), new Terrain.Cell(0, 180, 24)));
        var base = new Terrain.Cell(0, 176, 24);
        var head = new Terrain.Cell(0, 178, 24);
        var slab = new Terrain.Block(Terrain.Shape.PARTIAL, "pad",
                List.of(new Terrain.Part(0, 0, 0, 1, .5, 1)));
        map.fill(0, new Terrain.Box(base, base), Survey.HAZARD);
        if (NavigationScreen.standable(map, target)) throw new AssertionError("dangerous place");
        map.fill(0, new Terrain.Box(base, base), slab);
        if (!NavigationScreen.standable(map, target) || map.resolve(target).center().y() != 176.5)
            throw new AssertionError("slab place rejected");
        map.fill(0, new Terrain.Box(head, head), Survey.SOLID);
        if (NavigationScreen.standable(map, target)) throw new AssertionError("blocked place");
    }

    static Physics.Look fly(ClientGameTestContext ctx) {
        var keys = ctx.getInput();
        ctx.runOnClient(
                mc -> {
                    seeds(mc);
                    lan(mc);
                    placeFiles(mc);
                    placeSupport();
                    var settings = Settings.INSTANCE;
                    settings.delay = 40;
                    settings.cap = -1;
                    if (Settings.keyCode("341") != KEY_LCONTROL || Settings.keyCode("96") != KEY_GRAVE
                            || Settings.keyCode("71") != KEY_G || Settings.keyCode("key.keyboard.g") != KEY_G)
                        throw new AssertionError("Keyboard migration");
                    settings.interrupt = -1;
                    settings.modifiers.clear();
                    settings.showRoute = true;
                    settings.diagnostics = false;
                    settings.autoThirdPerson = false;
                    settings.endurance = false;
                    settings.cycleFloor = Endurance.DEFAULT_FLOOR;
                    mc.options.setCameraType(CameraType.FIRST_PERSON);
                    settings.restore = true;
                    mc.gui.toastManager().clear();
                });
        if (MapPoints.installed() && Boolean.getBoolean("elytraverse.ui")) map(ctx);
        keys.pressKey(KEY_G);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton(tr("strategy.camera", tr("common.off")));
        ctx.runOnClient(
                mc -> {
                    var screen = mc.gui.screen();
                    String language = System.getProperty("elytraverse.language");
                    if (language != null) {
                        String expected = language.equals("zh_cn") ? "鞘翅导航设置" : "Elytraverse Settings";
                        if (!screen.getTitle().getString().equals(expected))
                            throw new AssertionError("Wrong language for " + language);
                    }
                    long buttons = screen.children().stream().filter(Button.class::isInstance).count();
                    if (screen.children().stream().filter(EditBox.class::isInstance).count() != 2)
                        throw new AssertionError("manual seed entry in singleplayer");
                    if (buttons != 10) throw new AssertionError("unexpected strategy controls " + buttons);
                    if (!tr("display.opacity", 75).endsWith("75%")
                            || !tr("chat.rerouted", "100% 云").contains("100% 云"))
                        throw new AssertionError("invalid translation formatting");
                    String takeover = tr("hud.takeover", FlightKeys.INTERRUPT.instruction());
                    String rockets = tr("hud.rockets", 1, 3);
                    String bar = FlightHud.status(mc.font, 286, tr("hud.pending", "Camp".repeat(24)),
                            tr("hud.distance", 300), 42, rockets, tr("hud.estimate", 1), takeover);
                    if (mc.font.width(bar) > 286 || !bar.endsWith(takeover) || !bar.contains(rockets))
                        throw new AssertionError("clipped flight controls " + bar);
                    for (String distance : List.of("", tr("hud.distance", 300))) {
                        String pending = FlightHud.status(mc.font, 286, tr("hud.pending", "Camp".repeat(24)),
                                distance, 42, rockets, "", "");
                        if (!pending.endsWith(rockets) || mc.font.width(pending) > 286)
                            throw new AssertionError("clipped rocket count " + pending);
                        String diversion = FlightHud.status(mc.font, 360, tr("stage.divert"), distance,
                                42, rockets, "", takeover);
                        if (!diversion.startsWith(tr("stage.divert")) || !diversion.contains(rockets)
                                || !diversion.endsWith(takeover) || mc.font.width(diversion) > 360)
                            throw new AssertionError("missing diversion controls " + diversion);
                    }
                });
        ctx.takeScreenshot("lab-settings");
        fields(ctx, "2", "0");
        ctx.clickScreenButton(tr("menu.places"));
        ctx.runOnClient(mc -> {
            if (Settings.load().cap != 0) throw new AssertionError("zero rocket cap lost");
        });
        ctx.clickScreenButton(tr("menu.strategy"));
        fields(ctx, "2", Integer.toString(RocketSupply.MAX + 1));
        ctx.clickScreenButton(tr("menu.places"));
        ctx.clickScreenButton(tr("strategy.endurance", tr("common.off")));
        fields(ctx, "2", "3", Integer.toString(Settings.MAX_FLOOR + 1));
        ctx.clickScreenButton(tr("menu.places"));
        fields(ctx, "2", "3", "256");
        ctx.takeScreenshot("lab-endurance");
        ctx.clickScreenButton(tr("menu.places"));
        ctx.runOnClient(mc -> {
            var saved = Settings.load();
            if (!saved.endurance || saved.cycleFloor != 256)
                throw new AssertionError("lost glide settings");
        });
        ctx.clickScreenButton(tr("places.add"));
        ctx.clickScreenButton(tr("places.current"));
        fields(ctx, "　");
        ctx.runOnClient(
                mc -> {
                    var save =
                            mc.gui.screen().children().stream()
                                    .filter(Button.class::isInstance)
                                    .map(Button.class::cast)
                                    .filter(b -> b.getMessage().getString().equals(tr("places.save")))
                                    .findFirst()
                                    .orElseThrow();
                    if (save.active) throw new AssertionError("blank name");
                });
        fields(ctx, "起点");
        ctx.clickScreenButton(tr("places.save"));
        ctx.clickScreenButton(tr("places.add"));
        fields(ctx, "旧名", "0", "220", "55");
        ctx.takeScreenshot("lab-editor");
        ctx.clickScreenButton(tr("places.save"));
        fields(ctx, "旧名");
        ctx.clickScreenButton(tr("places.pin"));
        ctx.clickScreenButton(tr("places.edit"));
        fields(ctx, "营地");
        ctx.clickScreenButton(tr("places.save"));
        ctx.clickScreenButton(tr("places.add"));
        fields(ctx, "远端", "-200", "110", "3200");
        ctx.clickScreenButton(tr("places.save"));
        ctx.clickScreenButton(tr("places.refresh"));
        ctx.takeScreenshot("lab-places");
        fields(ctx, "远端");
        ctx.clickScreenButton(tr("places.delete"));
        ctx.clickScreenButton(tr("places.confirm"));
        ctx.clickScreenButton(tr("menu.display"));
        ctx.takeScreenshot("lab-display");
        ctx.clickScreenButton(tr("display.diagnostics", tr("common.off")));
        ctx.clickScreenButton(tr("display.layout"));
        ctx.waitForScreen(LayoutScreen.class);
        ctx.takeScreenshot("lab-layout");
        ctx.clickScreenButton(tr("common.done"));
        ctx.clickScreenButton(tr("menu.keys"));
        ctx.takeScreenshot("lab-bindings");
        clearBindings(ctx);
        ctx.clickScreenButton("G");
        keys.holdKey(KEY_X);
        keys.pressKey(KEY_G);
        keys.releaseKey(KEY_X);
        ctx.waitTicks(2);
        ctx.clickScreenButton(tr("common.done"));
        keys.pressKey(KEY_G);
        ctx.waitTicks(2);
        safe(ctx);
        keys.holdKey(KEY_X);
        keys.pressKey(KEY_G);
        keys.releaseKey(KEY_X);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.clickScreenButton(tr("common.done"));
        ctx.runOnClient(mc -> FlightKeys.SETTINGS.restore());
        ctx.runOnClient(
                mc -> {
                    var book = Places.get(mc);
                    book.reload();
                    if (book.ordered().size() != 2
                            || !book.ordered().getFirst().title().equals("#1  营地")
                            || Settings.load().cap != 3
                            || !Settings.load().diagnostics || !Settings.load().autoThirdPerson)
                        throw new AssertionError("settings not restored " + book.ordered());
                    var choice = book.ordered().getFirst();
                    var wheel = new ChoiceWheel(List.of(choice, choice.withPin(12)));
                    if (!wheel.cancelRow(0) || !choice.withPin(12).title().equals(wheel.row(-1))
                            || !choice.title().equals(wheel.row(1))
                            || wheel.row(-2) != null || wheel.row(2) != null)
                        throw new AssertionError("centered cancel and wrapped neighbors");
                    wheel.append(1);
                    wheel.append(2);
                    if (wheel.chosen().pin() != 12) throw new AssertionError("pin 12");
                    wheel.move(1);
                    if (wheel.chosen() != null || !wheel.cancelRow(0))
                        throw new AssertionError("skipped cancel");
                    wheel.move(-1);
                    if (wheel.chosen().pin() != 12) throw new AssertionError("reverse wrap");
                    wheel.move(2);
                    if (wheel.chosen().pin() != 1) throw new AssertionError("wheel wrap");
                });
        safe(ctx);
        keys.holdKey(KEY_LCONTROL);
        ctx.waitTick();
        ctx.runOnClient(
                mc -> {
                    if (!mc.options.keySprint.isDown())
                        throw new AssertionError("idle sprint blocked");
                });
        keys.releaseKey(KEY_LCONTROL);
        ctx.waitTick();
        keys.holdKey(KEY_GRAVE);
        keys.pressKey(KEY_9);
        keys.releaseKey(KEY_GRAVE);
        ctx.waitTicks(2);
        safe(ctx);
        keys.holdKeyFor(KEY_GRAVE, 7);
        ctx.waitTicks(2);
        safe(ctx);
        ctx.runOnClient(mc -> Settings.INSTANCE.delay = 0);
        for (boolean escape : new boolean[] {false, true}) {
            cancelWheel(ctx, escape);
            safe(ctx);
        }
        // Escape must also cancel before the long-press threshold.
        keys.holdKey(KEY_GRAVE);
        keys.pressKey(KEY_ESCAPE);
        keys.releaseKey(KEY_GRAVE);
        ctx.waitTicks(3);
        safe(ctx);
        ctx.runOnClient(mc -> Settings.INSTANCE.delay = 40);
        System.out.println("ZERO DELAY CANCEL verified");
        keys.pressKey(KEY_GRAVE);
        ctx.waitForScreen(NavigationScreen.class);
        ctx.takeScreenshot("lab-select");
        fields(ctx, "营地");
        ctx.clickScreenButton("#1  营地");
        ctx.waitFor(mc -> ready(), 12);
        ctx.waitTicks(3);
        ctx.takeScreenshot("lab-countdown");
        keys.holdKeyFor(KEY_LCONTROL, 12);
        keys.pressKey(KEY_LCONTROL);
        keys.pressKey(KEY_GRAVE);
        ctx.waitTicks(2);
        ctx.runOnClient(
                mc -> {
                    if (active == null || mc.gui.screen() != null)
                        throw new AssertionError("hold or selection cancelled countdown");
                });
        interrupt(ctx);
        ctx.waitTicks(42);
        safe(ctx);
        keys.holdKey(KEY_GRAVE);
        keys.pressKey(KEY_1);
        keys.releaseKey(KEY_GRAVE);
        ctx.waitFor(mc -> ready(), 12);
        ctx.runOnClient(mc -> FlightKeys.INTERRUPT.bind(List.of(KEY_H)));
        keys.pressKey(KEY_H);
        ctx.waitTick();
        ctx.runOnClient(
                mc -> {
                    if (active == null || Settings.load().interrupt != KEY_H)
                        throw new AssertionError("single tap or binding lost");
                });
        keys.pressKey(KEY_H);
        ctx.waitTicks(3);
        safe(ctx);
        ctx.runOnClient(
                mc -> {
                    FlightKeys.INTERRUPT.restore();
                    FlightKeys.DESTINATION.bind(List.of(KEY_H));
                });
        keys.holdKey(KEY_H);
        keys.pressKey(KEY_1);
        keys.releaseKey(KEY_H);
        ctx.waitFor(mc -> ready(), 12);
        keys.holdKeyFor(KEY_W, 2);
        ctx.waitTicks(42);
        ctx.runOnClient(mc -> FlightKeys.DESTINATION.restore());
        safe(ctx);
        keys.holdKey(KEY_GRAVE);
        ctx.waitTicks(6);
        keys.scroll(-1);
        ctx.waitTicks(2);
        ctx.takeScreenshot("lab-wheel");
        ctx.runOnClient(
                mc -> {
                    if (FlightKeys.wheel == null
                            || FlightKeys.wheel.chosen().pin() != 1
                            || mc.player.getInventory().getSelectedSlot() != 0)
                        throw new AssertionError("wheel changed slot or selection");
                });
        keys.releaseKey(KEY_GRAVE);
        ctx.waitFor(mc -> ready(), 12);
        ctx.runOnClient(
                mc -> {
                    mc.player.setYRot(-42);
                    mc.player.setXRot(14);
                    if (active.remainingDelay() <= 20 || active.survey.count != 3)
                        throw new AssertionError("lost wait or cap");
                });
        ctx.waitTicks(20);
        ctx.runOnClient(
                mc -> {
                    if (!mc.player.onGround() || mc.player.getYRot() != -42)
                        throw new AssertionError("early launch or camera lock");
                });
        var initial = new Physics.Look(-42, 14);
        ctx.runOnClient(mc -> checkView(mc, CameraType.FIRST_PERSON, initial));
        // Jump occupies one tick. Deployment and ignition can both occur on the next one.
        ctx.waitFor(mc -> active != null && active.flying() || lastResult != null, 40);
        ctx.runOnClient(
                mc -> {
                    if (active == null || mc.player.isFallFlying())
                        throw new AssertionError("missed jump");
                    checkView(mc, CameraType.FIRST_PERSON, initial);
                });
        ctx.waitFor(mc -> mc.player.isFallFlying() || lastResult != null, 40);
        ctx.waitTicks(6);
        ctx.runOnClient(mc -> checkView(mc, CameraType.THIRD_PERSON_BACK, initial));
        ctx.takeScreenshot("lab-flight");
        // Vanilla discards the first position after closing a screen.
        keys.moveCursor(1, 1);
        ctx.waitTick();
        keys.moveCursor(60, 20);
        ctx.waitTicks(3);
        var observed =
                ctx.computeOnClient(
                        mc -> {
                            if (active == null) throw new AssertionError("free look " + lastResult);
                            var view = new Physics.Look(active.camera.yaw(), active.camera.pitch());
                            if (view.yaw() == initial.yaw() || view.pitch() == initial.pitch())
                                throw new AssertionError("mouse did not turn the camera");
                            checkView(mc, CameraType.THIRD_PERSON_BACK, view);
                            return view;
                        });
        // Xaero legitimately opens its own screens with U and Y once these keys are released.
        for (int key :
                new int[] {
                    KEY_R, KEY_U, KEY_X, KEY_Y, KEY_J, KEY_K
                }) {
            if (MapPoints.installed() && (key == KEY_U || key == KEY_Y)) continue;
            keys.pressKey(key);
        }
        ctx.waitTicks(2);
        ctx.runOnClient(
                mc -> {
                    if (active == null
                            || active.camera.yaw() != observed.yaw()
                            || !Settings.INSTANCE.showRoute
                            || !active.pendingDestination().isEmpty())
                        throw new AssertionError("retired shortcut still active");
                });
        keys.pressKey(KEY_E);
        ctx.waitForScreen(InventoryScreen.class);
        ctx.waitTicks(4);
        ctx.runOnClient(mc -> checkView(mc, CameraType.THIRD_PERSON_BACK, observed));
        keys.pressKey(KEY_ESCAPE);
        ctx.waitFor(mc -> mc.gui.screen() == null, 15);
        ctx.runOnClient(mc -> mc.pauseGame(false));
        ctx.waitFor(mc -> mc.isPaused(), 20);
        int tick = ctx.computeOnClient(mc -> active.current().tick());
        ctx.waitTicks(8);
        ctx.runOnClient(
                mc -> {
                    if (active.current().tick() != tick)
                        throw new AssertionError("advanced during pause");
                    mc.gui.setScreen(null);
                });
        ctx.waitFor(mc -> !mc.isPaused(), 15);
        ctx.waitTick();
        ctx.runOnClient(mc -> checkView(mc, CameraType.THIRD_PERSON_BACK, observed));
        keys.holdKey(KEY_W);
        keys.holdKey(KEY_SPACE);
        keys.holdKey(KEY_LSHIFT);
        ctx.runOnClient(
                mc -> {
                    mc.options.keyUse.setDown(true);
                    mc.options.keyAttack.setDown(true);
                });
        ctx.waitTicks(3);
        ctx.runOnClient(
                mc -> {
                    if (active == null
                            || !mc.options.keyUp.isDown()
                            || !mc.player.input.keyPresses.equals(
                                    net.minecraft.world.entity.player.Input.EMPTY)
                            || mc.options.keyUse.isDown()
                            || mc.options.keyAttack.isDown())
                        throw new AssertionError("manual input leaked into flight " + lastResult);
                });
        keys.releaseKey(KEY_LSHIFT);
        keys.releaseKey(KEY_SPACE);
        keys.releaseKey(KEY_W);
        System.out.println("NAVIGATION CHECKS passed at " + tick + " view=" + observed);
        ctx.waitFor(
                mc -> {
                    if (active == null) throw new AssertionError("early stop " + lastResult);
                    // A pose packet can clear gliding between two samples before the player
                    // briefly loses ground contact. Use the validated end-of-tick sample.
                    if (active.standing()) return true;
                    if (mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK)
                        throw new AssertionError("camera released before stable contact");
                    return false;
                },
                400);
        ctx.runOnClient(
                mc -> {
                    checkView(mc, CameraType.FIRST_PERSON, observed);
                    if (!Controls.look(mc.player).equals(observed)
                            || FlightCamera.forEntity(mc.player) != null)
                        throw new AssertionError("still steering after landing");
                    System.out.println("LANDING HANDOFF tick=" + active.current().tick());
                });
        // Turn during the settlement window. Finishing the log must not reset this new view.
        keys.moveCursor(1, 1);
        ctx.waitTick();
        keys.moveCursor(80, 40);
        ctx.waitTicks(3);
        return ctx.computeOnClient(
                mc -> {
                    var turned = Controls.look(mc.player);
                    if (active == null || turned.equals(observed))
                        throw new AssertionError("could not turn during settlement " + lastResult);
                    checkView(mc, CameraType.FIRST_PERSON, turned);
                    return turned;
                });
    }

    // Return between the two smoke platforms. Each direction stays physically down
    // from final approach until the first vanilla movement tick after arrival.
    static void walkOnArrival(ClientGameTestContext ctx) {
        var keys = ctx.getInput();
        int z = 0;
        for (int direction : new int[] {KEY_W, KEY_A, KEY_S, KEY_D}) {
            var goal = new Place("步行", 0, 220, z, 0, null);
            boolean ordinary = direction == KEY_W || direction == KEY_A;
            ctx.runOnClient(
                    mc -> {
                        Settings.INSTANCE.diagnostics = !ordinary;
                        Settings.INSTANCE.delay = 0;
                        Settings.INSTANCE.cap = 1;
                        mc.player.setYRot(0);
                        mc.player.setXRot(8);
                        depart(mc, goal);
                    });
            ctx.waitFor(
                    mc ->
                            lastResult != null
                                    || mc.player.isFallFlying()
                                            && mc.player.getY() < 222
                                            && goal.target().distance(Controls.position(mc.player))
                                                    < 5,
                    350);
            ctx.runOnClient(
                    mc -> {
                        if (active == null || mc.player.onGround())
                            throw new AssertionError("approach " + lastResult);
                    });
            if (ordinary) {
                ctx.runOnClient(mc -> {
                    if (active.log.detailed || Files.exists(lastDirectory))
                        throw new AssertionError("ordinary flight wrote to disk before landing");
                    // Simulate storage loss without changing the actual permissions on the test machine.
                    if (direction == KEY_A) active.log.error = "LOG_ERROR";
                });
            }
            keys.holdKey(direction);
            ctx.waitFor(mc -> lastResult != null, 100);
            var landed =
                    ctx.computeOnClient(
                            mc -> {
                                var pos = Controls.position(mc.player);
                                if (!"ARRIVED".equals(lastResult)
                                        || !mc.player.onGround()
                                        || mc.player.isFallFlying()
                                        || goal.target().outside(pos)
                                        || !FlightMonitor.atLandingHeight(pos.y(), 220)
                                        || mc.player.getInventory().getSelectedSlot() != 0
                                        || mc.isPaused())
                                    throw new AssertionError(
                                            "landing " + direction + " " + lastResult + " " + pos);
                                return pos;
                            });
            ctx.waitTick();
            ctx.runOnClient(
                    mc -> {
                        var pos = Controls.position(mc.player);
                        double step =
                                switch (direction) {
                                    case KEY_W -> pos.z() - landed.z();
                                    case KEY_A -> pos.x() - landed.x();
                                    case KEY_S -> landed.z() - pos.z();
                                    default -> landed.x() - pos.x();
                                };
                        if (step < .01)
                            throw new AssertionError(
                                    "no movement on first tick " + direction + " " + step);
                        System.out.println(
                                "WALK PASSED key="
                                        + direction
                                        + " firstStep="
                                        + step
                                        + " "
                                        + lastDirectory.getFileName());
                    });
            keys.releaseKey(direction);
            var dir = ctx.computeOnClient(mc -> lastDirectory);
            ctx.waitFor(mc -> dir.equals(Journal.latest), 60);
            try (var files = Files.list(dir)) {
                var summary = JsonParser.parseString(Files.readString(dir.resolve("summary.json"))).getAsJsonObject();
                if (!summary.get("reason").getAsString().equals("ARRIVED")
                        || summary.get("ignitions").getAsInt() != 1
                        || summary.get("detailed").getAsBoolean() == ordinary
                        || summary.has("recent") || (ordinary && files.count() != 1))
                    throw new AssertionError("unexpected arrival summary " + summary);
                var click = logLink(dir).getStyle().getClickEvent();
                if (!(click instanceof ClickEvent.CopyToClipboard copy) || !dir.isAbsolute()
                        || !dir.toString().equals(copy.value()))
                    throw new AssertionError("log link does not copy the full directory");
                if (!ordinary) {
                    var frame = CruiseAudit.check(Files.readString(dir.resolve("arrival.flight")), 1);
                    if (frame.mode() != Scenario.Mode.LANDING
                            || frame.result() != Replay.Result.RUNNING
                            || Guidance.dist(frame.position(), landed) > .001)
                        throw new AssertionError("arrival replay " + frame);
                }
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            ctx.waitTicks(24);
            z = 55 - z;
        }
        ctx.runOnClient(mc -> {
            Settings.INSTANCE.diagnostics = false;
            depart(mc, new Place("Height", 0, 1500, 55, 0, null));
            if (!"TARGET_HEIGHT".equals(lastResult)) throw new AssertionError("expected height refusal");
        });
        ctx.waitFor(mc -> lastDirectory.equals(Journal.latest), 60);
        ctx.runOnClient(mc -> mc.getConnection().sendCommand("et log"));
        ctx.waitTicks(2);
    }
}
