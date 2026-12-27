package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Filter;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.Result;
import com.gtnhrts.world.BlockPos3;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** One browser per tab and removed view. Opening a group or a detail never overwrites its parent's scroll. */
final class DeviceBrowser {
    final DeviceDrawer<BlockPos3> drawer = new DeviceDrawer<>();
    private final boolean storage, removed;
    private final DeviceGrid.Position root = new DeviceGrid.Position();
    private final DeviceGrid.Position members = new DeviceGrid.Position();
    private final DeviceGrid.Position splitRoot = new DeviceGrid.Position();
    private final DeviceGrid.Position splitMembers = new DeviceGrid.Position();
    private Filter filter = Filter.ALL;
    private String opened;
    private String selectedGroup;
    private Result result;
    private List<Device> source;
    private BlockPos3 focused;
    private boolean lastDrawer;
    private boolean revealMember;
    private final Map<Category, String> categories = new EnumMap<>(Category.class);
    private final Map<String, String> models = new TreeMap<>();
    private final Map<String, String> tiers = new java.util.LinkedHashMap<>();

    DeviceBrowser(boolean storage, boolean removed) {
        this.storage = storage;
        this.removed = removed;
    }

    Filter filter() { return filter; }
    Result result() { return result; }

    /** A jump from another page should reveal one member without turning its address into a search. */
    void locate(BlockPos3 target) {
        back();
        filter(Filter.ALL);
        focused = null;
        drawer.expand(target);
        revealMember = true;
    }

    void filter(Filter next) {
        if (next.equals(filter)) return;
        if (!filter.toggleIssues().equals(next)) {
            opened = null;
            root.startAt(0);
        }
        filter = next;
        selectedGroup = null;
        focused = null;
        result = null;
    }

    /** Only a second deliberate selection opens a group. An automatic initial highlight does not count. */
    boolean selectAgain(Group group, BlockPos3 selected) {
        boolean same = !group.single() && group.key().equals(selectedGroup) && group.member(selected) != null;
        selectedGroup = group.single() || same ? null : group.key();
        return same;
    }

    void selectTile(Group group) {
        var selected = drawer.selected();
        var member = group.member(selected);
        if (selectAgain(group, selected)) open(group);
        drawer.expand((member == null ? group.first() : member).station().pos);
    }

    void clearGesture() { selectedGroup = null; }

    Device selection() {
        Device selected = result.find(drawer.selected());
        if (selected == null && drawer.selected() != null) {
            clearGesture();
            drawer.clear();
        }
        if (drawer.initial()) {
            selected = result.initial(null);
            if (selected != null) drawer.select(selected.station().pos);
        }
        return selected;
    }

    void open(Group group) {
        clearGesture();
        focused = null;
        opened = group.key();
        result = null;
        members.startAt(0);
        splitMembers.startAt(0);
    }

    boolean back() {
        clearGesture();
        if (opened == null) return false;
        opened = null;
        focused = null;
        result = null;
        return true;
    }

    void prepare(List<Device> devices, String query) {
        filter(filter.search(query));
        if (source == devices && result != null && !revealMember) return;
        source = devices;
        result = DeviceCatalog.group(devices, storage, removed, filter, opened);
        if (revealMember) {
            revealMember = false;
            var target = result.containing(drawer.selected());
            if (target != null && !target.single()) {
                open(target);
                result = DeviceCatalog.group(devices, storage, removed, filter, opened);
            }
        }
        if (result.opened() == null) opened = null;
        categories.clear();
        models.clear();
        tiers.clear();
        for (var d : devices) {
            if (d.storage() != storage || d.removed() != removed || d.station().naturalWater) continue;
            categories.putIfAbsent(d.category(), d.category().label());
            if (storage || filter.category() != null && filter.category() != d.category()) continue;
            var id = d.station().machineId;
            models.computeIfAbsent(id, key -> {
                String label = RtsI18n.machineName(key);
                return label.equals(key) ? d.station().displayName : label;
            });
            if (!filter.model().isEmpty() && !filter.model().equals(id)) continue;
            if (!d.tier().isEmpty()) tiers.put(d.tier(), d.tier());
        }
    }

    /** Keep space for the selection hint while the drawer is collapsed, even after filtering. */
    int summaryHeight(CommanderBounds area) {
        return !drawer.open() && result.count() > 0 && area.h() >= 146 ? 46 + CommanderBounds.TOOL_GAP : 0;
    }

    static CommanderBounds gridArea(CommanderBounds area, boolean machineFilters) {
        var grid = area.below(machineFilters && area.w() < 480 ? 62 : 32);
        // Leave the remainder above the footer so the last group's count is never cut in half at rest.
        int pitch = DeviceGrid.pitch();
        return grid.h() < pitch ? grid : grid.above(grid.h() % pitch);
    }

