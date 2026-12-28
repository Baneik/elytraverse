package elytraverse.fabric;

import elytraverse.client.Place;
import elytraverse.core.Scenario;
import elytraverse.core.Terrain;
import elytraverse.core.Vec;

import static elytraverse.fabric.FlightHud.*;
import static elytraverse.fabric.Settings.INSTANCE;


import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.*;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.function.Consumer;

final class NavigationScreen extends Screen {
    enum Page {
        SELECT("选择目的地"),
        STRATEGY("策略"),
        PLACES("地点"),
        KEYS("快捷键"),
        DISPLAY("显示");
        final String label;

        Page(String label) {
            this.label = label;
        }
    }

    private final Screen parent;
    private final Places book;
    private Page page;
    private int left, top;
    private String delay = Double.toString(INSTANCE.delay / 20.),
            cap = INSTANCE.cap < 0 ? "" : "" + INSTANCE.cap;
    private boolean endurance = INSTANCE.endurance;
    private String floor = Integer.toString(INSTANCE.cycleFloor);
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

    NavigationScreen(Screen parent, Page page) {
        super(Component.literal(page == Page.SELECT ? "选择目的地" : "鞘翅导航设置"));
        this.parent = parent;
        owner = page == Page.SELECT ? Elytraverse.active : null;
        this.page = page;
        book = Places.get(minecraft);
        load();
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
        left = (width - 300) / 2;
        top = (height - 228) / 2;
        rows.clear();
        if (!choosing())
            for (Page tab : Page.values())
                if (tab != Page.SELECT) {
                    button(tab.label, (tab.ordinal() - 1) * 76, 20, 72, () -> change(tab)).active =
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
                    "管理地点",
                    30,
                    208,
                    116,
                    () -> minecraft.gui.setScreen(new NavigationScreen(this, Page.PLACES)));
            button("取消", 154, 208, 116, this::onClose);
        } else button(editing() || binding != null ? "取消" : "完成", 200, 208, 100, this::onClose);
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
                int y = endurance ? Integer.parseInt(floor.strip()) : INSTANCE.cycleFloor;
                if (y < Settings.MIN_FLOOR || y > Settings.MAX_FLOOR) {
                    notice = "俯冲最低 Y 需在 " + Settings.MIN_FLOOR + " 至 " + Settings.MAX_FLOOR + " 之间";
                    return false;
                }
                if (!Double.isFinite(seconds)
                        || seconds < 0
                        || seconds > Integer.MAX_VALUE / 20.
                        || (!cap.isBlank() && (n < 0 || n > RocketSupply.MAX)))
                    throw new NumberFormatException();
                INSTANCE.delay = (int) Math.ceil(seconds * 20);
                INSTANCE.cap = n;
                INSTANCE.endurance = endurance;
                INSTANCE.cycleFloor = y;
            } catch (NumberFormatException ex) {
                notice = "请检查等待秒数、烟花上限和高度数值";
                return false;
            }
        }
        if (!INSTANCE.save()) {
            notice = "设置未保存，请检查配置文件";
            Elytraverse.notifyPlayer(minecraft, notice);
        }
        return true;
    }

    private void strategy() {
        input("秒", delay, 144, 55, 94, s -> delay = s);
        button(
                "0 秒",
                244,
                55,
                56,
                () -> {
                    delay = "0";
                    rebuildWidgets();
                });
        input("自动", cap, 144, 82, 94, s -> cap = s);
        button(
                "重置",
                244,
                82,
                56,
                () -> {
                    cap = "";
                    rebuildWidgets();
                });
        button(
                "落地恢复原槽   " + (INSTANCE.restore ? "开" : "关"),
                0,
                109,
                146,
                () -> {
                    INSTANCE.restore = !INSTANCE.restore;
                    rebuildWidgets();
                });
        button(
                "自动第三人称   " + (INSTANCE.autoThirdPerson ? "开" : "关"),
                154,
                109,
                146,
                () -> {
                    INSTANCE.autoThirdPerson = !INSTANCE.autoThirdPerson;
                    rebuildWidgets();
                });
        button(
                "长距节省   " + (endurance ? "开" : "关"),
                0,
                136,
                endurance ? 146 : 300,
                () -> {
                    notice = "";
                    endurance = !endurance;
                    rebuildWidgets();
                });
        if (endurance) input("Y", floor, 238, 136, 62, s -> floor = s);
    }

    private void appearance() {
        String[] trails = {"红色实线", "青色实线", "金色虚线", "青色点线", "关"};
        String[] markers = {"落点旗标", "同心圆", "定位框", "关"};
        String[] details = {"精简", "极简", "隐藏"};
        button(
                "航线   " + trails[INSTANCE.trail],
                0,
                57,
                146,
                () -> {
                    INSTANCE.trail = (INSTANCE.trail + 1) % trails.length;
                    rebuildWidgets();
                });
        button(
                "目标   " + markers[INSTANCE.marker],
                154,
                57,
                146,
                () -> {
                    INSTANCE.marker = (INSTANCE.marker + 1) % markers.length;
                    rebuildWidgets();
                });
        button(
                "状态条   " + details[INSTANCE.detail],
                0,
                85,
                146,
                () -> {
                    INSTANCE.detail = (INSTANCE.detail + 1) % details.length;
                    rebuildWidgets();
                });
        button(
                "不透明度   " + INSTANCE.opacity + "%",
                154,
                85,
                146,
                () -> {
                    INSTANCE.opacity = (INSTANCE.opacity + 25) % 125;
                    rebuildWidgets();
                });
        button(
                "航线与目标   " + (INSTANCE.showRoute ? "开" : "关"),
                0,
                113,
                146,
                () -> {
                    INSTANCE.showRoute = !INSTANCE.showRoute;
                    rebuildWidgets();
                });
        button("调整界面位置…", 154, 113, 146, () -> minecraft.gui.setScreen(new LayoutScreen(this)));
    }

    private static int bindingRow(FlightKeys key) {
        return 78 + key.ordinal() * 36;
    }

    private void bindings() {
        for (var key : FlightKeys.values()) {
            int y = bindingRow(key);
            String label =
                    binding == key
                            ? (chord.isEmpty() ? "按键 / Esc 清空" : FlightKeys.describe(chord))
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
                                    "重置",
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
    public boolean keyPressed(KeyEvent e) {
        if (binding == null) return super.keyPressed(e);
        if (e.key() == GLFW.GLFW_KEY_ESCAPE) finishBinding(List.of());
        else if (e.key() >= 32 && !chord.contains(e.key())) {
            chord.add(e.key());
            rebuildWidgets();
        }
        return true;
    }

    @Override
    public boolean keyReleased(KeyEvent e) {
        if (binding == null || !chord.contains(e.key())) return super.keyReleased(e);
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
        empty = "暂无地点";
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
            input("搜索名称、分组或坐标", search, 30, 23, 240, this::filter);
            previous = button("<", 30, 181, 42, () -> flip(-1));
            next = button(">", 228, 181, 42, () -> flip(1));
        } else {
            button(
                                    map ? "Xaero" : "我的地点",
                                    0,
                                    47,
                                    74,
                                    () -> {
                                        map = !map;
                                        change(page);
                                    })
                            .active =
                    MapPoints.installed();
            input("搜索名称或坐标", search, 79, 47, 124, this::filter);
            button(
                    "刷新",
                    208,
                    47,
                    42,
                    () -> {
                        book.reload();
                        change(page);
                    });
            button("新增", 255, 47, 45, () -> edit(null));
            previous = button("上一页", 0, 184, 70, () -> flip(-1));
            next = button("下一页", 230, 184, 70, () -> flip(1));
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
        previous.visible = next.visible = pages > 1;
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
                                    minecraft.gui.setScreen(null);
                                    Elytraverse.choose(minecraft, place, owner);
                                } else edit(place);
                            });
            row.setTooltip(Tooltip.create(Component.literal(place.description())));
            rows.add(row);
            if (choosing()) continue;
            if (map) rows.add(button("另存本地", 220, y, 80, () -> edit(place)));
            else {
                rows.add(
                        button(
                                place.pin() > 0 ? "取消置顶" : "置顶",
                                162,
                                y,
                                56,
                                () -> {
                                    if (book.replace(
                                            place,
                                            place.withPin(place.pin() == 0 ? book.freePin() : 0))) {
                                        load();
                                        refresh();
                                    } else notice = "无法保存地点";
                                }));
                rows.add(button("编辑", 222, y, 37, () -> edit(place)));
                rows.add(
                        button(
                                "删除",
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
                    "确认删除",
                    79,
                    128,
                    142,
                    () -> {
                        if (book.replace(deleting, null)) onClose();
                        else notice = "删除失败";
                    });
            return;
        }
        input(
                "地点名称",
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
                    "整数",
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
                "填入当前位置",
                0,
                145,
                146,
                () -> {
                    var player = minecraft.player;
                    if (!inWorld() || !player.onGround()) {
                        notice = "请先站稳";
                        return;
                    }
                    var p = player.blockPosition();
                    draft[1] = "" + p.getX();
                    draft[2] = "" + (int) Math.ceil(player.getY() - .00032);
                    draft[3] = "" + p.getZ();
                    notice = "";
                    rebuildWidgets();
                });
        save = button("保存地点", 154, 145, 146, this::store);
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
            if (p.y() <= level.getMinY()
                    || p.y() >= level.getMaxY()
                    || !level.getWorldBorder().isWithinBounds(p.x(), p.z())) {
                notice = "地点超出世界边界或高度范围";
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
            if (!unknown
                    && (foot != Survey.PAD
                            || site.read(new Terrain.Cell(p.x(), p.y(), p.z())) != Terrain.Block.AIR
                            || site.read(new Terrain.Cell(p.x(), p.y() + 1, p.z()))
                                    != Terrain.Block.AIR)) {
                notice = "请检查落点支撑与站立空间";
                return;
            }
            if (!book.replace(editing, p)) {
                notice = "地点未保存，请检查文件";
                return;
            }
            map = false;
            search = "";
            offset = 0;
            onClose();
            notice = unknown ? "已保存，远处地形待复核" : "已保存";
        } catch (IllegalArgumentException error) {
            notice = "请填写有效名称和整数坐标";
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
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float delta) {
        super.extractRenderState(g, x, y, delta);
        var heading =
                choosing() && owner != null
                        ? Component.literal("改道")
                        : choosing() && inWorld() && minecraft.player.isFallFlying()
                                ? Component.literal("滑翔中 · 选择目的地")
                                : title;
        g.centeredText(font, heading, width / 2, top + 4, WHITE);
        if (page == Page.STRATEGY) {
            line(g, "起飞等待（秒）", 0, 61);
            line(g, "默认烟花上限", 0, 88);
            if (endurance) line(g, "俯冲最低 Y", 154, 142);
        } else if (page == Page.KEYS) {
            for (var key : FlightKeys.values()) line(g, key.title, 0, bindingRow(key) + 6);
        } else if (page == Page.PLACES || choosing()) renderPlaces(g);
        String hint = INSTANCE.readOnly ? "设置文件损坏，已使用默认值" : notice;
        g.text(
                font,
                fit(font, hint, choosing() ? 240 : 194),
                left + (choosing() ? 30 : 0),
                top + (choosing() ? 187 : 214),
                GOLD);
    }

    private void renderPlaces(GuiGraphicsExtractor g) {
        if (!inWorld()) line(g, "请先进入未开放的单人世界", 0, 100);
        else if (draft != null) {
            line(g, "名称（必填）", 0, 51);
            line(g, "X", 0, 94);
            line(g, "脚底 Y", 102, 94);
            line(g, "Z", 204, 94);
        } else if (deleting != null) {
            line(g, "确认删除「" + deleting.name() + "」？", 0, 82);
            line(g, deleting.coords(), 0, 100);
        } else if (pages == 0)
            g.centeredText(
                    font, entries.isEmpty() ? empty : "没有匹配的地点", width / 2, top + 111, 0xFFCDD4E0);
        else if (pages > 1)
            g.centeredText(
                    font,
                    (offset + 1) + " / " + pages,
                    width / 2,
                    top + (choosing() ? 187 : 190),
                    WHITE);
    }

    private void line(GuiGraphicsExtractor g, String text, int x, int y) {
        g.text(font, fit(font, text, 300 - x), left + x, top + y, WHITE);
    }
}
