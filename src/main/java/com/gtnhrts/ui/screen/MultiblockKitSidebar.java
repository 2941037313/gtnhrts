package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.MultiblockKitState;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.world.GtMultiblockKitExtractor;

import java.util.ArrayList;
import java.util.Comparator;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Kept on the tree return stack. No widgets, inventory or world references survive a page change. */
final class MultiblockKitSidebar {
    private final QueueEntry owner;
    private final MultiblockKitState state;
    private boolean collapsed;
    private QueueEntry before;
    private String childId;

    // Names, icons and the per-build count open the same picker. Only the two
    // small controls on adjustable rows change quantities.
    static boolean modelArea(int x, int end, boolean fixed) {
        return x >= 23 && x < end - (fixed ? 0 : 42);
    }

    private MultiblockKitSidebar(QueueEntry row, MultiblockKitState state, boolean collapsed) {
        this.owner = row;
        this.state = state;
        this.collapsed = collapsed;
    }

    static CommanderBounds build(LiquidCommanderScreen host, CommanderWidgets k, RecipeWorkspace.View view,
                                 CommanderBounds area, boolean editable) {
        var row = view.order();
        MultiblockKitSidebar page;
        if (host.treeContext() instanceof MultiblockKitSidebar existing && existing.owner == row) page = existing;
        else {
            var state = MultiblockKitState.restore(GtMultiblockKitExtractor.find(row.target), row);
            if (state == null) return area;
            page = new MultiblockKitSidebar(row, state, area.w() < 545);
            host.treeContext(page);
        }
        return page.draw(host, k, view, area, editable);
    }

    private CommanderBounds draw(LiquidCommanderScreen host, CommanderWidgets k, RecipeWorkspace.View view,
                                  CommanderBounds area, boolean editable) {
        var p = k.colors;
        int width = collapsed ? 30 : Math.min(236, Math.max(150, area.w() * 2 / 5));
        var box = area.right(width);
        var title = box.top(26);
        String label = zhEn("多方块套装", "Multiblock kit");
        String hint = state.approximate() ? zhEn("参考清单，请在 NEI 核对层数、专用仓和机壳下限",
                "Estimate. Check layers, special hatches and casing minimum in NEI.") : label;
        k.icon(title.right(26), collapsed ? Icon.CUBE_3D : Icon.CHEVRON_RIGHT, collapsed ? label : hint, () -> {
            collapsed = !collapsed;
            host.refreshView();
        });
        if (collapsed) return area.before(width + 3);
        String summary = label + (state.approximate() ? " *" : "") + zhEn(" · 已选 ", " · ") + state.targets().size();
        k.paint(title.before(27), (w,h,over) -> {
            strong(summary, 1, 0, w, h, 12, p.ink);
            if (over) k.tooltip(hint);
        });
        var stock = view.plan().initialStockSnapshot;
        boolean shortcuts = box.h() >= 92;
        if (shortcuts) {
            var bar = box.bottom(26);
            k.button(bar.cell(0, 2, 3), zhEn("全选缺料项", "Missing"), null, Style.OUTLINE,
                    zhEn("库存不足的项目按整套数量制作，已有足量的跳过", "Make full rows with insufficient stock"),
                    !editable ? null : () -> {
                        if (state.selectMissing(stock, owner.getCount())) refresh(host);
                        else host.showToast(zhEn("库存已足够，保留原选择", "All parts in stock. Selection unchanged."));
                    });
            k.button(bar.cell(1, 2, 3), zhEn("仅控制器", "Controller"), Style.OUTLINE, !editable ? null : () -> {
                state.controllerOnly();
                refresh(host);
            });
        }
        var list = box.below(27).above(shortcuts ? 28 : 0);
        int origin = k.window.x() + list.x();
        int end = list.w() - VIRTUAL_GUTTER;
        k.virtualList("kit_" + owner.entryId, list, state.size(), 36, 24, 24, state::item, null,
                (i,w,h,over) -> {
                    int x = host.pointerX() - origin;
                    var part = state.part(i);
                    if (over) rect(0, 0, w, h - 1, 4, p.hover);
                    RtsIcons.draw(state.selected(i) ? Icon.CHECK : Icon.PLUS, 11, 18, 15,
                            state.selected(i) ? p.accent : p.muted);
                    String name = RecipeLabels.name(state.item(i));
                    text(name, 51, 1, w - 52, 16, 11, p.ink);
                    String amount = "×" + state.count(i);
                    int right = w - (part.fixedCount() ? 0 : 42);
                    boolean picker = editable && part.variants().size() > 1;
                    strong(amount, 51, 17, right - 52 - (picker ? 16 : 0), 18, 12, p.ink);
                    if (picker) RtsIcons.draw(Icon.CHEVRON_DOWN, right - 9, 26, 12,
                            over && modelArea(x, end, part.fixedCount()) ? p.accent : p.muted);
                    if (!part.fixedCount()) {
                        RtsIcons.draw(Icon.MINUS, w - 31, 26, 15, editable && state.canAdjust(i,-1) ? p.ink : p.muted);
                        RtsIcons.draw(Icon.PLUS, w - 10, 26, 15, editable && state.canAdjust(i,1) ? p.ink : p.muted);
                    }
                    if (over) k.tooltip(name + " " + amount + "\n" + tip(i, x, end, editable));
                }, (i,button) -> {
                    if (host.treeContext() != this) return;
                    int x = host.pointerX() - origin;
                    boolean model = modelArea(x, end, state.part(i).fixedCount());
                    if (button == 1 && model && state.count(i) > 0) {
                        int n = Math.multiplyExact(state.count(i), owner.getCount());
                        if (n > QueueEntry.maxAllowedCount(state.item(i))) {
                            host.showToast(zhEn("超过单项预览上限，按上限查看", "Showing the maximum preview quantity"));
                        }
                        var child = owner.partDraft(state.item(i), n, view.plan().rootTree);
                        before = editable ? child.previewWithCount(child.getCount()) : null;
                        childId = child.entryId;
                        host.treeContext(this);
                        host.openChild(child);
                    } else if (button == 0 && editable) {
                        if (x < 23) {
                            if (state.toggle(i)) refresh(host);
                            else host.showToast(zhEn("至少选择一项数量大于零的部件", "Keep one non-empty row selected"));
                        } else if (!state.part(i).fixedCount() && x >= end - 42) {
                            if (state.adjust(i, x >= end - 21 ? 1 : -1)) refresh(host);
                        } else if (model) {
                            var variants = new ArrayList<>(state.part(i).variants());
                            if (variants.size() == 1) {
                                host.showToast(zhEn("只有一种型号", "Only one model"));
                                return;
                            }
                            variants.sort(Comparator.comparing(key -> stock.getOrDefault(key, 0) <= 0));
                            var options = new ArrayList<LiquidWidgets.MenuOption>();
                            for (ItemKey key : variants) {
                                String detail = zhEn("库存 ", "In stock ") + stock.getOrDefault(key, 0);
                                options.add(LiquidWidgets.MenuOption.material(key, detail, key.equals(state.item(i)), () -> {
                                    k.ui.closePopup();
                                    if (host.treeContext() == this && state.choose(i, key)) refresh(host);
                                }));
                            }
                            k.ui.openPointerMenu("kit_variant", zhEn("等级 / 型号", "Tier / model"), options);
                        }
                    }
                });
        return area.before(width + 5);
    }

