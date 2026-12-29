package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionTimeline;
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
import com.gtnhrts.ui.planner.TreeProcess;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.ui.planner.RtsTreeLayout.PositionedNode;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 只负责展示订单的规划结果。点选后交给队列重新扣库存，不在界面里另算一套用量。 */
final class RecipeTreeCanvas {
    private boolean sideSummary, preview, shelfVisible, stepsVisible;
    private Consumer<ItemKey> focusMaterial;
    void onFocusMaterial(Consumer<ItemKey> action) { focusMaterial = action; }
    private Consumer<RecipeTreeNode> cycle;
    private Consumer<RecipeTreeNode> subtree;
    private Consumer<ItemKey> openMachine;
    private RtsTreeLayout.Viewport.State restore;

    void onMachine(Consumer<ItemKey> action) { openMachine = action; }
    RtsTreeLayout.Viewport.State viewport() { return view.state(); }
    void restore(RtsTreeLayout.Viewport.State state) { restore = state; }
    void onSubtree(Consumer<RecipeTreeNode> action) { subtree = action; }
    void options(boolean stepsVisible, Consumer<RecipeTreeNode> cycle) {
        preview = false;
        sideSummary = false;
        this.stepsVisible = stepsVisible;
        this.cycle = cycle;
    }

    private RecipeStep focusRecipe;
    private ItemKey pendingFocus;

    void focus(ItemKey key) {
        if (tree == null || key == null) return;
        var node = tree.find(key, focusRecipe);
        if (node == null) node = tree.find(key, null);
        focusRecipe = null;
        pendingFocus = null;
        if (node == null) return;
        jumped = node;
        center(node);
    }

    private final RtsTreeLayout.Viewport view = new RtsTreeLayout.Viewport();
    private final LiquidWidgets ui;
    private final Function<ItemKey, ItemStack> icons;
    private RtsTreeLayout.TreeVolume tree;
    private RecipeTreeSummary summary;
    private RecipeShelf shelf;
    private int slot;
    private ProductionTimeline timing;
    private boolean running;
    private final Map<Object, Optional<ItemStack>> stationIcons = new IdentityHashMap<>();
    private final Map<ItemKey, String> names = new HashMap<>();
    private final Map<String, List<Integer>> steps = new HashMap<>();
    private QueueEntry entry;
    private long patternRevision = -1;
    private final Map<RecipeTreeNode, Boolean> matchedPatterns = new java.util.IdentityHashMap<>();
    private Map<String, String> displayedPins = Map.of();
    private ProductionPlan plan;
    private Set<String> folded = Set.of();
    private boolean filtered, visible, dragging, moved;
    private int x, y, w, h, dragX, dragY;
    private String focusPath;
    private ItemKey focusItem;
    private LiquidWidgets.TextInput search;
    private int matchIndex = -1;
    private final ArrayDeque<PositionedNode> jumpHistory = new ArrayDeque<>();
    private final Map<ItemKey, Integer> occurrences = new HashMap<>();
    private PositionedNode jumped;

    RecipeTreeCanvas(LiquidWidgets ui, Function<ItemKey, ItemStack> icons) {
        this.ui = ui;
        this.icons = icons;
    }

    private final WheelHint zoomHint = new WheelHint();
    void beginFrame() { visible = false; focusMaterial = null; }
    void release() { dragging = false; }

    QueueEntry orderFor(ItemKey key) {
        return visible && entry != null && key != null
                && (entry.target.equals(key) || occurrences.containsKey(key)) ? entry : null;
    }

    boolean drag(int mx, int my) {
        if (!visible || !dragging) return false;
        view.pan(mx - dragX, my - dragY);
        dragX = mx;
        dragY = my;
        moved = true;
        return true;
    }

    boolean wheel(int mx, int my, int wheel) {
        if (!visible) return false;
        if (shelfVisible && shelf.wheel(mx, my, wheel)) return true;
        if (!inside(mx, my)) return false;
        focusPath = null;
        pendingFocus = null;
        view.zoomAt(mx - x, my - y, wheel > 0 ? 1.2 : 1 / 1.2);
        moved = true;
        return true;
    }

    private boolean inside(int mx, int my) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    long zoomPercent() { return Math.round(view.scale() * 100); }

