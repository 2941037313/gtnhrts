package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import com.gtnhrts.ui.planner.TreeMaterialKind;
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.ui.planner.RtsTreeLayout.PositionedNode;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect;

/** 只负责展示订单的规划结果。点选后交给队列重新扣库存，不在界面里另算一套用量。 */
final class RecipeTreeCanvas {
    private boolean sideSummary, preview;
    private Consumer<RecipeTreeNode> cycle;
    void options(boolean sideSummary, Consumer<RecipeTreeNode> cycle) {
        preview = false;
        this.sideSummary = sideSummary;
        this.cycle = cycle;
    }

    void focus(ItemKey key) {
        if (tree == null || key == null) return;
        for (var node : tree.nodes) if (key.equals(node.data.item)) {
            jumped = node;
            center(node);
            return;
        }
    }

    private final RtsTreeLayout.Viewport view = new RtsTreeLayout.Viewport();
    private final LiquidWidgets ui;
    private final Function<ItemKey, ItemStack> icons;
    private RtsTreeLayout.TreeVolume tree;
    private RecipeTreeSummary summary;
    private QueueEntry entry;
    private ProductionPlan plan;
    private Set<String> folded = Set.of();
    private boolean filtered, visible, dragging, moved;
    private int x, y, w, h, dragX, dragY;
    private String focusPath;
    private ItemKey focusItem;
    private LiquidWidgets.TextInput search;
    private int matchIndex = -1;
    private final ArrayDeque<PositionedNode> jumpHistory = new ArrayDeque<>();
    private final Map<ItemKey, TreeMaterialKind> materials = new HashMap<>();
    private final Map<ItemKey, Integer> occurrences = new HashMap<>();
    private PositionedNode jumped;

    RecipeTreeCanvas(LiquidWidgets ui, Function<ItemKey, ItemStack> icons) {
        this.ui = ui;
        this.icons = icons;
    }

    void beginFrame() { visible = false; }
    void release() { dragging = false; }

    boolean drag(int mx, int my) {
        if (!visible || !dragging) return false;
        view.pan(mx - dragX, my - dragY);
        dragX = mx;
        dragY = my;
        moved = true;
        return true;
    }

    boolean wheel(int mx, int my, int wheel) {
        if (!visible || !inside(mx, my)) return false;
        view.zoomAt(mx - x, my - y, wheel > 0 ? 1.2 : 1 / 1.2);
        moved = true;
        return true;
    }

    private boolean inside(int mx, int my) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    void fit() {
        if (tree == null) return;
        view.fit(tree, w, h);
        // A one-step recipe belongs directly under the queue toolbar, even in a tall window.
        if (preview && view.screenY(0) > 14) view.pan(0, 14 - view.screenY(0));
        moved = false;
    }

    private void center(PositionedNode n) {
        if (view.scale() < 0.85) view.zoomAt(0, 0, 1 / view.scale());
        view.pan(w / 2 - view.screenX(n.centerX()), h / 2 - view.screenY(n.y + n.height / 2));
        moved = true;
    }

    /** 在已展开的节点内循环定位。搜索只移动视口，不重新规划或改变订单。 */
    private void findNext() {
        findNext(true);
    }

    private void findNext(boolean moveView) {
        String query = search.value.trim().toLowerCase(Locale.ROOT);
        int count = tree.nodes.size();
        if (!query.isEmpty()) {
            for (int i = 1; i <= count; i++) {
                int index = (matchIndex + i) % count;
                PositionedNode n = tree.nodes.get(index);
                ItemKey key = n.data.item;
                if (key != null && (key.displayName.toLowerCase(Locale.ROOT).contains(query)
                        || key.registryId.toLowerCase(Locale.ROOT).contains(query)
                        || n.data.recipe != null && machineName(n.data).toLowerCase(Locale.ROOT).contains(query))) {
                    matchIndex = index;
                    if (moveView) { jumped = null; center(n); }
                    return;
                }
            }
        }
        matchIndex = -1;
    }

    private void update(QueueEntry row, ProductionPlan displayed, Set<String> collapsed,
                        boolean missingOnly, int width, int height) {
        boolean reset = entry != row || w != width || h != height || filtered != missingOnly;
        boolean changed = plan != displayed;
        if (!reset && !changed && folded.equals(collapsed)) return;
        if (reset) {
            release();
            moved = false;
            focusPath = null;
        }
        if (entry != row && search != null) search.value = "";
        matchIndex = -1;
        entry = row;
        w = width;
        h = height;
        filtered = missingOnly;
        folded = Set.copyOf(collapsed);
        if (changed) summary = RecipeTreeSummary.from(displayed);
        plan = displayed;
        tree = RtsTreeLayout.horizontal(plan.rootTree, folded, filtered);
        jumped = null;
        jumpHistory.clear();
        materials.clear();
        occurrences.clear();
        for (PositionedNode n : tree.nodes) {
            if (n.data.item == null) continue;
            occurrences.merge(n.data.item, 1, Integer::sum);
            materials.computeIfAbsent(n.data.item, RecipeTreeCanvas::materialKind);
        }
        if (!preview && search != null && !search.value.trim().isEmpty()) {
            // 刷新库存或折叠分支时重新核对匹配标记，保留玩家当前的视角。
            findNext(false);
        }
        if (!moved) {
            fit();
            // Keep every branch in the inline preview, even when its column is at minimum width.
            if (!preview && view.scale() < 0.65 && !tree.nodes.isEmpty()) center(tree.nodes.get(0));
        } else if (focusPath != null) {
            for (PositionedNode n : tree.nodes) {
                if (focusPath.equals(n.path) && focusItem.equals(n.data.item)) {
                    center(n);
                    break;
                }
            }
        }
        focusPath = null;
    }

