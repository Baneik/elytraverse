package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import static elytraverse.fabric.Messages.tr;
import static elytraverse.fabric.FlightHud.*;
import static elytraverse.fabric.Settings.INSTANCE;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;

import com.mojang.blaze3d.platform.InputConstants;

import java.util.*;
import java.util.function.Consumer;

final class NavigationScreen extends GameScreen {
    enum Page {
        SELECT("menu.select"),
        STRATEGY("menu.strategy"),
        PLACES("menu.places"),
        KEYS("menu.keys"),
        DISPLAY("menu.display");
        final String labelKey;

        Page(String labelKey) {
            this.labelKey = labelKey;
        }
    }

    private final Screen parent;
    private Places book;
    private Page page;
    private int left, top;
    private String delay = Double.toString(INSTANCE.delay / 20.),
            cap = INSTANCE.cap < 0 ? "" : "" + INSTANCE.cap;
    private boolean endurance = INSTANCE.endurance;
    private final boolean nether;
    private String floor;
    private String notice = "", search = "", empty = "";
    private int offset, pages;
    private boolean map;
    private List<Place> entries = List.of();
    private final List<Button> rows = new ArrayList<>();
    private Button previous, next;
    private final Session owner;
    private FlightKeys binding;
    private final List<Integer> chord = new ArrayList<>();
    private Place editing, deleting;
    private String[] draft;
    private Button save;
    private ServerSeed seedStore;
    private ClientPacketListener seedConnection;
    private String seedText;
    private EditBox seedBox;
    private boolean seedEdited;

    NavigationScreen(Screen parent, Page page) {
        super(Component.literal(page == Page.SELECT ? tr("menu.select") : tr("menu.title")));
        var level = Minecraft.getInstance().level;
        nether = level != null && level.dimension() == Level.NETHER;
        floor = Integer.toString(nether ? INSTANCE.netherFloor : INSTANCE.cycleFloor);
        this.parent = parent;
        owner = page == Page.SELECT ? Elytraverse.active : null;
        this.page = page;
    }

    private boolean inWorld() {
        return book != null && book.valid(minecraft);
    }

    private boolean choosing() {
        return page == Page.SELECT;
    }

    boolean binding() {
        return binding != null;
    }

    private boolean editing() {
        return draft != null || deleting != null;
    }

    private Button button(String label, int x, int y, int w, Runnable action) {
        return addRenderableWidget(
                Button.builder(Component.literal(label), b -> action.run())
                        .bounds(left + x, top + y, w, 20)
                        .build());
    }

    private EditBox input(
            String hint, String value, int x, int y, int w, Consumer<String> handler) {
        var label = Component.literal(hint);
        var field =
                addRenderableWidget(new EditBox(font, left + x + 1, top + y + 1, w - 2, 18, label));
        field.setHint(label);
        field.setMaxLength(64);
        field.setValue(value);
        field.setResponder(valueText -> {
            if (page == Page.STRATEGY) notice = "";
            handler.accept(valueText);
        });
        return field;
    }

    @Override
    protected void init() {
        // Older screens receive their Minecraft instance only at initialization.
        if (book == null) {
            book = Places.get(minecraft);
            load();
        }
        left = (width - 300) / 2;
        top = (height - 228) / 2;
        rows.clear();
        seedBox = null;
        if (!choosing())
            for (Page tab : Page.values())
                if (tab != Page.SELECT) {
                    button(tr(tab.labelKey), (tab.ordinal() - 1) * 76, 20, 72, () -> change(tab)).active =
                            page != tab && !editing() && binding == null;
                }
        switch (page) {
            case STRATEGY -> strategy();
            case DISPLAY -> appearance();
            case KEYS -> bindings();
            case PLACES, SELECT -> {
                if (inWorld()) {
                    if (editing()) editor();
                    else directory();
                }
            }
        }
        if (choosing()) {
            button(
                    tr("menu.manage"),
                    30,
                    208,
                    116,
                    () -> Game.open(minecraft, new NavigationScreen(this, Page.PLACES)));
            button(tr("common.cancel"), 154, 208, 116, this::onClose);
        } else {
            String action = editing() || binding != null ? tr("common.cancel") : tr("common.done");
            button(action, 200, 208, 100, this::onClose);
        }
    }