    void build(CommanderWidgets k, CommanderBounds area, LiquidWidgets.TextInput search, BlockPos3 selected, boolean drawer,
               Consumer<Group> hover, BiConsumer<Group, Integer> press, ToIntFunction<Group> checked) {
        var bar = area.top(28);
        if (opened != null) {
            String path = (storage ? zhEn("仓储", "Storage") : zhEn("机器", "Machines")) + "  ›  " + result.opened().title();
            k.button(bar, path, Icon.CHEVRON_LEFT, Style.TEXT, path, this::back);
            area = area.below(30);
            bar = area.top(28);
        }
        boolean machineFilters = !storage && opened == null;
        var grid = gridArea(area, machineFilters);
        boolean wrap = grid.y() - area.y() > 32;
        int issueWidth = storage || removed ? 0 : 70;
        int controls = opened != null ? issueWidth : machineFilters ? Math.min(272 + issueWidth, bar.w() * 62 / 100)
                : Math.min(128 + issueWidth, bar.w() / 2);
        var actions = wrap ? area.below(32).top(26) : bar.right(controls);
        var filters = actions.before(issueWidth);
        k.content(wrap ? bar : bar.before(controls + 4),
                (x,y,w,h,mx,my) -> k.ui.drawTextInputWithIcon(search,x,y,w,h,Icon.SEARCH));
        if (issueWidth > 0) {
            k.button(actions.right(issueWidth - 4), zhEn("仅异常", "Issues"), Icon.WARNING,
                    filter.issues() ? Style.PRIMARY : Style.OUTLINE,
                    zhEn("只看故障或受限的机器", "Show faulty and restricted machines"),
                    () -> filter(filter.toggleIssues()));
        }
        if (opened == null) {
            choice(k, storage ? filters : filters.cell(0,3,4), zhEn("类别", "Category"),
                    categories, filter.category(), null, value -> filter(new Filter(value, "", "", filter.query(), filter.issues())));
            if (!storage) {
                choice(k, filters.cell(1,3,4), zhEn("机型", "Model"), models, filter.model(), "",
                        value -> filter(new Filter(filter.category(), value, "", filter.query(), filter.issues())));
                choice(k, filters.cell(2,3,4), zhEn("电压", "Voltage"), tiers, filter.tier(), "",
                        value -> filter(new Filter(filter.category(), filter.model(), value, filter.query(), filter.issues())));
            }
        }
        if (result.tiles().isEmpty()) {
            boolean filtered = !filter.equals(Filter.ALL);
            String hint = filtered ? zhEn("没有匹配的设备", "No matches")
                    : removed ? zhEn("黑名单为空", "Blacklist is empty")
                    : storage ? zhEn("没找到仓储设备", "No storage found") : zhEn("没找到机器", "No machines found");
            var state = grid.below(Math.max(0, (grid.h() - (filtered ? 56 : 24)) / 2));
            if (filtered) k.illustration(grid.top(state.y() - grid.y() - 8),
                    com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_SEARCH);
            k.paint(state.top(24), (w,h,over) -> {
                String reason = filtered || removed ? "" : ServerUtilitiesClaims.blockedReason();
                center(reason.isEmpty() ? hint : reason, 0,0,w,h,12,k.colors.muted);
                if (over && !reason.isEmpty()) k.tooltip(reason);
            });
            if (filtered) {
                var action = state.below(28).top(28).inset(Math.max(0, (state.w() - 150) / 2), 0);
                k.button(action, zhEn("清除筛选", "Clear filters"), Style.OUTLINE, () -> {
                    search.value = "";
                    search.syncCaret();
                    filter(opened != null && filter.issues() ? filter.toggleIssues().search("") : Filter.ALL);
                });
            }
            return;
        }
        var position = drawer ? (opened == null ? splitRoot : splitMembers) : (opened == null ? root : members);
        Group chosen = null;
        if (selected != null) for (var tile : result.tiles()) {
            if (tile.member(selected) == null) continue;
            chosen = tile;
            if (focused == null || !focused.equals(selected) || drawer != lastDrawer) {
                var layout = DeviceGrid.layout(grid);
                position.reveal(result.tiles().indexOf(tile), layout.columns(), layout.pitch(), grid.h());
            }
            break;
        }
        focused = selected;
        lastDrawer = drawer;
        if (grid.h() > 0) k.root.child(new DeviceGrid(k, grid, result.tiles(),
                position, chosen, hover, press, checked));
    }

    private <T> void choice(CommanderWidgets k, CommanderBounds box, String title, Map<T,String> options,
                            T current, T all, Consumer<T> choose) {
        String caption = java.util.Objects.equals(current, all) ? title : options.getOrDefault(current, title);
        k.button(box, caption + " ▾", null, current == null || current.equals(all) ? Style.OUTLINE : Style.PRIMARY,
                caption, () -> {
                    var menu = new ArrayList<LiquidWidgets.MenuOption>();
                    menu.add(LiquidWidgets.MenuOption.item(zhEn("全部", "All"), java.util.Objects.equals(current, all),
                            () -> { k.ui.closePopup(); choose.accept(all); }));
                    options.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e ->
                            menu.add(LiquidWidgets.MenuOption.item(e.getValue(), e.getKey().equals(current),
                                    () -> { k.ui.closePopup(); choose.accept(e.getKey()); })));
                    k.ui.openContextMenu("wa_filter", k.window.x() + box.x(), k.window.y() + box.bottom(), title, menu);
                });
    }
}
