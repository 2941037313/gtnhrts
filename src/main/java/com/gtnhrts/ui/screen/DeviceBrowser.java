package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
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

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** One browser per tab and removed view. Opening a group or a detail never overwrites its parent's scroll. */
final class DeviceBrowser {
    private final boolean storage, removed;
    private final DeviceGrid.Position root = new DeviceGrid.Position();
    private final DeviceGrid.Position members = new DeviceGrid.Position();
    private final DeviceGrid.Position split = new DeviceGrid.Position();
    private Filter filter = Filter.ALL;
    private String opened;
    private Result result;
    private List<Device> source;
    private BlockPos3 focused;
    private final Map<Category, String> categories = new EnumMap<>(Category.class);
    private final Map<String, String> models = new TreeMap<>();
    private final Map<String, String> tiers = new java.util.LinkedHashMap<>();

    DeviceBrowser(boolean storage, boolean removed) {
        this.storage = storage;
        this.removed = removed;
    }

    Filter filter() { return filter; }
    Result result() { return result; }

    void filter(Filter next) {
        if (next.equals(filter)) return;
        filter = next;
        opened = null;
        result = null;
        root.startAt(0);
    }

    void open(Group group) {
        opened = group.key();
        result = null;
        members.startAt(0);
    }

    boolean back() {
        if (opened == null) return false;
        opened = null;
        result = null;
        return true;
    }

    void prepare(List<Device> devices, String query) {
        filter(filter.search(query));
        if (source == devices && result != null) return;
        source = devices;
        result = DeviceCatalog.group(devices, storage, removed, filter, opened);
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

    void build(CommanderWidgets k, CommanderBounds area, LiquidWidgets.TextInput search, BlockPos3 selected,
               Consumer<Group> hover, BiConsumer<Group, Integer> press) {
        var bar = area.top(28);
        boolean wrap = !storage && opened == null && bar.w() < 522;
        int controls = opened != null || storage ? Math.min(142, bar.w() / 2) : Math.min(390, bar.w() * 61 / 100);
        var filters = wrap ? area.below(31).top(26) : bar.right(controls);
        k.content(wrap ? bar : bar.before(controls + 5),
                (x,y,w,h,mx,my) -> k.ui.drawTextInputWithIcon(search,x,y,w,h,Icon.SEARCH));
        if (opened != null) {
            k.button(filters, storage ? zhEn("返回仓储", "Back to storage") : zhEn("返回机型", "Back to models"),
                    Icon.CHEVRON_LEFT, Style.OUTLINE, result.opened().title(), this::back);
        } else {
            choice(k, storage ? filters : filters.cell(0,3,4), zhEn("全部类别", "Category"),
                    categories, filter.category(), null, value -> filter(new Filter(value, "", "", filter.query())));
            if (!storage) {
                choice(k, filters.cell(1,3,4), zhEn("全部机型", "Model"), models, filter.model(), "",
                        value -> filter(new Filter(filter.category(), value, "", filter.query())));
                choice(k, filters.cell(2,3,4), zhEn("全部电压", "Voltage"), tiers, filter.tier(), "",
                        value -> filter(new Filter(filter.category(), filter.model(), value, filter.query())));
            }
        }
        var grid = area.below(wrap ? 62 : 33);
        if (result.tiles().isEmpty()) {
            boolean filtered = !filter.equals(Filter.ALL);
            String hint = filtered ? zhEn("没有匹配的设备，点击清除筛选", "No matches. Clear filters")
                    : removed ? zhEn("没有已移除的设备", "No removed devices")
                    : zhEn("没有找到设备，请刷新或检查工作范围", "Refresh or check the work area");
            k.button(grid, hint, Style.TEXT, filtered ? () -> {
                search.value = "";
                search.syncCaret();
                filter(Filter.ALL);
            } : null);
            return;
        }
        Group chosen = null;
        if (selected != null) for (var tile : result.tiles()) {
            if (!tile.single() || !tile.first().at(selected)) continue;
            chosen = tile;
            if (focused == null) split.startAt(result.tiles().indexOf(tile));
            break;
        }
        focused = selected;
        if (grid.h() > 0) k.root.child(new DeviceGrid(k, grid, result.tiles(),
                chosen != null ? split : opened == null ? root : members, chosen, hover, press));
    }

    private <T> void choice(CommanderWidgets k, CommanderBounds box, String title, Map<T,String> options,
                            T current, T all, Consumer<T> choose) {
        String caption = java.util.Objects.equals(current, all) ? title : options.getOrDefault(current, title);
        k.button(box, caption + " ▾", null, current == null || current.equals(all) ? Style.OUTLINE : Style.PRIMARY,
                caption, () -> {
                    var menu = new ArrayList<LiquidWidgets.MenuOption>();
                    menu.add(LiquidWidgets.MenuOption.item(title, java.util.Objects.equals(current, all),
                            () -> { k.ui.closePopup(); choose.accept(all); }));
                    options.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e ->
                            menu.add(LiquidWidgets.MenuOption.item(e.getValue(), e.getKey().equals(current),
                                    () -> { k.ui.closePopup(); choose.accept(e.getKey()); })));
                    k.ui.openContextMenu("wa_filter", k.window.x() + box.x(), k.window.y() + box.bottom(), title, menu);
                });
    }
}