    /** The queue provides its own compact status and controls above the canvas. */
    void preview(Minecraft mc, QueueEntry row, ProductionPlan displayed, Set<String> collapsed,
                 int x, int y, int w, int h, int mx, int my,
                 Consumer<RecipeTreeNode> pick, Consumer<RecipeTreeNode> process) {
        preview(mc, row, displayed, collapsed, false, x, y, w, h, mx, my, pick, process);
    }

    void preview(Minecraft mc, QueueEntry row, ProductionPlan displayed, Set<String> collapsed, boolean checking,
                 int x, int y, int w, int h, int mx, int my,
                 Consumer<RecipeTreeNode> pick, Consumer<RecipeTreeNode> process) {
        preview = true;
        cycle = null;
        draw(mc, row, displayed, collapsed, false, x, y, w, h, mx, my, checking, pick, process);
    }

    void draw(Minecraft mc, QueueEntry row, ProductionPlan displayed, Set<String> collapsed, boolean missingOnly,
              int left, int top, int width, int height, int mx, int my, boolean checking,
              Consumer<RecipeTreeNode> choose, Consumer<RecipeTreeNode> chooseProcess) {
        visible = true;
        int margin = preview ? 0 : 6;
        int legend = !preview && height >= 230 ? 24 : 0;
        int footer = !preview && height >= 238 && !sideSummary ? 58 : 0;
        x = left + margin;
        y = top + (preview ? 0 : 36 + legend);
        update(row, displayed, collapsed, missingOnly, width - 2 * margin, top + height - y - margin - footer);
        RtsTheme.Palette pal = CommanderSkin.palette();
        if (!preview) drawToolbar(top, mx, my, checking, pal);
        if (legend > 0) drawLegend(collapsed, mx, my, pal);
        drawRoundedRect(x, y, w, h, 7, pal.trmWorkspaceBg());
        ui.addHit(x, y, w, h, () -> {
            dragging = true;
            dragX = mx;
            dragY = my;
        });
        LiquidGlassRenderer.pushClip(mc, x, y, w, h);
        try {
            PositionedNode hovered = inside(mx, my) ? view.hit(tree, mx - x, my - y) : null;
            PositionedNode selected = jumped != null ? jumped : matchIndex < 0 ? null : tree.nodes.get(matchIndex);
            PositionedNode active = hovered != null ? hovered : selected;
            for (PositionedNode n : tree.nodes) {
                if (n.parent != null && !RtsTreeLayout.directLink(n, active)) drawLink(n, pal, false);
            }
            for (PositionedNode n : tree.nodes) if (RtsTreeLayout.directLink(n, active)) drawLink(n, pal, true);
            for (PositionedNode n : tree.nodes) {
                int nx = x + view.screenX(n.x), ny = y + view.screenY(n.y);
                if (x + view.screenX(n.x + n.width) <= x || view.screenX(n.visualLeft() - 12) >= w
                        || view.screenY(n.visualBottom() + 20) <= 0 || ny >= y + h || n.data.item == null) continue;
                drawNode(mc, n, nx, ny, pal, mx, my, collapsed, choose, chooseProcess,
                        n == hovered, n == selected, active != null && (n == active || n.parent == active || active.parent == n));
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }
        if (footer > 0) drawSummary(mc, y + h + 6, pal, mx, my);
    }

    private void drawToolbar(int top, int mx, int my, boolean checking, RtsTheme.Palette pal) {
        int controls = x + w - 134;
        ui.icon(controls, top + 5, 26, RtsIcons.Icon.MINUS, "text", zhEn("缩小 · 滚轮向下", "Zoom out · Scroll down"),
                mx, my, () -> wheel(x + w / 2, y + h / 2, -1));
        RtsTrueTypeFont.regular(11.5f).drawCentered(Math.round(view.scale() * 100) + "%", controls + 48, top + 10, pal.ink);
        ui.icon(controls + 70, top + 5, 26, RtsIcons.Icon.PLUS, "text", zhEn("放大 · 滚轮向上", "Zoom in · Scroll up"),
                mx, my, () -> wheel(x + w / 2, y + h / 2, 1));
        ui.icon(controls + 104, top + 5, 26, RtsIcons.Icon.FIT, "text", zhEn("显示全图", "Fit to view"), mx, my, this::fit);

        int statusRight = controls - 6;
        if (w >= 390) {
            if (search == null) {
                search = ui.registerInput("tree_find", "", zhEn("查找物品或机器", "Item or machine"), 64);
                search.onChange = () -> { matchIndex = -1; findNext(); };
                search.onEnter = this::findNext;
            }
            int searchW = Math.min(164, w / 3);
            statusRight -= searchW;
            ui.drawTextInputWithIcon(search, statusRight, top + 5, searchW, 26, RtsIcons.Icon.SEARCH);
            if (matchIndex < 0 && !search.value.trim().isEmpty()) {
                LiquidGlassRenderer.drawRoundedOutline(statusRight, top + 5, searchW, 26, 8, 1, pal.trmWarn());
            }
            if (mx >= statusRight && mx < statusRight + searchW && my >= top + 5 && my < top + 31) {
                boolean noMatch = matchIndex < 0 && !search.value.trim().isEmpty();
                ui.deferTooltip(noMatch ? zhEn("已展开的分支中未找到", "No match in expanded branches")
                                : zhEn("查找已展开的物品或机器", "Find items or machines in expanded branches"),
                        zhEn("Enter 定位下一个", "Enter for next match"), mx, my);
            }
        }

        String status;
        int color;
        if (checking) {
            status = zhEn("正在检查…", "Checking…");
            color = pal.muted;
        } else if (plan.success) {
            status = zhEn("可以合成", "Ready to craft");
            color = pal.trmOk();
        } else if (ProductionQueue.get().requiresPatterns() && plan.rootTree.recipe == null && !entry.hasRoutePin(entry.target)
                && ProductionQueue.get().patternFor(entry.target) == null) {
            status = zhEn("缺少样板，点 ＋ 选择成品配方", "Missing pattern. Click + to pick a recipe");
            color = pal.trmAccentText();
        } else if (!plan.routeStationShortfalls.isEmpty()) {
            status = plan.routeStationShortfalls;
            color = pal.trmDanger();
        } else if (ProductionQueue.get().requiresPatterns() && plan.missing.stream().anyMatch(ProductionPlan.MissingRequirement::missingPattern)) {
            status = OrderMaterials.issue(plan);
            color = pal.trmWarn();
        } else if (!summary.missing.isEmpty()) {
            Map.Entry<ItemKey, Integer> gap = summary.missing.entrySet().iterator().next();
            status = summary.missing.size() == 1
                    ? zhEn("还缺 ", "Missing ") + label(gap.getKey(), gap.getValue())
                    : zhEn("还缺 " + summary.missing.size() + " 种材料", summary.missing.size() + " missing materials");
            color = pal.trmWarn();
        } else {
            status = ProductionQueue.get().requiresPatterns() ? zhEn("点 ＋ 选择配方", "Click + to pick a recipe")
                    : zhEn("暂无可用配方", "No usable recipe");
            color = pal.trmWarn();
        }
        RtsTrueTypeFont title = RtsTrueTypeFont.bold(11.5f);
        title.draw(title.trim(status, statusRight - x - 16), x + 8, top + 10, color);
        if (mx >= x && mx < statusRight && my >= top && my < top + 35) {
            ui.deferTooltip(status, plan.routeDiagnosticNote.isEmpty()
                    ? zhEn("点物品选配方，拖动画布平移，滚轮缩放", "Click an item to pick a recipe. Drag to pan, scroll to zoom.")
                    : plan.routeDiagnosticNote, mx, my);
        }
    }

    private static String machineName(RecipeTreeNode data) {
        return TreeProcess.of(data.recipe).name();
    }

    static RtsIcons.Icon processIcon(RecipeStep.Kind kind) {
        return switch (kind) {
            case BLACKBOX_LINE, PASSIVE_LINE -> RtsIcons.Icon.LINES;
            case TIC_SMELTERY_MELT, TIC_SMELTERY_ALLOY, TIC_CASTING_BASIN, TIC_CASTING_TABLE,
                    TIC_PART_BUILDER, TIC_TOOL_ASSEMBLY, TIC_STENCIL -> RtsIcons.Icon.TINKERS;
            case GT_MACHINE, ENDER_IO -> RtsIcons.Icon.SETTINGS;
            case SMELTING -> RtsIcons.Icon.BOLT;
            case WATER_FILL, CAULDRON_WASH -> RtsIcons.Icon.DOWNLOAD;
            default -> RtsIcons.Icon.CRAFTING;
        };
    }

    static TreeMaterialKind materialKind(ItemKey key) {
        var fluid = key.isFluid() ? net.minecraftforge.fluids.FluidRegistry.getFluid(key.getFluidName()) : null;
        return TreeMaterialKind.of(key, fluid == null ? null : fluid.isGaseous());
    }

    static int tint(TreeMaterialKind kind, RtsTheme.Palette p) {
        return switch (kind) {
            case ITEM -> p.dark ? 0xFF8AD9C4 : 0xFF12695A;
            case LIQUID -> p.dark ? 0xFF58BEFF : 0xFF07639D;
            case GAS -> p.dark ? 0xFFC39DFF : 0xFF7234AD;
        };
    }

    static int processTint(RtsTheme.Palette p) {
        return p.dark ? 0xFFFFBF66 : 0xFF984B08;
    }

    static void shape(TreeMaterialKind kind, double x, double y, double w, double h, int color) {
        switch (kind) {
            case ITEM -> drawRoundedRect(x, y, w, h, h * .12, color);
            case LIQUID -> drawRoundedRect(x, y, w, h, h * .5, color);
            case GAS -> LiquidGlassRenderer.drawHexagon(x, y, w, h, h * .32, color);
        }
    }

    private void drawLegend(Set<String> collapsed, int mx, int my, RtsTheme.Palette pal) {
        int cy = y - 14, tx = x + 6;
        var font = RtsTrueTypeFont.regular(10.5f);
        String[] labels = {
                zhEn("物品", "Item"), zhEn("液体", "Liquid"), zhEn("气体", "Gas"), zhEn("工序", "Step"),
                zhEn("本次", "Order"), zhEn("样板", "Pattern")
        };
        for (int i = 0; i < labels.length; i++) {
            if (tx + 18 + font.width(labels[i]) > x + w - 78) break;
            if (i == 3) LiquidGlassRenderer.drawHexagon(tx, cy - 6, 14, 12, 7, processTint(pal));
            else if (i < 3) {
                TreeMaterialKind kind = TreeMaterialKind.values()[i];
                shape(kind, tx, cy - 5, 14, 10, tint(kind, pal));
            } else {
                int c = i == 4 ? pal.accent : pal.trmOk();
                drawRoundedRect(tx, cy - 5, 14, 10, 3, c);
                drawRoundedRect(tx + 2, cy - 3, 10, 6, 2, RtsTheme.blendColor(pal.trmSurface(), c, .24f));
            }
            font.draw(labels[i], tx + 18, cy - font.height() / 2, pal.muted);
            tx += 26 + (int) font.width(labels[i]);
        }
        if (!jumpHistory.isEmpty()) ui.icon(x + w - 74, cy - 11, 22, RtsIcons.Icon.CHEVRON_LEFT, "text",
                zhEn("返回上一个位置", "Back to previous branch"), mx, my, () -> {
                    jumped = jumpHistory.pop();
                    center(jumped);
                });
        ui.icon(x + w - 48, cy - 11, 22, RtsIcons.Icon.COLLAPSE, "text", zhEn("收起一层", "Fold one level"),
                mx, my, () -> step(collapsed, false));
        ui.icon(x + w - 24, cy - 11, 22, RtsIcons.Icon.EXPAND, "text", zhEn("展开一层", "Unfold one level"),
                mx, my, () -> step(collapsed, true));
    }

    private void step(Set<String> collapsed, boolean expand) {
        if (tree.stepLayer(collapsed, expand)) moved = false;
    }

    private void drawLink(PositionedNode n, RtsTheme.Palette pal, boolean active) {
        int start = x + view.screenX(n.x + n.width);
        int end = x + view.screenX(n.parent.visualLeft());
        int fromY = y + view.screenY(n.y + n.height / 2);
        int toY = y + view.screenY(n.parent.y + n.parent.height / 2);
        if (end < x || start > x + w || Math.max(fromY, toY) < y || Math.min(fromY, toY) > y + h) return;
        int elbow = (start + end) / 2;
        int color = active ? pal.accent : RtsTheme.blendColor(pal.trmWorkspaceBg(), pal.muted, .75f);
        double stroke = Math.max(1, (active ? 2.5 : 1.4) * view.scale());
        drawRoundedRect(start, fromY - stroke / 2, elbow - start + stroke / 2, stroke, 0, color);
        drawRoundedRect(elbow - stroke / 2, Math.min(fromY, toY) - stroke / 2,
                stroke, Math.abs(toY - fromY) + stroke, 0, color);
        drawRoundedRect(elbow, toY - stroke / 2, end - elbow, stroke, 0, color);
        arrow(end - 5 * view.scale(), toY, view.scale(), color);
    }

    static void arrow(double cx, double cy, double scale, int color) {
        RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, cx, cy, Math.max(6, 12 * scale), color);
    }