    private void change(Page tab) {
        if (!apply()) return;
        page = tab;
        search = notice = "";
        offset = 0;
        load();
        rebuildWidgets();
    }

    private boolean apply() {
        if (choosing()) return true;
        if (page == Page.STRATEGY) {
            try {
                double seconds = Double.parseDouble(delay);
                int n = cap.isBlank() ? -1 : Integer.parseInt(cap.strip());
                int min = nether ? Settings.NETHER_ROOF_Y : Settings.MIN_FLOOR;
                int y = endurance ? Integer.parseInt(floor.strip()) : min;
                if (y < min || y > Settings.MAX_FLOOR) {
                    notice = tr("strategy.floor_range", min, Settings.MAX_FLOOR);
                    return false;
                }
                if (!Double.isFinite(seconds)
                        || seconds < 0
                        || seconds > Integer.MAX_VALUE / 20.
                        || (!cap.isBlank() && (n < 0 || n > RocketSupply.MAX)))
                    throw new NumberFormatException();
                if (!saveSeed()) return false;
                INSTANCE.delay = (int) Math.ceil(seconds * 20);
                INSTANCE.cap = n;
                INSTANCE.endurance = endurance;
                if (endurance) {
                    if (nether) INSTANCE.netherFloor = y;
                    else INSTANCE.cycleFloor = y;
                }
            } catch (NumberFormatException ex) {
                notice = tr("strategy.invalid");
                return false;
            }
        }
        if (!INSTANCE.save()) {
            notice = tr("menu.save_failed");
            Elytraverse.notifyPlayer(minecraft, notice);
        }
        return true;
    }

    private static String toggle(boolean enabled) {
        return enabled ? tr("common.on") : tr("common.off");
    }

    private void seedField(ServerScope scope) {
        if (seedConnection != minecraft.getConnection()) {
            seedConnection = minecraft.getConnection();
            seedStore = scope.seed();
            Places.syncSeed(minecraft, seedStore.value());
            seedText = Objects.toString(seedStore.value(), "");
            seedEdited = false;
        }
        seedBox = input(tr("strategy.seed_hint"), seedText, 144, 167, 156, text -> {
            seedText = text;
            seedEdited = true;
        });
        seedBox.setTooltip(Tooltip.create(Component.literal(tr("strategy.seed_tip"))));
        if (seedStore.readOnly()) {
            seedBox.active = false;
            notice = tr("strategy.seed_read_only");
        }
    }

    // Never persist a partial number on every keystroke, or transfer an edit
    // to a different connection when Minecraft replaces the current screen.
    private boolean saveSeed() {
        seedEdited = false;
        if (seedBox == null || seedStore.readOnly() || !Elytraverse.remote(minecraft)
                || seedConnection != minecraft.getConnection()) return true;
        Long next;
        try {
            next = seedText.isBlank() ? null : Long.valueOf(seedText.strip());
        } catch (NumberFormatException e) {
            notice = tr("strategy.seed_invalid");
            return false;
        }
        if (Objects.equals(next, seedStore.value())) return true;
        if (!seedStore.save(next)) {
            if (seedStore.readOnly()) {
                seedBox.setValue(Objects.toString(seedStore.value(), ""));
                seedEdited = false;
                seedBox.active = false;
                Places.syncSeed(minecraft, seedStore.value());
                notice = tr("strategy.seed_read_only");
            } else notice = tr("strategy.seed_failed");
            return false;
        }
        Places.syncSeed(minecraft, next);
        notice = tr(next == null ? "strategy.seed_cleared" : "strategy.seed_saved");
        return true;
    }

    @Override
    public void tick() {
        super.tick();
        if (seedBox != null && seedEdited && !seedBox.isFocused()) saveSeed();
    }