    void fit() {
        if (tree == null) return;
        view.fit(tree, w, h);
        int top = preview ? 12 : Math.max(12, h / 6);
        if (view.screenY(0) > top) view.pan(0, top - view.screenY(0));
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
                if (key != null && (name(key).toLowerCase(Locale.ROOT).contains(query)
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
        int cellSize = UiDensity.current().station;
        // 后台重算会临时隐藏工时栏、改变画布高度，也可能换一份同订单快照。
        // 这些只要求重排。用户滚轮选过的比例和拖动位置只随真正的订单切换重置。
        boolean switched = entry != row && (entry == null || row == null || !entry.entryId.equals(row.entryId));
        boolean reset = switched || filtered != missingOnly || slot != cellSize;
        slot = cellSize;
        long revision = ProductionQueue.get().manualPinsRevision();
        boolean changed = plan != displayed || revision != patternRevision;
        if (changed || switched) matchedPatterns.clear();
        patternRevision = revision;
        if (!reset && !changed && entry == row && w == width && h == height && folded.equals(collapsed)) return;
        if (reset) {
            release();
            moved = false;
            focusPath = null;
        }
        if (switched) {
            if (search != null) search.value = "";
            focusRecipe = null;
            pendingFocus = null;
        }
        matchIndex = -1;
        entry = row;
        displayedPins = row == null ? Map.of() : ProductionQueue.get().getEffectivePinnedRecipes(row);
        w = width;
        h = height;
        filtered = missingOnly;
        folded = Set.copyOf(collapsed);
        if (changed) {
            summary = RecipeTreeSummary.from(displayed);
            shelf = new RecipeShelf(summary);
            stationIcons.clear();
            names.clear();
            steps.clear();
            for (int i = 0; i < displayed.stages.size(); i++) {
                var stage = displayed.stages.get(i);
                steps.computeIfAbsent(stage.recipe.recipeId, ignored -> new ArrayList<>()).add(i);
            }
        }
        plan = displayed;
        tree = RtsTreeLayout.layout(plan.rootTree, folded, filtered, slot);
        jumped = null;
        jumpHistory.clear();
        occurrences.clear();
        for (PositionedNode n : tree.nodes) {
            if (n.data.item == null) continue;
            occurrences.merge(n.data.item, 1, Integer::sum);
        }
        if (!preview && search != null && !search.value.trim().isEmpty()) {
            // 刷新库存或折叠分支时重新核对匹配标记，保留玩家当前的视角。
            findNext(false);
        }
        if (!moved) {
            fit();
            // Keep every branch in the inline preview, even when its column is at minimum width.
            if (!preview && view.scale() < 0.70 && !tree.nodes.isEmpty()) view.showRoot(w);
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
        stepsVisible = false;
        sideSummary = process == null;
        cycle = null;
        draw(mc, row, displayed, collapsed, false, x, y, w, h, mx, my, checking, pick, process);
    }

    static boolean hasTimingBar(ProductionPlan plan, int height) {
        return height >= 118 && !plan.stages.isEmpty();
    }

    void draw(Minecraft mc, QueueEntry row, ProductionPlan displayed, Set<String> collapsed, boolean missingOnly,
              int left, int top, int width, int height, int mx, int my, boolean checking,
              Consumer<RecipeTreeNode> choose, Consumer<RecipeTreeNode> chooseProcess) {
        visible = true;
        int margin = preview ? 0 : 4;
        int toolbar = preview || height < 70 ? 0 : 34;
        int timingBar = !preview && hasTimingBar(displayed, height) ? 24 : 0;
        int footer = !sideSummary && height >= toolbar + timingBar + (preview ? 242 : 146)
                ? UiDensity.current().station + 47 : 0;
        x = left + margin;
        y = top + toolbar + timingBar;
        update(row, displayed, collapsed, missingOnly, Math.max(1, width - 2 * margin),
                Math.max(1, top + height - y - margin - footer));
        if (restore != null) {
            view.restore(restore);
            moved = true;
            restore = null;
        }
        if (pendingFocus != null) focus(pendingFocus);
        RtsTheme.Palette pal = CommanderSkin.palette();
        timing = checking || displayed.stages.isEmpty() ? null : OrderTiming.timeline(displayed);
        running = timing != null && OrderTiming.live(displayed);
        if (toolbar > 0) drawToolbar(top, mx, my, pal, collapsed);
        if (timingBar > 0) {
            if (checking) CommanderWidgets.text(zhEn("正在更新工时…", "Updating timing…"), x, y - timingBar, w, timingBar, 11, pal.muted);
            else drawTiming(y - timingBar, mx, my, pal, collapsed);
        }
        CommanderSkin.surface(pal, x, y, w, h, false);
        shelfVisible = footer > 0;
        ui.addHit(x, y, w, h, () -> {
            dragging = true;
            dragX = mx;
            dragY = my;
        });
        LiquidGlassRenderer.pushClip(mc, x, y, w, h);
        try {
            PositionedNode hovered = inside(mx, my) ? hoveredNode(mx, my) : null;
            PositionedNode selected = jumped != null ? jumped : matchIndex < 0 ? null : tree.nodes.get(matchIndex);
            PositionedNode active = hovered != null ? hovered : selected;
            for (PositionedNode n : tree.nodes) {
                if (n.parent != null && !RtsTreeLayout.directLink(n, active)) drawLink(n, pal, false);
            }
            for (PositionedNode n : tree.nodes) if (RtsTreeLayout.directLink(n, active)) drawLink(n, pal, true);
            for (PositionedNode n : tree.nodes) {
                int nx = x + view.screenX(n.x), ny = y + view.screenY(n.y);
                if (view.screenX(n.x + n.width + 6) <= 0 || view.screenX(n.visualLeft() - 6) >= w
                        || view.screenY(n.visualBottom()) <= 0 || ny >= y + h || n.data.item == null) continue;
                drawNode(n, nx, ny, pal, mx, my, collapsed, choose, chooseProcess,
                        n == hovered, n == selected, active != null && (n == active || n.parent == active || active.parent == n));
            }
        } finally {
            LiquidGlassRenderer.popClip();
        }
        zoomHint.draw(inside(mx,my) && !ui.isPopupOpen() && !dragging, x,y,w,h,pal,zhEn("滚轮缩放", "Scroll to zoom"));
        if (shelfVisible) drawSummary(new CommanderBounds(x, y + h + 4, w, footer - 4), pal, mx, my, collapsed);
    }

    private void drawTiming(int top, int mx, int my, RtsTheme.Palette pal, Set<String> collapsed) {
        if (timing == null) return;
        String eta = OrderTiming.estimate(timing, running);
        int width = Math.min(w, (int) Math.ceil(RtsTrueTypeFont.bold(12).width(eta)) + 31);
        RtsIcons.draw(RtsIcons.Icon.CLOCK, x + 11, top + 10, 14, pal.trmAccentText());
        strong(eta, x + 22, top, width - 23, 20, 12, pal.trmAccentText());
        int index = timing.bottleneck();
        int end = x + w;
        if (running && !stepsVisible) {
            String progress = OrderTiming.progress(timing);
            int labelWidth = (int) Math.ceil(RtsTrueTypeFont.bold(11).width(progress)) + 6;
            if (w - width - labelWidth >= (index < 0 ? 8 : 175)) {
                end -= labelWidth + 6;
                strong(progress, end + 6, top, labelWidth, 20, 11, pal.muted);
            }
        }
        if (running) {
            CommanderSkin.progressBar(pal, x, top + 19, w, 3, timing.workPercent() / 100d, pal.accent, true);
        }
        int room = end - x - width;
        if (index >= 0 && room > 8) {
            var stage = plan.stages.get(index);
            var output = stage.recipe.primaryOutput;
            String detail = OrderTiming.bottleneck(plan, timing);
            if (RtsTrueTypeFont.bold(11.5f).width(detail) > room - 8) {
                detail = zhEn("瓶颈 ", "Slowest ") + OrderTiming.duration(timing.step(index).remaining()) + " · " + name(output);
            }
            strong(detail, x + width, top, room - 4, 20, 11.5f, pal.trmWarn());
            ui.addHit(x + width, top, room, 20, () -> locate(output, stage.recipe, collapsed));
        }
        if (mx >= x && mx < x + w && my >= top && my < top + 21) {
            String hint = index >= 0 && mx >= x + width && mx < end
                    ? zhEn("点击定位瓶颈工序", "Click to locate the bottleneck") : "";
            String detail = OrderTiming.summary(plan, timing, running);
            int split = detail.indexOf('\n');
            ui.deferTooltip(split == -1 ? detail : detail.substring(0, split),
                    (split == -1 ? "" : detail.substring(split + 1)) + (hint.isEmpty() ? "" : "\n" + hint), mx, my);
        }
    }

    private void drawToolbar(int top, int mx, int my, RtsTheme.Palette pal, Set<String> collapsed) {
        int controls = x + w - 134;
        ui.icon(controls, top + 3, 26, RtsIcons.Icon.MINUS, "text", zhEn("缩小 · 滚轮向下", "Zoom out · Scroll down"),
                mx, my, () -> wheel(x + w / 2, y + h / 2, -1));
        CommanderWidgets.center(zoomPercent() + "%", controls + 26, top + 3, 44, 26, 11.5f, pal.ink);
        ui.icon(controls + 70, top + 3, 26, RtsIcons.Icon.PLUS, "text", zhEn("放大 · 滚轮向上", "Zoom in · Scroll up"),
                mx, my, () -> wheel(x + w / 2, y + h / 2, 1));
        ui.icon(controls + 104, top + 3, 26, RtsIcons.Icon.FIT, "text", zhEn("显示全图", "Fit to view"), mx, my, this::fit);
        int statusRight = controls - 6;
        if (w >= 310) {
            statusRight -= 56;
            ui.icon(statusRight, top + 3, 26, RtsIcons.Icon.COLLAPSE, "text", zhEn("收起一层", "Fold one level"),
                    mx, my, () -> step(collapsed, false));
            ui.icon(statusRight + 27, top + 3, 26, RtsIcons.Icon.EXPAND, "text", zhEn("展开一层", "Unfold one level"),
                    mx, my, () -> step(collapsed, true));
        }
        if (!jumpHistory.isEmpty() && statusRight - x >= 114) {
            statusRight -= 28;
            ui.icon(statusRight, top + 3, 26, RtsIcons.Icon.CHEVRON_LEFT, "text",
                    zhEn("返回上一个位置", "Back to previous branch"), mx, my, () -> {
                        jumped = jumpHistory.pop();
                        center(jumped);
                    });
        }
        if (statusRight - x >= 228) {
            if (search == null) {
                search = ui.registerInput("tree_find", "", zhEn("查找物品或机器", "Item or machine"), 64);
                search.onChange = () -> { matchIndex = -1; findNext(); };
                search.onEnter = this::findNext;
            }
            int searchW = Math.min(168, (statusRight - x) / 2);
            statusRight -= searchW + 4;
            ui.drawTextInputWithIcon(search, statusRight, top + 3, searchW, 26, RtsIcons.Icon.SEARCH);
            if (matchIndex < 0 && !search.value.trim().isEmpty()) {
                LiquidGlassRenderer.drawRoundedOutline(statusRight, top + 3, searchW, 26, 2, 1, pal.trmWarn());
            }
            if (mx >= statusRight && mx < statusRight + searchW && my >= top + 3 && my < top + 29) {
                boolean noMatch = matchIndex < 0 && !search.value.trim().isEmpty();
                ui.deferTooltip(noMatch ? zhEn("已展开的分支中未找到", "No match in expanded branches")
                                : zhEn("查找已展开的物品或机器", "Find items or machines in expanded branches"),
                        zhEn("Enter 定位下一个", "Enter for next match"), mx, my);
            }
        }

        String status;
        int color;
        if (plan.success) {
            status = running ? zhEn("正在合成 ", "Crafting ") + timing.workPercent() + "%"
                    : zhEn("可以合成", "Ready to craft");
            color = pal.trmOk();
        } else if (ProductionQueue.get().requiresPatterns() && !entry.isKit() && plan.rootTree.recipe == null && !entry.hasRoutePin(entry.target)
                && ProductionQueue.get().patternFor(entry.target) == null) {
            status = zhEn("缺少样板，点 ＋ 选择做法", "Missing pattern. Click + to pick a method");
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
            status = ProductionQueue.get().requiresPatterns() ? zhEn("点 ＋ 选择做法", "Click + to pick a recipe")
                    : zhEn("暂无可用做法", "No usable recipe");
            color = pal.trmWarn();
        }
        var machine = openMachine == null ? null : RecipeStations.missing(plan);
        if (machine != null && statusRight - x >= 52) {
            statusRight -= 26;
            ui.icon(statusRight, top + 3, 26, RtsIcons.Icon.PLUS, "text", RecipeStations.hint(machine),
                    mx, my, () -> openMachine.accept(machine));
        }
        strong(status, x + 6, top + 3, statusRight - x - 12, 26, 11.5f, color);
        if (mx >= x && mx < statusRight && my >= top && my < top + 32) {
            ui.deferTooltip(status, plan.routeDiagnosticNote.isEmpty()
                    ? zhEn("点物品选做法，拖动画布平移，滚轮缩放", "Click an item to pick a recipe. Drag to pan, scroll to zoom.")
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
            case GT_MACHINE, ENDER_IO -> RtsIcons.Icon.MACHINE;
            case SMELTING -> RtsIcons.Icon.FURNACE;
            case CRAFTING_3X3 -> RtsIcons.Icon.CRAFT_TABLE;
            case WATER_FILL, CAULDRON_WASH -> RtsIcons.Icon.FLUID;
            default -> RtsIcons.Icon.CRAFTING;
        };
    }

    private void step(Set<String> collapsed, boolean expand) {
        if (tree.stepLayer(collapsed, expand)) moved = false;
    }

    private void drawLink(PositionedNode n, RtsTheme.Palette pal, boolean active) {
        int childX = x + view.screenX(n.centerX()), parentX = x + view.screenX(n.parent.centerX());
        int childY = y + view.screenY(n.y), parentY = y + view.screenY(n.parent.visualBottom());
        if (childY < y || parentY > y + h || Math.max(childX, parentX) < x || Math.min(childX, parentX) > x + w) return;
        int elbow = (childY + parentY) / 2;
        int color = active ? pal.accent : RtsTheme.blendColor(pal.trmWorkspaceBg(), pal.muted, .72f);
        double stroke = Math.max(1, (active ? 2.3 : 1.25) * view.scale());
        drawRoundedRect(parentX - stroke / 2, parentY, stroke, elbow - parentY + stroke / 2, 0, color);
        drawRoundedRect(Math.min(parentX, childX) - stroke / 2, elbow - stroke / 2,
                Math.abs(childX - parentX) + stroke, stroke, 0, color);
        drawRoundedRect(childX - stroke / 2, elbow, stroke, childY - elbow, 0, color);
    }

    static void arrow(double cx, double cy, double scale, int color) {
        RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, cx, cy, Math.max(6, 12 * scale), color);
    }

    // Use the same rounded pixels for painting, tooltips and clicks, including at fit-to-view scales.
    private CommanderBounds processBounds(PositionedNode node) {
        if (!node.hasProcess()) return null;
        int left = x + view.screenX(node.visualLeft());
        int side = x + view.screenX(node.processX() + node.processRadius()) - left;
        return side < 6 ? null : new CommanderBounds(left, y + view.screenY(node.y), side, side);
    }

    private PositionedNode hoveredNode(int mx, int my) {
        for (var node : tree.nodes) {
            if (node.data.item == null || my < y + view.screenY(node.y) || my >= y + view.screenY(node.bottomY())) continue;
            if (mx >= x + view.screenX(node.x) && mx < x + view.screenX(node.x + node.width)) return node;
            var process = processBounds(node);
            if (process != null && process.contains(mx, my)) return node;
        }
        return null;
    }

    private void drawNode(PositionedNode n, int nx, int ny, RtsTheme.Palette pal, int mx, int my,
                          Set<String> collapsed, Consumer<RecipeTreeNode> choose, Consumer<RecipeTreeNode> chooseProcess,
                          boolean hover, boolean selected, boolean route) {
        RecipeTreeNode data = n.data;
        boolean select = !data.isKitRoot() && data.recipe == null && data.missing;
        var process = processBounds(n);
        boolean processHover = hover && process != null && process.contains(mx, my);
        if (hover && !processHover) {
            ItemKey target = data == plan.rootTree ? entry.target : data.item;
            ItemKey parent = n.parent == null ? null : n.parent.data == plan.rootTree ? entry.target : n.parent.data.item;
            ui.hoverItem(target, icons.apply(target), parent);
        }
        double s = view.scale();
        int nw = x + view.screenX(n.x + n.width) - nx, nh = y + view.screenY(n.bottomY()) - ny;
        int cx = x + view.screenX(n.centerX());
        boolean repeated = occurrences.get(data.item) > 1;
        boolean stockOnly = ProductionQueue.stockOnly(displayedPins, data.item);
        ItemKey key = data == plan.rootTree ? entry.target : data.item;
        boolean pattern = !data.isKitRoot() && !stockOnly && matchedPatterns.computeIfAbsent(data, node -> {
            var queue = ProductionQueue.get();
            if (node.recipe == null) return !entry.hasRoutePin(key) && queue.patternFor(key) != null;
            return OrderShortcuts.pattern(queue, key, node, ProductionQueue.lookupPinnedValue(displayedPins, key), null).saved();
        });
        boolean pinned = !data.isKitRoot() && !stockOnly && !pattern && entry.hasRoutePin(key);
        boolean missing = data.isStationMissing() || select;
        int status = missing ? pal.trmDanger() : data.missing ? pal.trmWarn() : pal.ink;
        boolean focus = selected || hover;
        if (nw < 6 || nh < 6) {
            rect(nx, ny, Math.max(1, nw), Math.max(1, nh), 0, missing ? status : focus ? pal.accent : pal.muted);
        } else {
            backpackSlot(pal, nx, ny, nw, nh, hover && !processHover, selected, route && !hover);
            if (missing || data.missing && n.collapsed)
                LiquidGlassRenderer.drawRoundedOutline(nx, ny, nw, nh, 2, (float) Math.max(1, 1.6 * s), status);
            if (nh >= 10) {
                int inset = Math.max(2, (int) Math.round(4 * s));
                icon(data.isKitRoot() ? entry.target : data.item, nx + inset, ny + inset, Math.min(nw, nh) - 2 * inset, pal);
            }
            if (nh >= 20) {
                int amountHeight = y + view.screenY(n.bottomY() + RtsTreeLayout.LABEL_H) - ny - nh;
                String needed = TerminalCatalog.badge(data.item, data.requiredCount, slot);
                int stock = data.fromStockCount + data.fromEarlierStages;
                String value = n.parent != null && (data.recipe == null || stock > 0)
                        ? TerminalCatalog.compact(stock) + "/" + needed : needed;
                int room = nw + Math.max(0, (int) (RtsTreeLayout.H_GAP * s) - 2);
                quantity(value, needed, cx, ny + nh, room, amountHeight, status);
                if (stockOnly || pinned || pattern || repeated) {
                    var badge = stockOnly ? RtsIcons.Icon.STORAGE : pinned ? RtsIcons.Icon.PIN
                            : pattern ? RtsIcons.Icon.PATTERN : RtsIcons.Icon.LINES;
                    int mark = Math.max(8, Math.min(14, (int) (11 * s)));
                    corner(pal, badge, nx + nw, ny + mark / 2, mark, pinned ? pal.accent : pal.muted);
                }
            }
        }
        Runnable pick = () -> {
            if (data.isKitRoot()) return;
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
        if (process != null) drawProcess(n, process, route, processHover, pal);
        if (hover && data.isKitRoot()) ui.deferTooltip(data.item.displayName,
                QueuePanel.kitDetail(entry.kitTargets(), entry.getCount()), mx, my);
        else if (hover) inspect(data, pinned, pattern, repeated, processHover,
                chooseProcess != null, mx, my);
        var open = subtree;
        Runnable middle = n.parent == null || open == null ? null : () -> open.accept(data);
        ui.addShapedHit(nx, ny, nw, nh, pick, n.expandable ? toggle : pick, middle, this::inside);
        if (process != null) {
            Runnable processPick = chooseProcess == null ? pick : () -> {
                focusPath = n.path;
                focusItem = data.item;
                if (cycle != null && net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) cycle.accept(data);
                else chooseProcess.accept(data);
            };
            ui.addShapedHit(process.x(), process.y(), process.w(), process.h(), processPick,
                    n.expandable ? toggle : processPick, middle, this::inside);
            if (data.isStationMissing()) machineButton(data.recipe, process.x(), process.y(), process.w(), mx, my, pal, true);
        }
        if (!n.hasToggle() || s < .38) return;
        int radius = Math.min(13, Math.max(3, (int) Math.round(s * RtsTreeLayout.FOLD_RADIUS)));
        int by = y + view.screenY(n.toggleY());
        boolean over = inside(mx, my) && Math.abs(mx - cx) <= radius && Math.abs(my - by) <= radius;
        CommanderSkin.tile(pal, cx - radius, by - radius, radius * 2, radius * 2, over, select || n.collapsed);
        RtsIcons.draw(select || n.collapsed ? RtsIcons.Icon.PLUS : RtsIcons.Icon.MINUS, cx, by, radius * 1.6,
                over || select || n.collapsed ? pal.trmAccentText() : pal.muted);
        if (over) {
            String hint = select ? zhEn("选择做法", "Choose recipe") : n.collapsed
                    ? zhEn("展开材料", "Expand ingredients") : zhEn("收起材料", "Collapse ingredients");
            ui.deferTooltip(hint + " · " + name(data.item), mx, my);
        }
        ui.addShapedHit(cx - radius, by - radius, radius * 2 + 1, radius * 2 + 1,
                select ? pick : toggle, null, middle, this::inside);
    }

    private static void corner(RtsTheme.Palette pal, RtsIcons.Icon icon, int cx, int cy, int side, int color) {
        CommanderSkin.badge(pal, cx - side / 2d, cy - side / 2d, side, side, pal.trmSurface());
        RtsIcons.draw(icon, cx, cy, side - 1, color);
    }

    private static void quantity(String value, String compact, int cx, int y, int room, int height, int color) {
        if (height < 9 || room < 10) return;
        var font = RtsTrueTypeFont.bold(height >= 15 ? 11 : 9);
        if (font.width(value) > room) font = RtsTrueTypeFont.bold(9);
        if (font.width(value) > room) value = compact;
        if (font.width(value) <= room)
            font.drawCentered(value, cx, y + (height - font.height()) / 2, color);
    }

    private void machineButton(RecipeStep recipe, int left, int top, int size, int mx, int my,
                               RtsTheme.Palette pal, boolean clipped) {
        if (openMachine == null || size < 12) return;
        var item = RecipeStations.craft(recipe);
        if (item == null) return;
        int side = Math.min(17, Math.max(10, size / 2));
        int bx = left + size - side, by = top;
        boolean over = (!clipped || inside(mx, my)) && mx >= bx && mx < bx + side && my >= by && my < by + side;
        rect(bx, by, side, side, 3, over ? pal.trmOk() : pal.accent);
        RtsIcons.draw(RtsIcons.Icon.PLUS, bx + side / 2d, by + side / 2d, side - 1, pal.onAccent());
        if (over) ui.deferTooltip(RecipeStations.hint(item), mx, my);
        var open = openMachine;
        ui.addShapedHit(bx, by, side, side, () -> open.accept(item), null, null,
                (px, py) -> !clipped || inside(px, py));    }

    private void drawProcess(PositionedNode n, CommanderBounds process, boolean route, boolean hover, RtsTheme.Palette pal) {
        int left = process.x(), top = process.y(), side = process.w();
        var data = n.data;
        var indices = steps.getOrDefault(data.recipe.recipeId, List.of());
        boolean slow = timing != null && indices.contains(timing.bottleneck());
        station(data, data.recipe, data.station, left, top, side, hover, route || slow, data.isStationMissing(), pal);
        if (side < 12 || timing == null || indices.isEmpty()) return;
        // Split batches can have very different durations. Use the same work weighting as the order.
        int completed = 0;
        boolean active = false;
        double work = 0, total = 0;
        for (int index : indices) {
            var step = timing.step(index);
            if (step.state() == ProductionTimeline.State.DONE) completed++;
            if (step.state() == ProductionTimeline.State.ACTIVE) active = true;
            total += step.duration();
            work += step.duration() * (step.percent() / 100d);
        }
        int center = left + side / 2;
        boolean done = completed == indices.size();
        if (slow || running) {
            var icon = done ? RtsIcons.Icon.CHECK : active ? RtsIcons.Icon.PLAY : RtsIcons.Icon.CLOCK;
            int color = slow ? pal.trmWarn() : active ? pal.accent : done ? pal.trmOk() : pal.muted;
            int size = Math.min(14, Math.max(9, side / 2));
            corner(pal, icon, center, top + side + size / 2 + 1, size, color);
        }
        if (!done && (active || completed > 0)) CommanderSkin.progressBar(pal, left, top + side - 3, side, 3,
                work / Math.max(1, total), pal.accent, active);
    }

    private void station(Object owner, RecipeStep recipe, WorldStation station,
                         int left, int top, int side, boolean hover, boolean selected, boolean missing, RtsTheme.Palette pal) {
        CommanderSkin.deviceTile(pal, left, top, side, side, hover, selected, missing, 0);
        if (side < 8) return;
        var stack = stationIcons.computeIfAbsent(owner,
                ignored -> Optional.ofNullable(RecipeStations.icon(recipe, station))).orElse(null);
        if (hover) ui.hoverItem(null, stack);
        int art = Math.max(6, side - 4);
        if (stack != null) CraftTerminal.drawStack(stack, left + (side - art) / 2, top + (side - art) / 2, art);
        else RtsIcons.draw(processIcon(recipe.kind), left + side / 2d, top + side / 2d, art - 2, pal.muted);
        if (missing) LiquidGlassRenderer.drawRoundedOutline(left, top, side, side, 2, 1.5f, pal.trmDanger());
    }

    /** Show one physical batch, independent of tree expansion, without touching queue pins. */
    private void preview(RecipeStep recipe, int x, int y, int width, RtsTheme.Palette pal) {
        int count = Math.min(5, recipe.inputs.size());
        String label = zhEn("单次用料", "Per operation");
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
                var key = input.preferredStock(plan.initialStockSnapshot, input.displayAlternative());
                if (key != null) drawItem(key, Math.max(1, input.count), x + i * pitch, y + 19, pitch - 1, pal);
            }
        }
        arrow(x + width - 41, y + 35, 1, pal.muted);
        drawItem(recipe.primaryOutput, recipe.primaryOutputCount, x + width - 34, y + 19, 33, pal);
    }

    private void inspect(RecipeTreeNode data, boolean pinned, boolean pattern, boolean repeated,
                         boolean process, boolean editable, int mx, int my) {
        process &= data.recipe != null;
        String title;
        List<String> lines = new ArrayList<>();
        if (process) {
            title = machineName(data) + " · " + data.batches
                    + zhEn(" 次", data.batches == 1 ? " operation" : " operations");
            if (timing != null && running) appendTiming(lines, steps.getOrDefault(data.recipe.recipeId, List.of()));
            lines.addAll(processDetails(data, data.isStationMissing() ? stationHint(data.recipe) : ""));
            if (!data.recipe.extraOutputs.isEmpty()) {
                var outputs = data.recipe.extraOutputs;
                var first = outputs.get(0);
                lines.add(zhEn("单次副产物 ", "Byproduct/operation ") + label(first.item, first.count)
                        + (outputs.size() > 1 ? " +" + (outputs.size() - 1) : ""));
            }
        } else {
            title = label(data.item, data.requiredCount);
            int total = RecipeStock.count(plan.initialStockSnapshot, data.item);
            lines.add(stockLine(data, total, running));
            if (data.missing && data.recipe == null && !data.hasUnverifiedBranch && !data.statusNote.isBlank())
                lines.add(data.statusNote);
        }
        String shortcuts = shortcuts(process, editable && !running, !data.children.isEmpty(), repeated, cycle != null);
        if (subtree != null && plan != null && data != plan.rootTree)
            shortcuts += (shortcuts.isEmpty() ? "" : " · ") + zhEn("中键看子树", "Middle-click for subtree");
        if (!shortcuts.isEmpty()) lines.add(shortcuts);
        String suffix = !process && !ProductionQueue.useStock(displayedPins, data.item) ? zhEn(" · 全部制作", " · Make full amount")
                : !process && ProductionQueue.stockOnly(displayedPins, data.item) ? zhEn(" · 使用库存", " · Stock only")
                : pinned ? zhEn(" · 本次选择", " · Chosen") : pattern ? zhEn(" · 样板", " · Pattern") : "";
        ui.recipeTooltip(title + suffix, String.join("\n", lines), mx, my, data.recipe == null ? null
                : (x, y, width, pal) -> preview(data.recipe.physical(), x, y, width, pal));
    }

    static String stockLine(RecipeTreeNode data, int stock, boolean running) {
        String unit = TerminalCatalog.fluid(data.item) ? " L" : "";
        String line = (running ? zhEn("开工前库存 ", "Stock at start ") : zhEn("库存 ", "Stock ")) + stock + unit;
        if (data.fromStockCount > 0) line += zhEn(" · 本步取用 ", " · Used here ") + data.fromStockCount + unit;
        if (data.fromEarlierStages > 0) line += zhEn(" · 前序提供 ", " · Prior steps ") + data.fromEarlierStages + unit;
        return line;
    }

    static List<String> processDetails(RecipeTreeNode data, String diagnostic) {
        if (data.isStationMissing()) return List.of(diagnostic);
        List<String> lines = new ArrayList<>();
        if (data.station != null) lines.add(data.station.displayName + " · " + data.station.pos);
        var r = data.recipe;
        var req = new java.util.StringJoiner(" · ");
        if (r.minTier > 0) req.add(r.minTier < RtsTheme.GT_TIER_NAMES.length
                ? RtsTheme.GT_TIER_NAMES[r.minTier] : "T" + r.minTier);
        if (r.requiredCircuit >= 0) req.add(zhEn("电路 ", "Circuit ") + r.requiredCircuit);
        if (r.requiredHeat > 0) req.add(r.requiredHeat + " K");
        if (r.requiresCleanroom) req.add(zhEn("无尘室", "Cleanroom"));
        if (req.length() > 0) lines.add(req.toString());
        return lines;
    }

    static String shortcuts(boolean process, boolean editable, boolean children, boolean repeated, boolean cycle) {
        var keys = new java.util.StringJoiner(" · ");
        if (process) {
            if (editable) keys.add(zhEn("左键切做法", "Click to change recipe"));
            if (cycle) keys.add(zhEn("Shift+左键换下一种", "Shift-click to cycle"));
        } else {
            if (editable) keys.add(zhEn("左键选做法", "Click to choose recipe"));
            if (children) keys.add(zhEn("右键展开/收起", "Right-click to fold/unfold"));
            if (repeated) keys.add(zhEn("Shift+左键找下一个", "Shift-click for next"));
            keys.add(zhEn("R 查配方 / U 查用途", "R recipes / U uses"));
        }
        return keys.toString();
    }

    private void appendTiming(List<String> lines, List<Integer> indices) {
        if (indices.isEmpty()) return;
        if (indices.size() > 1) lines.add(zhEn("同一做法的各道工序", "Steps using this recipe"));
        if (indices.size() > 3) {
            indices = new ArrayList<>(indices);
            indices.sort(java.util.Comparator.comparingInt(i -> i == timing.bottleneck() ? 0
                    : switch (timing.step(i).state()) { case ACTIVE -> 1; case PENDING -> 2; case DONE -> 3; }));
        }
        for (int i = 0; i < Math.min(3, indices.size()); i++) {
            int index = indices.get(i);
            var step = timing.step(index);
            lines.add("#" + (index + 1) + " · " + OrderTiming.status(step) + " · " + OrderTiming.times(step)
                    + (index == timing.bottleneck() ? zhEn(" · 瓶颈", " · Bottleneck") : ""));
            if (indices.size() != 1) continue;
            if (step.state() == ProductionTimeline.State.ACTIVE) {
                var stage = plan.stages.get(index);
                lines.add(zhEn("已收货 ", "Received ") + step.received() + " / "
                        + OrderMaterials.amount(stage.recipe.primaryOutput, stage.expectedOutputCount)
                        + zhEn(" · 剩余约 ", " · Left ~") + OrderTiming.duration(step.remaining()));
            } else if (step.state() == ProductionTimeline.State.PENDING && timing.waitsFor(index) >= 0) {
                int wait = timing.waitsFor(index);
                lines.add(zhEn("等待 #", "Waiting for #") + (wait + 1) + " · " + name(plan.stages.get(wait).recipe.primaryOutput)
                        + zhEn(" · 约 ", " · ~") + OrderTiming.duration(timing.startInTicks(index)));
            }
        }
        if (indices.size() > 3) lines.add(zhEn("另有 ", "Also ") + (indices.size() - 3) + zhEn(" 道工序", " more steps"));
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


    private String name(ItemKey key) {
        if (key == null) return RecipeLabels.name(null);
        if (!RecipeLabels.needsName(key)) return key.displayName;
        return names.computeIfAbsent(key, item -> RecipeLabels.name(item, icons.apply(item)));
    }

    private String label(ItemKey key, int count) {
        return name(key) + (TerminalCatalog.fluid(key) ? " " + count + " L" : " ×" + count);
    }

    private void locate(ItemKey key, RecipeStep recipe, Set<String> collapsed) {
        focusRecipe = recipe;
        if (tree.find(key, recipe) != null) {
            focus(key);
        } else if (!filtered && tree.reveal(key, recipe, collapsed)) {
            pendingFocus = key;
        } else if (focusMaterial != null) {
            focusMaterial.accept(key);
        } else focus(key);
    }

    private void drawItem(ItemKey key, int count, int nx, int ny, int size, RtsTheme.Palette pal) {
        int side = Math.max(8, size - 12);
        backpackSlot(pal, nx + (size - side) / 2, ny, side, side, false, false, false);
        icon(key, nx + (size - side) / 2 + 1, ny + 1, side - 2, pal);
        String amount = TerminalCatalog.badge(key, count, slot);
        quantity(amount, amount, nx + size / 2, ny + side, size - 1, 12, pal.ink);
    }

    private void icon(ItemKey key, int nx, int ny, int size, RtsTheme.Palette pal) {
        ItemStack stack = icons.apply(key);
        if (stack == null) {
            RtsIcons.draw(TerminalCatalog.fluid(key) ? RtsIcons.Icon.FLUID : RtsIcons.Icon.CUBE_3D,
                    nx + size / 2d, ny + size / 2d, size - 1, pal.muted);
            return;
        }
        CraftTerminal.drawStack(stack, nx, ny, size);
    }

    private void drawSummary(CommanderBounds area, RtsTheme.Palette pal, int mx, int my, Set<String> collapsed) {
        int pitch = slot + 4;
        shelf.layout(area, pitch);
        divider(pal, area.x(), area.y(), area.w(), true);
        for (var group : shelf.groups) {
            var box = group.bounds();
            int length = group.cells.size();
            int visible = group.visible();
            var title = box.top(22);
            String label = group.kind.label();
            if (group.scrollable()) {
                if (box.w() >= 86) {
                    ui.icon(box.x(), box.y() + 2, 19, RtsIcons.Icon.CHEVRON_LEFT, "text",
                            zhEn("上一页", "Previous page"), mx, my, () -> group.scroll(-visible));
                    ui.icon(box.right() - 19, box.y() + 2, 19, RtsIcons.Icon.CHEVRON_RIGHT, "text",
                            zhEn("下一页", "Next page"), mx, my, () -> group.scroll(visible));
                    title = title.inset(20, 0);
                } else {
                    ui.addHit(title.x(), title.y(), title.w(), title.h(),
                            () -> group.scroll(group.first() + visible == length ? -length : visible));
                }
                int track = box.w() - 4;
                int thumb = Math.min(track, Math.max(6, track * visible / length));
                int offset = (track - thumb) * group.first() / (length - visible);
                rect(box.x() + 2, box.bottom() - 3, track, 2, 0, pal.trmHairline());
                rect(box.x() + 2 + offset, box.bottom() - 3, thumb, 2, 0, pal.accent);
            }
            if (RtsTrueTypeFont.bold(11).width(label) > title.w()) {
                label = switch (group.kind) {
                    case STATIONS -> zhEn("设备", "Tools");
                    case PARTS -> zhEn("中间件", "Parts");
                    default -> label;
                };
            }
            CommanderWidgets.center(label, title.x(), title.y(), title.w(), title.h(), 11, pal.muted);
            if (title.contains(mx, my)) ui.deferTooltip(group.kind.label() + " · " + length,
                    group.scrollable() ? zhEn("滚动查看更多", "Scroll to see more") : "", mx, my);
            int step = Math.min(box.w(), pitch);
            int start = box.x() + (box.w() - visible * step) / 2;
            for (int i = 0; i < visible; i++) {
                int index = group.first() + i;
                var cell = group.cells.get(index);
                int cx = start + step * i + step / 2, top = box.y() + 22;
                int size = Math.min(slot, step - 2);
                if (size < 8) continue;
                int left = cx - size / 2;
                boolean over = mx >= left && mx < left + size && my >= top && my < top + size + 15;
                String count;
                int ink = pal.ink;
                var key = cell.item();
                if (cell.use() != null) {
                    var use = cell.use();
                    station(cell, use.recipe(), use.station(), left, top, size, over, false, use.missing(), pal);
                    count = use.missing() ? zhEn("缺设备", "Missing")
                            : use.station() == null ? zhEn("随身", "Hand") : "×" + use.count();
                    if (use.missing()) ink = pal.trmDanger();
                    if (over) {
                        String machine = use.station() == null ? TreeProcess.of(use.recipe()).name() : use.station().displayName;
                        String detail = count + " · " + use.batches() + zhEn(" 次", use.batches() == 1 ? " operation" : " operations");
                        ui.deferTooltip(machine, detail + "\n" + zhEn("点击定位工序", "Click to locate step"), mx, my);
                    }
                } else {
                    backpackSlot(pal, left, top, size, size, over, false, false);
                    int inset = Math.max(2, InventoryLayout.iconInset(size) + 2);
                    icon(key, left + inset, top + inset, size - inset * 2, pal);
                    count = TerminalCatalog.badge(key, cell.amount(), slot);
                    if (cell.missing() > 0) {
                        ink = pal.trmDanger();
                        LiquidGlassRenderer.drawRoundedOutline(left, top, size, size, 2, 1.5f, ink);
                    }
                    if (over) {
                        ui.hoverItem(key, icons.apply(key));
                        String more = cell.missing() > 0 ? zhEn("还缺 ", "Missing ") + OrderMaterials.amount(key, cell.missing()) + "\n" : "";
                        ui.deferTooltip(label(key, cell.amount()), more + zhEn("点击定位物品", "Click to locate item"), mx, my);
                    }
                }
                quantity(count, count, cx, top + size, step, 15, ink);
                int painted = group.first();
                ui.addHit(left, top, size, size + 15, () -> {
                    if (painted == group.first()) locate(key, cell.use() == null ? null : cell.use().recipe(), collapsed);
                });
                if (cell.use() != null && cell.use().missing())
                    machineButton(cell.use().recipe(), left, top, size, mx, my, pal, false);
            }
        }
    }
}