    private void drawNode(Minecraft mc, PositionedNode n, int nx, int ny, RtsTheme.Palette pal, int mx, int my,
                          Set<String> collapsed, Consumer<RecipeTreeNode> choose, Consumer<RecipeTreeNode> chooseProcess,
                          boolean hover, boolean selected, boolean route) {
        RecipeTreeNode data = n.data;
        TreeMaterialKind kind = materials.get(data.item);
        int tint = tint(kind, pal);
        boolean select = data.recipe == null && data.missing;
        boolean processHover = hover && n.containsProcess(view.worldX(mx - x), view.worldY(my - y));
        double s = view.scale();
        int nw = x + view.screenX(n.x + n.width) - nx, nh = y + view.screenY(n.bottomY()) - ny;
        int cx = x + view.screenX(n.centerX());
        boolean repeated = occurrences.get(data.item) > 1;
        boolean pinned = entry.hasRoutePin(data.item);
        boolean pattern = !pinned && ProductionQueue.get().patternFor(data.item) != null;
        int markColor = pinned ? pal.accent : pattern ? pal.trmOk() : 0;
        boolean alert = data.isStationMissing() || data.missing;
        int status = alert ? pal.trmDanger() : markColor != 0 ? markColor : tint;
        boolean focus = selected || hover;
        if (focus) shape(kind, nx - 3, ny - 3, nw + 6, nh + 6, RtsTheme.withAlpha(pal.accent, .45f));
        // 给本单手选/样板节点加粗独立框色，即使缩到极小（nh < 13）也能一眼区分默认与已钉选配方。
        // Focus adds a halo. The error outline remains visible below both text and icon thresholds.
        shape(kind, nx, ny, nw, nh, focus && !alert ? pal.accent : status);
        if (nh >= 7) {
            double inset = Math.max(alert || markColor != 0 ? 1.8 : 1.0, (markColor != 0 ? 2.0 : 1.45) * s);
            int fillTint = markColor != 0 ? markColor : tint;
            float fillAlpha = markColor != 0 ? (focus ? .28f : .16f) : (focus ? .22f : .09f);
            shape(kind, nx + inset, ny + inset, nw - inset * 2, nh - inset * 2,
                    RtsTheme.blendColor(pal.trmSurface(), fillTint, fillAlpha));
        }
        // 当已钉选/样板节点同时处于缺机器/缺料告警态时，在节点顶部画固定像素色条，避免红/橙边框盖掉锁定标记。
        if (markColor != 0 && alert && nw >= 6) {
            double barH = Math.max(2.2, Math.min(4.0, 2.8 * s));
            double padX = kind == TreeMaterialKind.ITEM ? Math.max(2, 3 * s) : Math.max(3, nh * .25);
            if (nw - padX * 2 > 2) {
                drawRoundedRect(nx + padX, ny + 1, nw - padX * 2, barH, 1.0, markColor);
            }
        }
        if (nh >= 13) {
            int side = (int) (24 * s);
            boolean text = nh >= 29;
            int ix = text ? nx + (int) ((kind == TreeMaterialKind.ITEM ? 6 : 10) * s) : cx - side / 2;
            icon(mc, data.item, ix, ny + (nh - side) / 2, side, pal);
            if (text) {
                int tx = ix + side + 3, available = nx + nw - tx - (int) (10 * s);
                var name = RtsTrueTypeFont.bold(nh < 38 ? 10 : 11.5f);
                var amount = RtsTrueTypeFont.regular(nh < 38 ? 9 : 10.5f);
                name.draw(name.trimLabel(data.item.displayName, available), tx, ny + nh * .25 - name.height() / 2, pal.ink);
                String value = kind.quantity(data.requiredCount);
                if (select) value = zhEn("缺 ", "Need ") + kind.quantity(Math.max(0, data.requiredCount
                        - data.fromStockCount - data.fromEarlierStages));
                amount.draw(amount.trim(value, available), tx, ny + nh * .70 - amount.height() / 2, status);
            }
            if (markColor != 0) {
                RtsIcons.Icon badge = pinned ? RtsIcons.Icon.PIN : RtsIcons.Icon.BLUEPRINTS;
                RtsIcons.draw(badge, nx + 4, ny + 3, 12, markColor);
            }
            if (repeated) RtsIcons.draw(RtsIcons.Icon.LINES, nx + nw - 4, ny + 2, 12, tint);
        } else if (markColor != 0) {
            LiquidGlassRenderer.drawCircle(nx + 2.5, ny + 2.5, 2.3, markColor);
        }
        Runnable pick = () -> {
            if (repeated && net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                PositionedNode next = tree.nextOccurrence(n);
                if (next != null) {
                    if (jumpHistory.size() >= 32) jumpHistory.removeLast();
                    jumpHistory.push(n);
                    jumped = next;
                    center(next);
                    return;
                }
            }
            focusPath = n.path;
            focusItem = data.item;
            choose.accept(data);
        };
        Runnable toggle = () -> {
            if (!collapsed.remove(n.path)) collapsed.add(n.path);
            focusPath = n.path;
            focusItem = data.item;
        };
        if (n.hasProcess()) drawProcess(mc, n, route, processHover, pal);
        if (hover) inspect(mc, data, pinned, pattern, repeated, processHover,
                chooseProcess != null, mx, my);
        ui.addShapedHit(nx, ny, nw, nh, pick, n.expandable ? toggle : pick, this::inside);
        if (n.hasProcess()) {
            Runnable processPick = chooseProcess == null ? pick : () -> {
                focusPath = n.path;
                focusItem = data.item;
                chooseProcess.accept(data);
            };
            int rx = (int) Math.ceil(s * RtsTreeLayout.PROCESS_WIDTH / 2), ry = (int) Math.ceil(s * RtsTreeLayout.PROCESS_RY);
            int px = x + view.screenX(n.processX()), cy = y + view.screenY(n.processY());
            ui.addShapedHit(px - rx, cy - ry, 2 * rx + 1, 2 * ry + 1, processPick, n.expandable ? toggle : processPick,
                    (hx, hy) -> inside(hx, hy) && n.containsProcess(view.worldX(hx - x), view.worldY(hy - y)));
            if (cycle != null && s >= .7) {
                int size = Math.max(14, (int) (17 * s));
                int bx = px + rx - size;
                RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, bx + size / 2d, cy, size - 3, pal.accent);
                ui.addShapedHit(bx, cy - size / 2, size, size,
                        () -> cycle.accept(data), processPick, this::inside);
            }
        }
        if (!select && !n.expandable) return;
        int radius = Math.min(11, Math.max(3, (int) Math.round(s * 8)));
        int bx = cx;
        int by = y + view.screenY(n.bottomY() + 10);
        boolean over = inside(mx, my) && Math.abs(mx - bx) <= radius && Math.abs(my - by) <= radius;
        LiquidGlassRenderer.drawCircle(bx, by, radius, over ? pal.accentHover : select ? pal.accent : pal.muted);
        RtsIcons.draw(select || n.collapsed ? RtsIcons.Icon.PLUS : RtsIcons.Icon.MINUS, bx, by, radius * 1.6, pal.trmSurface());
        if (over) {
            String hint = select ? zhEn("选择配方", "Choose recipe") : n.collapsed
                    ? zhEn("展开材料", "Expand ingredients") : zhEn("收起材料", "Collapse ingredients");
            ui.deferTooltip(hint + " · " + data.item.displayName, mx, my);
        }
        ui.addShapedHit(bx - radius, by - radius, radius * 2 + 1, radius * 2 + 1,
                select ? pick : toggle, null, this::inside);
    }

    private void drawProcess(Minecraft mc, PositionedNode n, boolean route, boolean hover, RtsTheme.Palette pal) {
        double scale = view.scale();
        int cx = x + view.screenX(n.processX()), cy = y + view.screenY(n.processY());
        int left = x + view.screenX(n.visualLeft());
        int right = x + view.screenX(n.processX() + RtsTreeLayout.PROCESS_WIDTH / 2);
        int endpoint = x + view.screenX(n.x);
        int half = Math.max(1, (int) (RtsTreeLayout.PROCESS_RY * scale));
        int ink = n.data.isStationMissing() ? pal.trmDanger() : route ? pal.accent : pal.muted;
        drawRoundedRect(right, cy - scale, Math.max(0, endpoint - right), Math.max(1, 2 * scale), 0, ink);
        arrow(endpoint - 5 * scale, cy, scale, ink);
        drawRoundedRect(left, cy - half, right - left, half * 2, 4 * scale, ink);
        if (half < 3) return;
        drawRoundedRect(left + 1, cy - half + 1, right - left - 2, half * 2 - 2, 4 * scale, hover ? pal.hover : pal.surface);
        int side = (int) Math.round(21 * scale);
        int iconX = scale < .7 ? cx - side / 2 : left + (int) (4 * scale);
        ItemKey machine = machineIcon(n.data);
        if (machine != null && icons.apply(machine) != null) icon(mc, machine, iconX, cy - side / 2, side, pal);
        else RtsIcons.draw(processIcon(n.data.recipe.kind), iconX + side / 2d, cy, side, ink);
        if (scale < .7) return;
        int start = iconX + side + 3, available = right - start - (cycle == null ? 4 : (int) (18 * scale));
        CommanderWidgets.strong(machineName(n.data), start, cy - half + 1, available, half, 11, pal.ink);
        CommanderWidgets.text(n.data.batches + zhEn(" 批", " batches"), start, cy, available, half - 1, 10, ink);
    }

    /** Show one physical batch, independent of tree expansion, without touching queue pins. */
    private void preview(Minecraft mc, RecipeStep recipe, int x, int y, int width, RtsTheme.Palette pal) {
        int count = Math.min(5, recipe.inputs.size());
        String label = zhEn("每批用料", "Per batch");
        if (recipe.inputs.size() > count) label += zhEn(" · 另有 " + (recipe.inputs.size() - count) + " 项",
                " · +" + (recipe.inputs.size() - count));
        CommanderWidgets.text(label, x, y, width, 18, 11, pal.muted);
        int pitch = Math.min(35, (width - 55) / Math.max(1, count));
        for (int i = 0; i < count; i++) {
            var input = recipe.inputs.get(i);
            if (input == null) continue;
            if (input.isProgrammedCircuit) {
                CommanderWidgets.center("#" + input.circuitNumber, x + i * pitch, y + 19, pitch, 31, 11, pal.ink);
            } else if (!input.alternatives.isEmpty()) {
                var key = input.displayAlternative();
                if (key != null) drawItem(mc, key, Math.max(1, input.count), x + i * pitch, y + 19, pitch - 1, pal);
            }
        }
        arrow(x + width - 41, y + 35, 1, pal.muted);
        drawItem(mc, recipe.primaryOutput, recipe.primaryOutputCount, x + width - 34, y + 19, 33, pal);
    }

    private void inspect(Minecraft mc, RecipeTreeNode data, boolean pinned, boolean pattern, boolean repeated,
                         boolean process, boolean editable, int mx, int my) {
        var kind = materials.get(data.item);
        String role = switch (kind) {
            case ITEM -> data.catalyst ? zhEn("工具", "Tool") : zhEn("物品", "Item");
            case LIQUID -> zhEn("液体", "Liquid");
            case GAS -> zhEn("气体", "Gas");
        };
        String item = role + " · " + label(data.item, data.requiredCount);
        String machine = data.recipe == null ? "" : machineName(data) + " ×" + data.batches;
        List<String> lines = new ArrayList<>();
        if (data.recipe != null) {
            lines.add(process ? item : machine);
            if (data.isStationMissing()) lines.add(stationHint(data.recipe));
            else if (process && data.station != null) {
                lines.add(data.station.displayName + " · " + data.station.pos);
                if (data.station.isBlastFurnace()) {
                    lines.add(StationDiagnostics.furnace(data.station));
                    if (data.station.blast != null) lines.add(data.station.blast.description());
                }
            }
            if (process) {
                var r = data.recipe;
                List<String> req = new ArrayList<>();
                if (r.minTier > 0) req.add(r.minTier < RtsTheme.GT_TIER_NAMES.length
                        ? RtsTheme.GT_TIER_NAMES[r.minTier] : "T" + r.minTier);
                if (r.requiredHeat > 0) req.add(r.requiredHeat + " K");
                if (r.requiredCircuit >= 0) req.add(zhEn("电路 ", "Circuit ") + r.requiredCircuit);
                if (r.requiresCleanroom) req.add(zhEn("无尘室", "Cleanroom"));
                if (!req.isEmpty()) lines.add(String.join(" · ", req));
                if (!r.extraOutputs.isEmpty()) {
                    var first = r.extraOutputs.get(0);
                    lines.add(zhEn("每批副产物 ", "Byproduct/batch ") + label(first.item, first.count)
                            + (r.extraOutputs.size() > 1 ? " +" + (r.extraOutputs.size() - 1) : ""));
                }
            }
        }
        if (!data.statusNote.isEmpty()) lines.add(data.statusNote);
        if (data.fromStockCount > 0 || data.fromEarlierStages > 0)
            lines.add(zhEn("库存 ", "Stock ") + kind.quantity(data.fromStockCount)
                    + zhEn(" · 已合成 ", " · Prior steps ") + kind.quantity(data.fromEarlierStages));
        lines.add((!editable ? zhEn("点铅笔选择配方", "Use the pencil to create a manual order")
                : process ? zhEn("左键切换工序", "Click to change process") : zhEn("左键选配方", "Click to change recipe"))
                + (data.children.isEmpty() ? "" : zhEn(" · 右键展开或收起", " · Right-click to fold/unfold")));
        if (repeated && !process) lines.add(zhEn("Shift + 左键查找下一个相同物品", "Shift-click to find next occurrence"));
        if (process && cycle != null) lines.add(zhEn("点右侧箭头换一种配方", "Use the arrow to cycle recipes"));
        ui.recipeTooltip((process ? machine : item)
                + (pinned ? zhEn(" · 本次选择", " · Chosen")
                : pattern ? zhEn(" · 样板", " · Pattern") : ""),
                String.join("\n", lines), mx, my, data.recipe == null ? null
                        : (x, y, width, pal) -> preview(mc, data.recipe.physical(), x, y, width, pal));
    }

    private RecipeStep lastMissingRecipe;
    private String lastStationHint;
    private long hintAt;

    private String stationHint(RecipeStep recipe) {
        if (recipe.kind != RecipeStep.Kind.GT_MACHINE) return zhEn("缺机器", "No machine");
        long now = System.nanoTime();
        if (recipe != lastMissingRecipe || now - hintAt > 500_000_000L) {
            BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
            StationRegistry registry = StationRegistry.get();
            var world = Minecraft.getMinecraft().theWorld;
            registry.refreshSyncedMachines(world, feet);
            List<WorldStation> found = registry.getDiscoveredStationsForManagement(feet);
            StorageAccessConfig access = StorageAccessConfig.get();
            lastStationHint = stationHint(recipe, found, access, feet);
            if ("gt.recipe.blastfurnace".equals(recipe.machineId) && found.stream().noneMatch(st -> st.matchesGtMap(recipe.machineId))) {
                BlockPos3 controller = registry.pendingBlastController(world, feet);
                if (controller != null) {
                    var st = registry.reinspectMachine(world, controller, feet);
                    if (st != null) lastStationHint = stationHint(recipe, List.of(st), access, feet);
                    else lastStationHint = controller + (!access.inMachineRange(controller, feet)
                            ? zhEn(" · 高炉超出工作范围，请靠近后重新识别", " · Furnace outside work area. Move closer")
                            : zhEn(" · 已找到高炉控制器，机型或配方表尚未同步", " · Controller found. Waiting for machine data"));
                }
            }
            hintAt = now;
            lastMissingRecipe = recipe;
        }
        return lastStationHint;
    }

    /** 仅在悬停缺机器节点时检查管理列表。受限机器只用于解释，不能加入规划快照。 */
    static String stationHint(RecipeStep recipe, List<WorldStation> discovered, StorageAccessConfig access, BlockPos3 feet) {
        return StationDiagnostics.explain(recipe, discovered, access, feet);
    }


    private static ItemKey machineIcon(RecipeTreeNode node) {
        if (node.recipe.kind == RecipeStep.Kind.GT_MACHINE && node.station != null && node.station.metaTileId > 0)
            return ItemKey.of("gregtech:gt.blockmachines", node.station.metaTileId);
        return switch (node.recipe.kind) {
            case CRAFTING_2X2, CRAFTING_3X3 -> ItemKey.of("minecraft:crafting_table");
            case SMELTING -> ItemKey.of("minecraft:furnace");
            case ENDER_IO -> node.recipe.enderIo() == null ? null : ItemKey.of(node.recipe.enderIo().machine().block);
            default -> null;
        };
    }

    private static String label(ItemKey key, int count) {
        return key.displayName + (key.isFluid() || key.isSmelteryFluid() ? " " + count + " L" : " ×" + count);
    }

    private void drawItem(Minecraft mc, ItemKey key, int count, int nx, int ny, int size, RtsTheme.Palette pal) {
        int side = Math.max(8, Math.min(size - 4, (int) (size * 0.69)));
        icon(mc, key, nx + (size - side) / 2, ny + 2, side, pal);
        if (size < 22) return;
        boolean fluid = TerminalCatalog.fluid(key);
        String amount = count + (fluid ? "L" : "");
        RtsTrueTypeFont f = RtsTrueTypeFont.bold(size >= 39 ? 11 : 10);
        if (f.width(amount) > size - 3) {
            amount = TerminalCatalog.badge(key, count);
            if (f.width(amount) > size - 3) f = RtsTrueTypeFont.bold(9);
        }
        double tx = nx + size - f.width(amount) - 2;
        drawRoundedRect(tx - 1, ny + size - 13, f.width(amount) + 2, 12, 3, RtsTheme.withAlpha(pal.trmSurface(), 0.87f));
        f.draw(amount, tx, ny + size - 13, pal.ink);
    }

    private void icon(Minecraft mc, ItemKey key, int nx, int ny, int size, RtsTheme.Palette pal) {
        ItemStack stack = icons.apply(key);
        if (stack == null) {
            RtsTrueTypeFont f = RtsTrueTypeFont.bold(10);
            f.drawCentered(f.trim(key.displayName, size), nx + size / 2.0, ny + (size - 10) / 2.0, pal.ink);
            return;
        }
        GL11.glPushMatrix();
        try {
            GL11.glTranslatef(nx, ny, 0);
            GL11.glScalef(size / 24f, size / 24f, 1);
            LiquidWidgets.drawItemStack(mc, mc.fontRenderer, stack, 0, 0);
        } finally {
            GL11.glPopMatrix();
        }
    }

    /** 只列出本单用到的类别。图标放不下时保留完整清单入口。 */
    private void drawSummary(Minecraft mc, int sy, RtsTheme.Palette pal, int mx, int my) {
        int left = x + 4;
        int groups = 1 + (summary.materials.isEmpty() ? 0 : 1)
                + (summary.intermediates.isEmpty() ? 0 : 1) + (summary.missing.isEmpty() ? 0 : 1);
        int machinesW = summary.machines.isEmpty() ? 0 : 66;
        int width = (w - 8 - machinesW) / groups;
        if (!summary.missing.isEmpty()) {
            drawGroup(mc, left, sy, width, zhEn("缺料", "Missing"), summary.missing, pal, mx, my);
            left += width;
        }
        if (!summary.materials.isEmpty()) {
            drawGroup(mc, left, sy, width, zhEn("原料", "Inputs"), summary.materials, pal, mx, my);
            left += width;
        }
        if (!summary.intermediates.isEmpty()) {
            drawGroup(mc, left, sy, width, zhEn("中间产物", "Parts"), summary.intermediates, pal, mx, my);
            left += width;
        }
        drawGroup(mc, left, sy, width, zhEn("成品", "Output"), summary.products, pal, mx, my);
        if (machinesW > 0 && ui.drawIconTextButton(x + w - machinesW, sy + 9, machinesW - 4, 30, RtsIcons.Icon.SETTINGS,
                String.valueOf(summary.machines.size()), "text", mx, my, () -> {
                    List<LiquidWidgets.MenuOption> rows = new ArrayList<>();
                    summary.machines.forEach((machine, batches) -> rows.add(LiquidWidgets.MenuOption.item(
                            RtsI18n.machineName(machine) + " ×" + batches, false, null)));
                    ui.openContextMenu("tree_machines", mx, my, zhEn("各机器的加工批数", "Batches by station"), rows);
                }, null)) {
            ui.deferTooltip(zhEn("查看各机器的加工批数", "View batches by station"), mx, my);
        }
    }

    private void drawGroup(Minecraft mc, int left, int sy, int width, String title, Map<ItemKey, Integer> items,
                           RtsTheme.Palette pal, int mx, int my) {
        boolean hover = mx >= left && mx < left + width - 4 && my >= sy && my < sy + 48;
        if (hover) {
            drawRoundedRect(left, sy, width - 4, 48, 6, pal.trmInkHover());
            ui.deferTooltip(title, zhEn("查看完整清单", "Show full list"), mx, my);
        }
        RtsTrueTypeFont font = RtsTrueTypeFont.bold(10.5f);
        font.draw(font.trim(title, width - 12), left + 5, sy + 2, items == summary.missing ? pal.trmDanger() : pal.muted);
        int slots = Math.max(1, (width - 12) / 32);
        int visibleItems = items.size() <= slots ? items.size() : Math.max(0, slots - 1);
        int ix = left + 5;
        int shown = 0;
        for (Map.Entry<ItemKey, Integer> item : items.entrySet()) {
            if (shown >= visibleItems) break;
            drawItem(mc, item.getKey(), item.getValue(), ix, sy + 17, 30, pal);
            if (hover && mx >= ix && mx < ix + 30 && my >= sy + 17) {
                ui.deferTooltip(label(item.getKey(), item.getValue()), zhEn("查看完整清单", "Show full list"), mx, my);
            }
            shown++;
            ix += 32;
        }
        if (shown < items.size()) {
            String count = (shown > 0 ? "+" : "") + (items.size() - shown);
            font.draw(font.trim(count, left + width - 6 - ix), ix, sy + 25, pal.trmAccentText());
        }

        ui.addHit(left, sy, width - 4, 48, () -> {
            List<LiquidWidgets.MenuOption> rows = new ArrayList<>();
            items.forEach((item, count) -> rows.add(LiquidWidgets.MenuOption.item(label(item, count), false, () -> {
                ui.closePopup();
                for (PositionedNode node : tree.nodes) {
                    if (item.equals(node.data.item)) {
                        center(node);
                        break;
                    }
                }
            })));
            ui.openContextMenu("tree_materials", mx, my, title, rows);
        });
    }
}