    private void strategy() {
        input(tr("strategy.seconds"), delay, 144, 47, 94, s -> delay = s);
        button(
                tr("strategy.instant"),
                244,
                47,
                56,
                () -> {
                    delay = "0";
                    rebuildWidgets();
                });
        input(tr("common.auto"), cap, 144, 71, 94, s -> cap = s)
                .setTooltip(Tooltip.create(Component.literal(tr("strategy.glide_only"))));
        button(
                tr("common.reset"),
                244,
                71,
                56,
                () -> {
                    cap = "";
                    rebuildWidgets();
                });
        button(
                tr("strategy.restore", toggle(INSTANCE.restore)),
                0,
                95,
                146,
                () -> {
                    INSTANCE.restore = !INSTANCE.restore;
                    rebuildWidgets();
                });
        button(
                tr("strategy.camera", toggle(INSTANCE.autoThirdPerson)),
                154,
                95,
                146,
                () -> {
                    INSTANCE.autoThirdPerson = !INSTANCE.autoThirdPerson;
                    rebuildWidgets();
                });
        button(
                tr("strategy.endurance", toggle(endurance)),
                0,
                119,
                endurance ? 146 : 300,
                () -> {
                    notice = "";
                    endurance = !endurance;
                    rebuildWidgets();
                });
        if (endurance) {
            var field = input("Y", floor, 238, 119, 62, s -> floor = s);
            if (nether) field.setTooltip(Tooltip.create(Component.literal(tr("strategy.roof_tip",
                    Settings.NETHER_ROOF_Y, Settings.DEFAULT_NETHER_FLOOR))));
        }
        var server = ServerScope.connected(minecraft);
        if (server != null) {
            button(tr("strategy.server", toggle(Elytraverse.available(minecraft))), 0, 143, 146, () -> {
                if (seedConnection != minecraft.getConnection()) return;
                notice = Elytraverse.toggleServer(minecraft) ? "" : tr("menu.save_failed");
                book = Places.get(minecraft);
                rebuildWidgets();
            }).active = Elytraverse.active == null && !INSTANCE.readOnly;
            button(tr("strategy.logout", toggle(INSTANCE.disconnectOnDiversion)), 154, 143, 146, () -> {
                INSTANCE.disconnectOnDiversion = !INSTANCE.disconnectOnDiversion;
                rebuildWidgets();
            });
            seedField(server);
        }
    }

    private void appearance() {
        String[] trails = {
            tr("display.red"), tr("display.cyan"), tr("display.gold"), tr("display.dots"), tr("common.off")
        };
        String[] markers = {tr("display.flag"), tr("display.rings"), tr("display.box"), tr("common.off")};
        String[] details = {tr("display.compact"), tr("display.minimal"), tr("display.hidden")};
        button(
                tr("display.trail", trails[INSTANCE.trail]),
                0,
                57,
                146,
                () -> {
                    INSTANCE.trail = (INSTANCE.trail + 1) % trails.length;
                    rebuildWidgets();
                });
        button(
                tr("display.marker", markers[INSTANCE.marker]),
                154,
                57,
                146,
                () -> {
                    INSTANCE.marker = (INSTANCE.marker + 1) % markers.length;
                    rebuildWidgets();
                });
        button(
                tr("display.bar", details[INSTANCE.detail]),
                0,
                85,
                146,
                () -> {
                    INSTANCE.detail = (INSTANCE.detail + 1) % details.length;
                    rebuildWidgets();
                });
        button(
                tr("display.opacity", INSTANCE.opacity),
                154,
                85,
                146,
                () -> {
                    INSTANCE.opacity = (INSTANCE.opacity + 25) % 125;
                    rebuildWidgets();
                });
        button(
                tr("display.route", toggle(INSTANCE.showRoute)),
                0,
                113,
                146,
                () -> {
                    INSTANCE.showRoute = !INSTANCE.showRoute;
                    rebuildWidgets();
                });
        button(tr("display.layout"), 154, 113, 146, () -> Game.open(minecraft, new LayoutScreen(this)));
        button(tr("display.diagnostics", toggle(INSTANCE.diagnostics)), 0, 141, 146, () -> {
            INSTANCE.diagnostics = !INSTANCE.diagnostics;
            rebuildWidgets();
        });
    }

