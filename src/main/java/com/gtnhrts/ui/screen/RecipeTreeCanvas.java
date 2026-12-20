package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ProductionQueue.QueueEntry;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.recipe.StageMetrics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.planner.RecipeTreeSummary;
import com.gtnhrts.ui.planner.RtsTreeLayout;
import com.gtnhrts.ui.planner.RtsTreeLayout.PositionedNode;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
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

    private void fit() {
        view.fit(tree, w, h);
        moved = false;
    }

    private void center(PositionedNode n) {
        if (view.scale() < 0.85) view.zoomAt(0, 0, 1 / view.scale());
        view.pan(w / 2 - view.screenX(n.centerX()), (n.expandable ? h / 3 : h / 2) - view.screenY(n.y + n.height / 2));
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
                        || key.registryId.toLowerCase(Locale.ROOT).contains(query))) {
                    matchIndex = index;
                    if (moveView) center(n);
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
        tree = RtsTreeLayout.layout(plan.rootTree, folded, filtered);
        if (search != null && !search.value.trim().isEmpty()) {
            // 刷新库存或折叠分支时重新核对匹配标记，保留玩家当前的视角。
            findNext(false);
        }
        if (!moved) {
            fit();
            // 大树先保证根节点可读，仍可用“全图”查看整条产线。
            if (view.scale() < 0.65 && !tree.nodes.isEmpty()) center(tree.nodes.get(0));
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

    void draw(Minecraft mc, QueueEntry row, ProductionPlan displayed, Set<String> collapsed, boolean missingOnly,
              int left, int top, int width, int height, int mx, int my, boolean checking,
              Consumer<RecipeTreeNode> choose) {
        visible = true;
        x = left + 6;
        y = top + 36;
        int footer = height >= 190 ? 58 : 0;
        update(row, displayed, collapsed, missingOnly, width - 12, height - 42 - footer);
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        drawToolbar(top, mx, my, checking, pal);
        drawRoundedRect(x, y, w, h, 7, pal.trmWorkspaceBg());
        ui.addHit(x, y, w, h, () -> {
            dragging = true;
            dragX = mx;
            dragY = my;
        });
        LiquidGlassRenderer.pushClip(mc, x, y, w, h);
        try {
            for (PositionedNode n : tree.nodes) {
                if (n.parent != null) drawLink(n, pal);
            }
            for (PositionedNode n : tree.nodes) {
                int nx = x + view.screenX(n.x);
                int ny = y + view.screenY(n.y);
                int size = Math.max(2, (int) Math.round(n.width * view.scale()));
                if (nx + size <= x || nx >= x + w || ny + size * 1.5 <= y || ny >= y + h) continue;
                drawNode(mc, n, nx, ny, size, pal, mx, my, collapsed, choose);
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
                search = ui.registerInput("tree_find", "", zhEn("查找物品", "Find item"), 64);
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
                                : zhEn("查找已展开的物品", "Search expanded branches"),
                        zhEn("Enter 定位下一个", "Enter for next match"), mx, my);
            }
        }

        String status;
        int color;
        if (checking) {
            status = zhEn("正在核对…", "Checking…");
            color = pal.muted;
        } else if (plan.success) {
            status = zhEn("可以合成", "Ready to craft");
            color = pal.trmOk();
        } else if (entry.isManualTree() && plan.rootTree.recipe == null && !entry.hasRoutePin(entry.target)
                && ProductionQueue.get().patternFor(entry.target) == null) {
            status = zhEn("点 ＋ 选成品配方", "Click + to pick a recipe");
            color = pal.trmAccentText();
        } else if (!plan.routeStationShortfalls.isEmpty()) {
            status = plan.routeStationShortfalls;
            color = pal.trmDanger();
        } else if (!summary.missing.isEmpty()) {
            Map.Entry<ItemKey, Integer> gap = summary.missing.entrySet().iterator().next();
            status = summary.missing.size() == 1
                    ? zhEn("还缺 ", "Missing ") + label(gap.getKey(), gap.getValue())
                    : zhEn("还缺 " + summary.missing.size() + " 种材料", summary.missing.size() + " missing materials");
            color = pal.trmWarn();
        } else {
            status = entry.isManualTree() ? zhEn("点 ＋ 选择配方", "Click + to pick a recipe")
                    : zhEn("暂无可用配方", "No usable recipe");
            color = pal.trmWarn();
        }
        RtsTrueTypeFont title = RtsTrueTypeFont.bold(11.5f);
        title.draw(title.trim(status, statusRight - x - 16), x + 8, top + 10, color);
        if (mx >= x && mx < statusRight && my >= top && my < y) {
            ui.deferTooltip(status, plan.routeDiagnosticNote.isEmpty()
                    ? zhEn("点物品选配方，拖动画布平移，滚轮缩放", "Click an item to pick a recipe. Drag to pan, scroll to zoom.")
                    : plan.routeDiagnosticNote, mx, my);
        }
    }

    private void drawLink(PositionedNode n, RtsTheme.Palette pal) {
        int px = x + view.screenX(n.parent.centerX());
        int nx = x + view.screenX(n.centerX());
        int py = y + view.screenY(n.parent.bottomY());
        int ny = y + view.screenY(n.y);
        if (ny < y || py > y + h || Math.max(px, nx) < x || Math.min(px, nx) > x + w) return;
        int elbow = py + (ny - py) * 2 / 3;
        int color = RtsTheme.withAlpha(n.data.missing ? pal.trmWarn() : pal.muted, 0.55f);
        drawRoundedRect(px, py, 1.5, elbow - py + 1, 0, color);
        drawRoundedRect(Math.min(px, nx), elbow, Math.abs(nx - px) + 1, 1.5, 0, color);
        drawRoundedRect(nx, elbow, 1.5, ny - elbow, 0, color);
    }

    private void drawNode(Minecraft mc, PositionedNode n, int nx, int ny, int size, RtsTheme.Palette pal,
                          int mx, int my, Set<String> collapsed, Consumer<RecipeTreeNode> choose) {
        RecipeTreeNode data = n.data;
        if (data.item == null) return;
        boolean select = data.recipe == null && data.missing;
        boolean hover = inside(mx, my) && mx >= nx && mx < nx + size && my >= ny && my < ny + size;
        boolean locked = entry.hasRoutePin(data.item);
        boolean pattern = !locked && ProductionQueue.get().patternFor(data.item) != null;
        int color = data.isStationMissing() ? pal.trmDanger() : select ? pal.trmWarn()
                : data.recipe == null ? pal.trmOk() : locked ? pal.trmAccentText() : pal.muted;
        if (size < 10) {
            drawRoundedRect(nx, ny, size, size, 1, color);
            return;
        }
        if (matchIndex >= 0 && tree.nodes.get(matchIndex) == n) {
            LiquidGlassRenderer.drawRoundedOutline(nx - 4, ny - 4, size + 8, size + 8, 9, 2, pal.accent);
        }
        drawRoundedRect(nx, ny, size, size, 6, hover ? pal.accent : color);
        drawRoundedRect(nx + 1.5, ny + 1.5, size - 3, size - 3, 5, hover ? pal.trmSegThumb() : pal.trmSurface());
        drawItem(mc, data.item, data.requiredCount, nx, ny, size, pal);
        if (size >= 30 && data.recipe != null) {
            ItemKey machine = machineIcon(data);
            if (machine != null) {
                drawRoundedRect(nx - 3, ny - 3, 15, 15, 3, pal.trmGroupBg());
                icon(mc, machine, nx - 2, ny - 2, 13, pal);
            } else if (data.recipe.minTier > 0) {
                RtsTrueTypeFont.bold(10).drawShadow("T" + data.recipe.minTier, nx, ny, color);
            }
            if (locked || pattern) LiquidGlassRenderer.drawCircle(nx + size - 3, ny + 3, 3.5, locked ? pal.accent : pal.trmOk());
        }
        Runnable pick = () -> {
            focusPath = n.path;
            focusItem = data.item;
            choose.accept(data);
        };
        if (hover) {
            String detail = data.recipe == null ? data.statusNote : RtsI18n.machineName(data.recipe.machineId)
                    + " · " + data.batches + zhEn(" 批", " batches")
                    + (data.isStationMissing() ? " · " + stationHint(data.recipe) : "");
            if (data.fromStockCount > 0 && data.recipe != null) {
                detail += zhEn(" · 库存 ", " · Stock ") + data.fromStockCount;
            }
            ui.deferTooltip(label(data.item, data.requiredCount)
                    + (locked ? zhEn(" · 本单手选", " · Chosen") : pattern ? zhEn(" · 样板", " · Pattern") : ""), detail, mx, my);
        }
        hit(nx, ny, size, pick);
        if (!select && !n.expandable) return;
        int radius = Math.min(10, Math.max(4, (int) Math.round(view.scale() * 8)));
        int cx = x + view.screenX(n.centerX()), cy = y + view.screenY(n.bottomY() + 10);
        boolean overButton = inside(mx, my) && Math.abs(mx - cx) <= radius && Math.abs(my - cy) <= radius;
        LiquidGlassRenderer.drawCircle(cx, cy, radius, overButton ? pal.accentHover : select ? pal.accent : pal.muted);
        int half = Math.max(2, radius / 2);
        drawRoundedRect(cx - half, cy - 0.75, half * 2, 1.5, 0, pal.trmSurface());
        if (select || n.collapsed) drawRoundedRect(cx - 0.75, cy - half, 1.5, half * 2, 0, pal.trmSurface());
        if (overButton) {
            String hint = select ? zhEn("选择配方", "Choose recipe") : n.collapsed
                    ? zhEn("展开材料", "Expand ingredients") : zhEn("收起材料", "Collapse ingredients");
            ui.deferTooltip(hint + " · " + data.item.displayName, mx, my);
        }
        hit(cx - radius, cy - radius, radius * 2, select ? pick : () -> {
            if (!collapsed.remove(n.path)) collapsed.add(n.path);
            focusPath = n.path;
            focusItem = data.item;
        });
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
                    lastStationHint = zhEn("已找到高炉主机 ", "Controller found ") + controller
                            + zhEn("，请检查朝向和进出仓", ", check facing and ports");
                }
            }
            hintAt = now;
            lastMissingRecipe = recipe;
        }
        return lastStationHint;
    }

    /** 仅在悬停缺机器节点时检查管理列表。受限机器只用于解释，不能加入规划快照。 */
    static String stationHint(RecipeStep recipe, List<WorldStation> discovered, StorageAccessConfig access, BlockPos3 feet) {
        var slots = StageMetrics.machineSlots(recipe);
        String blocked = null, incompatible = null;
        int bestTier = -1;
        for (WorldStation st : discovered) {
            if (!st.matchesGtMap(recipe.machineId)) continue;
            var reason = access.stationAccess(st, feet);
            if (reason != StorageAccessConfig.Access.ALLOWED) {
                if (blocked == null) blocked = switch (reason) {
                    case NOT_LISTED -> access.isInStorageWhitelist(st.pos)
                            ? zhEn("只加了仓储，请把主机加入机器白名单", "Only storage listed. Allow the machine controller.")
                            : zhEn("主机未加入白名单", "Controller not on allow list");
                    case OUTSIDE_AREA -> zhEn("不在机器工作区", "Outside machine area");
                    case OUT_OF_RANGE -> zhEn("超出范围", "Out of range");
                    case MACHINE_DENIED, STORAGE_DENIED -> zhEn("黑名单禁用", "Blocked by deny list");
                    case ATTACHMENT -> zhEn("附属仓受限", "Port restricted");
                    case LINE, PROTECTED -> zhEn("产线保护", "Line protected");
                    default -> zhEn("权限受限", "Access restricted");
                };
                continue;
            }
            if (st.isUnderpowered()) {
                if (incompatible == null) incompatible = zhEn("蒸汽不足", "Low steam");
                continue;
            }
            bestTier = Math.max(bestTier, st.tier);
            if (st.tier < recipe.minTier) continue;
            if (st.heatCapacity < recipe.requiredHeat) incompatible = zhEn("需炉温 ", "Heat required ") + recipe.requiredHeat + " K";
            else if (recipe.requiresCleanroom && !st.insideCleanroom) incompatible = zhEn("需超净间", "Cleanroom required");
            else if (!st.supportsCircuit(recipe.requiredCircuit)) incompatible = zhEn("不支持电路设置", "No circuit slot");
            else if (!slots.fits(st, recipe)) {
                if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.itemIn() > 0 && st.inputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输入总线", "Item input bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.itemOut() > 0 && st.outputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输出总线", "Item output bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.fluidIn() > st.getInputFluidTankCapacity()) {
                    incompatible = zhEn("流体输入仓不足", "Insufficient fluid input hatches");
                } else incompatible = zhEn("输入输出槽或仓室不足", "Insufficient slots or hatches");
            }
            else return zhEn("已识别，请重新规划", "Found, replan");
        }
        if (incompatible != null) return incompatible;
        if (bestTier >= 0) return zhEn("需 T", "Needs T") + recipe.minTier + zhEn("，现有 T", ", found T") + bestTier;
        return blocked != null ? blocked : zhEn("未识别到机器，请重扫", "Not detected, rescan");
    }

    private void hit(int nx, int ny, int size, Runnable action) {
        int left = Math.max(nx, x), top = Math.max(ny, y);
        int right = Math.min(nx + size, x + w), bottom = Math.min(ny + size, y + h);
        if (right > left && bottom > top) ui.addHit(left, top, right - left, bottom - top, action, action);
    }

    private static ItemKey machineIcon(RecipeTreeNode node) {
        if (node.recipe.kind == RecipeStep.Kind.GT_MACHINE && node.station != null && node.station.metaTileId > 0)
            return ItemKey.of("gregtech:gt.blockmachines", node.station.metaTileId);
        return switch (node.recipe.kind) {
            case CRAFTING_3X3 -> ItemKey.of("minecraft:crafting_table");
            case SMELTING -> ItemKey.of("minecraft:furnace");
            default -> null;
        };
    }

    private static String label(ItemKey key, int count) {
        return key.displayName + (key.isFluid() || key.isSmelteryFluid() ? " " + count + " mB" : " ×" + count);
    }

    private void drawItem(Minecraft mc, ItemKey key, int count, int nx, int ny, int size, RtsTheme.Palette pal) {
        int side = Math.max(8, Math.min(size - 4, (int) (size * 0.69)));
        icon(mc, key, nx + (size - side) / 2, ny + 2, side, pal);
        if (size < 22) return;
        String amount = Integer.toString(count);
        if (key.isFluid() || key.isSmelteryFluid()) {
            amount = count >= 1000 && count % 1000 == 0 ? (count / 1000) + "B" : amount + "mB";
        }
        RtsTrueTypeFont f = RtsTrueTypeFont.bold(size >= 39 ? 11 : 10);
        if (f.width(amount) > size - 3) {
            amount = count >= 1000 ? count / 1000 + "k+" : Integer.toString(count);
            if (f.width(amount) > size - 3) return;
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
            drawGroup(mc, left, sy, width, zhEn("零件", "Parts"), summary.intermediates, pal, mx, my);
            left += width;
        }
        drawGroup(mc, left, sy, width, zhEn("成品", "Output"), summary.products, pal, mx, my);
        if (machinesW > 0 && ui.drawIconTextButton(x + w - machinesW, sy + 9, machinesW - 4, 30, RtsIcons.Icon.SETTINGS,
                String.valueOf(summary.machines.size()), "text", mx, my, () -> {
                    List<LiquidWidgets.MenuOption> rows = new ArrayList<>();
                    summary.machines.forEach((machine, batches) -> rows.add(LiquidWidgets.MenuOption.item(
                            RtsI18n.machineName(machine) + " ×" + batches, false, null)));
                    ui.openContextMenu("tree_machines", mx, my, zhEn("工作站加工批次", "Batches by station"), rows);
                }, null)) {
            ui.deferTooltip(zhEn("查看各工作站的加工批次", "View batches by station"), mx, my);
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