    private String tip(int i, int x, int end, boolean editable) {
        if (!editable) return zhEn("当前只读", "Read-only");
        if (x < 23) return zhEn("勾选决定本单造什么。取消勾选仍占结构位。",
                "Select what to make. Unchecked parts still occupy slots.");
        if (modelArea(x, end, state.part(i).fixedCount())) return (state.part(i).variants().size() == 1 ? zhEn("固定型号", "Single model")
                : zhEn("左键换等级或型号", "Left-click to change tier or model"))
                + (state.count(i) == 0 ? "" : zhEn("\n右键查看部件树，返回时带回配方", "\nRight-click for part tree. Back applies recipe changes."));
        if (state.isShell(i)) return zhEn("机壳随仓位调整，至少保留 ×", "Casings follow hatch counts. Minimum ×")
                + state.minimumShell();
        if (state.part(i).fixedCount()) return zhEn("每套固定数量", "Fixed per build");
        if (x >= end - 42 && !state.canAdjust(i, x >= end - 21 ? 1 : -1)) {
            if (x < end - 21) return zhEn("已达数量下限", "Minimum reached");
            if (state.effectiveCasingCount() == state.minimumShell())
                return zhEn("至少保留机壳 ×", "Minimum casings ×") + state.minimumShell();
            return zhEn("可用仓位已满", "No compatible slot left");
        }
        return zhEn("每套安装数量。增加占用机壳，减到 0 表示不安装。", "Per build. Each hatch replaces a casing. Zero leaves it out.");
    }

    private void refresh(LiquidCommanderScreen host) {
        state.apply(owner);
        host.refreshRoute(owner, false);
        host.refreshView();
    }

    boolean returnFrom(QueueEntry parent, QueueEntry child) {
        if (parent != owner || child == null || before == null || !child.entryId.equals(childId)) return false;
        long version = owner.editVersion();
        owner.mergePartEdits(before, child);
        before = null;
        childId = null;
        return owner.editVersion() != version;
    }
}