    private static int bindingRow(FlightKeys key) {
        return 78 + key.ordinal() * 36;
    }

    private void bindings() {
        for (var key : FlightKeys.values()) {
            int y = bindingRow(key);
            String label =
                    binding == key
                            ? (chord.isEmpty() ? tr("keys.capture") : FlightKeys.describe(chord))
                            : key.label();
            button(
                                    label,
                                    136,
                                    y,
                                    112,
                                    () -> {
                                        binding = key;
                                        notice = "";
                                        rebuildWidgets();
                                    })
                            .active =
                    binding == null;
            button(
                                    tr("common.reset"),
                                    254,
                                    y,
                                    46,
                                    () -> {
                                        notice = key.restore();
                                        rebuildWidgets();
                                    })
                            .active =
                    binding == null;
        }
    }

    @Override
    boolean press(int code) {
        if (binding == null) return false;
        if (code == InputConstants.KEY_ESCAPE) finishBinding(List.of());
        else if (code > 0 && !chord.contains(code)) {
            chord.add(code);
            rebuildWidgets();
        }
        return true;
    }

    @Override
    boolean release(int code) {
        if (binding == null || !chord.contains(code)) return false;
        finishBinding(chord);
        return true;
    }

    private void finishBinding(List<Integer> keys) {
        notice = binding.bind(keys);
        chord.clear();
        binding = null;
        rebuildWidgets();
    }

    private void load() {
        if (!inWorld()) return;
        empty = tr("places.empty");
        if (choosing()) entries = book.choices();
        else if (page == Page.PLACES) {
            if (map) {
                var snapshot = MapPoints.read(minecraft.level);
                entries = snapshot.items();
                empty = snapshot.hint();
            } else entries = book.ordered();
        }
        if (!book.warning().isEmpty()) notice = book.warning();
    }

    private void directory() {
        if (choosing()) {
            input(tr("places.search"), search, 30, 23, 240, this::filter);
            previous = button("<", 30, 181, 42, () -> flip(-1));
            next = button(">", 228, 181, 42, () -> flip(1));
        } else {
            button(
                                    map ? "Xaero" : tr("places.local"),
                                    0,
                                    47,
                                    74,
                                    () -> {
                                        map = !map;
                                        change(page);
                                    })
                            .active =
                    MapPoints.installed();
            input(tr("places.filter"), search, 79, 47, 124, this::filter);
            button(
                    tr("places.refresh"),
                    208,
                    47,
                    42,
                    () -> {
                        book.reload();
                        change(page);
                    });
            button(tr("places.add"), 255, 47, 45, () -> edit(null));
            previous = button(tr("places.previous"), 0, 184, 70, () -> flip(-1));
            next = button(tr("places.next"), 230, 184, 70, () -> flip(1));
        }
        refresh();
    }

    private void filter(String s) {
        search = s;
        offset = 0;
        refresh();
    }

    private void flip(int n) {
        offset += n;
        refresh();
    }

    private void refresh() {
        rows.forEach(this::removeWidget);
        rows.clear();
        var key = search.strip().toLowerCase(Locale.ROOT);
        var matches =
                key.isEmpty() ? entries : entries.stream().filter(p -> p.matches(key)).toList();
        int size = choosing() ? 6 : 5;
        pages = Math.ceilDiv(matches.size(), size);
        offset = Math.max(0, Math.min(offset, pages - 1));
        previous.active = offset > 0;
        next.active = offset + 1 < pages;
        show(previous, pages > 1);
        show(next, pages > 1);
        for (int i = 0; i < size && offset * size + i < matches.size(); i++) {
            var place = matches.get(offset * size + i);
            int y = (choosing() ? 48 : 72) + 22 * i;
            var row =
                    button(
                            place.title(),
                            choosing() ? 30 : 0,
                            y,
                            choosing() ? 240 : map ? 216 : 158,
                            () -> {
                                if (!inWorld()) return;
                                if (choosing()) {
                                    Game.open(minecraft, null);
                                    Elytraverse.choose(minecraft, place, owner);
                                } else edit(place);
                            });
            row.setTooltip(Tooltip.create(Component.literal(place.description())));
            rows.add(row);
            if (choosing()) continue;
            if (map) rows.add(button(tr("places.copy"), 220, y, 80, () -> edit(place)));
            else {
                rows.add(
                        button(
                                place.pin() > 0 ? tr("places.unpin") : tr("places.pin"),
                                162,
                                y,
                                56,
                                () -> {
                                    if (book.replace(
                                            place,
                                            place.withPin(place.pin() == 0 ? book.freePin() : 0))) {
                                        load();
                                        refresh();
                                    } else notice = tr("places.save_failed");
                                }));
                rows.add(button(tr("places.edit"), 222, y, 37, () -> edit(place)));
                rows.add(
                        button(
                                tr("places.delete"),
                                263,
                                y,
                                37,
                                () -> {
                                    deleting = place;
                                    notice = "";
                                    rebuildWidgets();
                                }));
            }
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (!editing() && (choosing() || page == Page.PLACES) && previous != null) {
            if (dy < 0 && next.active || dy > 0 && previous.active) {
                flip(dy < 0 ? 1 : -1);
                return true;
            }
        }
        return super.mouseScrolled(x, y, dx, dy);
    }

    private void edit(Place p) {
        editing = p == null || p.source() != null ? null : p;
        draft =
                p == null
                        ? new String[] {"", "", "", ""}
                        : new String[] {
                            p.name(), "" + p.x(), p.y() == null ? "" : "" + p.y(), "" + p.z()
                        };
        notice = "";
        rebuildWidgets();
    }

    private void editor() {
        if (deleting != null) {
            button(
                    tr("places.confirm"),
                    79,
                    128,
                    142,
                    () -> {
                        if (book.replace(deleting, null)) onClose();
                        else notice = tr("places.delete_failed");
                    });
            return;
        }
        input(
                tr("places.name"),
                draft[0],
                0,
                65,
                300,
                s -> {
                    draft[0] = s;
                    updateSave();
                });
        for (int i = 1; i <= 3; i++) {
            int index = i;
            input(
                    tr("places.integer"),
                    draft[i],
                    (i - 1) * 102,
                    108,
                    96,
                    s -> {
                        draft[index] = s;
                        updateSave();
                    });
        }
        button(
                tr("places.current"),
                0,
                145,
                146,
                () -> {
                    var player = minecraft.player;
                    if (!inWorld() || !player.onGround()) {
                        notice = tr("places.still");
                        return;
                    }
                    var p = player.blockPosition();
                    draft[1] = "" + p.getX();
                    draft[2] = "" + (int) Math.ceil(player.getY() - .00032);
                    draft[3] = "" + p.getZ();
                    notice = "";
                    rebuildWidgets();
                });
        save = button(tr("places.save"), 154, 145, 146, this::store);
        updateSave();
    }

    private void updateSave() {
        save.active =
                !draft[0].isBlank()
                        && !draft[0].codePoints().allMatch(Character::isSpaceChar)
                        && !draft[1].isBlank()
                        && !draft[2].isBlank()
                        && !draft[3].isBlank();
    }

    static boolean standable(Terrain terrain, Scenario.Target target) {
        // Resolve the same first surface as flight planning, but keep the saved integer marker.
        var landing = terrain.resolve(target);
        return landing.drop() == 0
                && terrain.sweep(landing.center(), Vec.ZERO, Terrain.STANDING, landing.surface()).kind()
                        == Terrain.Kind.CLEAR;
    }

    private void store() {
        if (!inWorld()) return;
        try {
            var p =
                    new Place(
                            draft[0].strip(),
                            Integer.parseInt(draft[1].strip()),
                            Integer.parseInt(draft[2].strip()),
                            Integer.parseInt(draft[3].strip()),
                            editing == null ? 0 : editing.pin(),
                            null);
            var level = minecraft.level;
            if (p.y() <= GameData.bottom(level)
                    || p.y() >= GameData.top(level)
                    || !level.getWorldBorder().isWithinBounds(p.x(), p.z())) {
                notice = tr("places.bounds");
                return;
            }
            var site =
                    new Survey(
                            level,
                            new Scenario.Start(
                                    Scenario.Mode.GROUND,
                                    Controls.position(minecraft.player),
                                    Vec.ZERO,
                                    Controls.look(minecraft.player)),
                            p.target(),
                            new Scenario.Gear(0, 0, 0),
                            0,
                            true);
            var foot = site.read(new Terrain.Cell(p.x(), p.y() - 1, p.z()));
            boolean unknown = foot == Terrain.Block.UNKNOWN;
            if (!unknown && !standable(new Terrain(site.bounds, site::read), site.target)) {
                notice = tr("places.support");
                return;
            }
            if (!book.replace(editing, p)) {
                notice = tr("places.file_error");
                return;
            }
            map = false;
            search = "";
            offset = 0;
            onClose();
            notice = unknown ? tr("places.distant") : tr("places.saved");
        } catch (IllegalArgumentException error) {
            notice = tr("places.invalid");
        }
    }

    @Override
    public void onClose() {
        if (binding != null || editing()) {
            binding = null;
            chord.clear();
            draft = null;
            editing = deleting = null;
            notice = "";
            load();
            rebuildWidgets();
        } else if (apply()) {
            if (parent instanceof NavigationScreen menu) {
                menu.load();
                menu.rebuildWidgets();
            }
            Game.open(minecraft, parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    void draw(Canvas g) {
        var heading =
                choosing() && owner != null
                        ? Component.literal(tr("menu.redirect"))
                        : choosing() && inWorld() && minecraft.player.isFallFlying()
                                ? Component.literal(tr("menu.gliding"))
                                : title;
        g.centeredText(font, heading, width / 2, top + 4, WHITE);
        if (page == Page.STRATEGY) {
            line(g, tr("strategy.delay"), 0, 53);
            line(g, tr("strategy.limit"), 0, 77);
            if (endurance) line(g, tr(nether ? "strategy.roof_floor" : "strategy.floor"), 154, 125);
            if (seedBox != null) line(g, tr("strategy.seed"), 0, 173);
            else if (Elytraverse.local(minecraft)) {
                line(g, tr("strategy.seed"), 0, 149);
                line(g, tr("strategy.seed_auto"), 144, 149);
            }
            if (cap.strip().equals("0")) line(g, tr("strategy.glide_short"), 0, 191);
        } else if (page == Page.KEYS) {
            for (var key : FlightKeys.values()) line(g, tr(key.titleKey), 0, bindingRow(key) + 6);
        } else if (page == Page.PLACES || choosing()) renderPlaces(g);
        String hint = notice;
        if (hint.isEmpty() && seedBox != null && seedStore.readOnly()) hint = tr("strategy.seed_read_only");
        if (hint.isEmpty() && INSTANCE.readOnly) hint = tr("menu.read_only");
        g.text(
                font,
                fit(font, hint, choosing() ? 240 : 194),
                left + (choosing() ? 30 : 0),
                top + (choosing() ? 187 : 214),
                GOLD);
    }

    private void renderPlaces(Canvas g) {
        if (!inWorld()) line(g, Elytraverse.unavailableMessage(minecraft, "menu.world"), 0, 100);
        else if (draft != null) {
            line(g, tr("places.required"), 0, 51);
            line(g, "X", 0, 94);
            line(g, tr("places.feet"), 102, 94);
            line(g, "Z", 204, 94);
        } else if (deleting != null) {
            line(g, tr("places.delete_prompt", deleting.name()), 0, 82);
            line(g, deleting.coords(), 0, 100);
        } else if (pages == 0)
            g.centeredText(
                    font, entries.isEmpty() ? empty : tr("places.no_match"), width / 2, top + 111, 0xFFCDD4E0);
        else if (pages > 1)
            g.centeredText(
                    font,
                    (offset + 1) + " / " + pages,
                    width / 2,
                    top + (choosing() ? 187 : 190),
                    WHITE);
    }

    private void line(Canvas g, String text, int x, int y) {
        g.text(font, fit(font, text, 300 - x), left + x, top + y, WHITE);
    }
}
