package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.features.lootgames.PuzzleController;
import com.gtnhrts.client.RtsKeyHandler;
import com.gtnhrts.features.mining.ExplorationIndex.Point;
import com.gtnhrts.features.mining.ExplorationIndex.Filter;
import com.gtnhrts.features.mining.ExplorationIndex.Source;
import com.gtnhrts.features.mining.seedcracker.LootGame;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.ExplorationPreferences;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Set;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.mining.ExplorationIndex.ENCHANT;
import static com.gtnhrts.features.mining.ExplorationIndex.SPAWNER;

final class ExplorationPage {
    private LiquidWidgets.TextInput structures, biomes;
    private int radius;
    private Filter structureFilter, biomeFilter;
    private Filter lastFilter;
    private String lastQuery, lastRegion;
    private int lastRadius;
    private Point hovered;
    private long hoverStart;

    void register(LiquidWidgets ui, ExplorationPreferences saved) {
        if (structures == null) {
            radius = saved.radius();
            structureFilter = saved.structureFilter();
            biomeFilter = saved.biomeFilter();
        }
        structures = ui.registerInput("radar_structures", saved.structures(), "", 48);
        biomes = ui.registerInput("radar_biomes", saved.biomes(), "", 48);
    }

    ExplorationPreferences snapshot(String tab, String veins, String oil, int chunks) {
        return new ExplorationPreferences(tab, veins, oil, chunks, structures.value, biomes.value,
                radius, structureFilter, biomeFilter);
    }

    private static String sourceName(Source source) {
        return switch (source) {
            case ALL -> zhEn("全部状态", "All");
            case PREDICTED -> zhEn("预测", "Predicted");
            case OBSERVED -> zhEn("实测", "Scanned");
            case BIOME_MATCH -> zhEn("群系吻合", "Biome match");
            case MANUAL -> zhEn("手动", "Manual");
        };
    }

    private void sourceMenu(LiquidWidgets ui, boolean biome, Filter filter, int x, int y, int width, int mx, int my) {
        var items = new ArrayList<LiquidWidgets.MenuOption>();
        for (Source source : Source.values()) {
            if (biome && (source == Source.MANUAL || source == Source.BIOME_MATCH)) continue;
            items.add(LiquidWidgets.MenuOption.item(sourceName(source), filter.source() == source, () -> {
                if (biome) biomeFilter = new Filter(Set.of(), source);
                else structureFilter = new Filter(structureFilter.types(), source);
                ui.closePopup();
            }));
        }
        ui.drawMenuTrigger("radar_source", x, y, width, 30, Icon.FILTER, sourceName(filter.source()),
                filter.source() != Source.ALL, false, false, null, null, null, items, mx, my, null);
    }

    private void typeMenu(LiquidWidgets ui, int x, int y, int width, int mx, int my) {
        var items = new ArrayList<LiquidWidgets.MenuOption>();
        var selected = structureFilter.types();
        String all = zhEn("全部结构", "All types");
        String caption = selected.isEmpty() ? all : zhEn("已选 " + selected.size() + " 类", selected.size() + " types");
        items.add(LiquidWidgets.MenuOption.item(all, selected.isEmpty(), () -> {
            structureFilter = new Filter(Set.of(), structureFilter.source());
            ui.closePopup();
        }));
        String spawner = zhEn("刷怪笼地牢", "Spawner dungeon");
        if (selected.size() == 1 && selected.contains(SPAWNER)) caption = spawner;
        items.add(LiquidWidgets.MenuOption.item(spawner, selected.contains(SPAWNER),
                () -> structureFilter = structureFilter.toggle(SPAWNER)));
        String enchant = zhEn("巫师塔 · 附魔台", "Wizard tower · Enchanting table");
        if (selected.size() == 1 && selected.contains(ENCHANT)) caption = enchant;
        items.add(LiquidWidgets.MenuOption.item(enchant, selected.contains(ENCHANT),
                () -> structureFilter = structureFilter.toggle(ENCHANT)));
        for (StructureType type : StructureType.values()) {
            boolean loot = type == StructureType.LOOTGAMES_DUNGEON;
            String key = type.name();
            String label = loot ? zhEn("LootGames · 全部", "LootGames · All") : type.displayLabel();
            if (selected.size() == 1 && selected.contains(key)) caption = label;
            items.add(LiquidWidgets.MenuOption.item(label, selected.contains(key),
                    () -> structureFilter = structureFilter.toggle(key)));
            if (loot) for (LootGame game : LootGame.values()) {
                String gameKey = game.filterKey();
                if (selected.size() == 1 && selected.contains(gameKey)) caption = game.label();
                items.add(LiquidWidgets.MenuOption.item("    " + game.label(), selected.contains(gameKey),
                        () -> structureFilter = structureFilter.toggle(gameKey)));
            }
        }
        String shared = zhEn("神庙 / 小屋 / 雪屋（未区分）", "Unresolved temple / hut / igloo");
        if (selected.size() == 1 && selected.contains("scattered")) caption = zhEn("未区分", "Unresolved");
        items.add(LiquidWidgets.MenuOption.item(shared, selected.contains("scattered"),
                () -> structureFilter = structureFilter.toggle("scattered")));
        ui.drawMenuTrigger("radar_types", x, y, width, 30, null, caption, !selected.isEmpty(), false, false,
                zhEn("结构类型 · 可多选", "Structure types"), zhEn("完成", "Done"), ui::closePopup, items, mx, my, null);
    }

    void draw(LiquidWidgets ui, boolean biome, int x, int y, int w, int h, int mx, int my, Consumer<String> toast) {
        var mc = Minecraft.getMinecraft();
        var small = RtsTrueTypeFont.regular(11);
        var title = RtsTrueTypeFont.bold(12);
        var pal = CommanderSkin.palette();
        if (mc.theWorld == null || mc.thePlayer == null || mc.theWorld.provider == null || mc.theWorld.provider.dimensionId != MiningManager.get().dimensionId()) {
            title.drawCentered(zhEn("正在切换维度", "Switching dimensions"), x + w / 2, y + 24, pal.muted);
            return;
        }
        var radar = MiningManager.get().radar();
        var input = biome ? biomes : structures;
        input.placeholder = biome ? zhEn("搜索群系或 #ID", "Biome or #ID") : zhEn("搜索结构", "Structure");
        int right = x + w;
        Filter filter = biome ? biomeFilter : structureFilter;
        boolean wrap = w < (biome ? 390 : 538);
        int controlsY = wrap ? y + 36 : y;
        int sourceW = Math.min(128, Math.max(106, w / 5));
        int typeW = biome ? 0 : wrap ? Math.min(168, w - sourceW - 6) : Math.min(168, w / 4);
        int sourceX = wrap ? (biome ? x : x + typeW + 6) : right - 126 - sourceW;
        int searchW = wrap ? w - 126 : sourceX - x - 6 - (biome ? 0 : typeW + 6);
        ui.drawTextInputWithIcon(input, x, y, searchW, 30, Icon.SEARCH);
        if (!biome) typeMenu(ui, sourceX - typeW - 6, controlsY, typeW, mx, my);
        sourceMenu(ui, biome, filter, sourceX, controlsY, sourceW, mx, my);
        ui.drawIconTextButton(right - 120, y, 84, 30, Icon.CHEVRON_DOWN, radius + " m", "ghost", mx, my, () -> {
            var ranges = new ArrayList<LiquidWidgets.MenuOption>();
            for (int distance : new int[]{512, 1024, 2048, 4096, 8192}) {
                ranges.add(LiquidWidgets.MenuOption.item(distance + " m", radius == distance, () -> {
                    radius = distance;
                    ui.closePopup();
                }));
            }
            ui.openContextMenu("radar_range", right - 120, y + 30, zhEn("搜索半径", "Radius"), ranges);
        }, null);
        ui.icon(right - 30, y, 30, Icon.REFRESH, "ghost", zhEn("从当前位置重新搜索", "Search from here"),
                mx, my, radar::refresh);
        String query = input.value.trim();
        String region = biome ? "biome_results" : "structure_results";
        if (!filter.equals(lastFilter) || !query.equals(lastQuery) || !region.equals(lastRegion) || radius != lastRadius) {
            ui.setScrollOffset(region, 0);
            lastFilter = filter;
            lastQuery = query;
            lastRegion = region;
            lastRadius = radius;
        }
        var view = radar.view(biome, radius, query, filter);
        var rows = view.rows();
        int px = (int) Math.floor(mc.thePlayer.posX), pz = (int) Math.floor(mc.thePlayer.posZ);
        Point destination = radar.destination();
        if (wrap) h -= 36;
        boolean filtered = !filter.equals(Filter.ALL) || !query.isEmpty();
        if (filtered) {
            ui.icon(right - 85, controlsY + 33, 26, Icon.CLOSE, "text", zhEn("清除本页筛选和搜索", "Reset filters and search"),
                    mx, my, () -> {
                if (biome) biomeFilter = Filter.ALL;
                else structureFilter = Filter.ALL;
                input.commitEdit(LiquidWidgets.TextEditPolicy.clear());
            });
        }
        String status = view.searching() ? zhEn("搜索中…", "Searching…")
                : filter.source().predicts() && !view.canPredict() ? zhEn("仅显示已知地点", "Known locations only")
                : zhEn("按距离排序", "Nearest first");
        status += " · " + rows.size() + " · DIM " + mc.theWorld.provider.dimensionId;
        if (destination != null) {
            status = zhEn("前往 ", "To ") + destination.name() + " · " + Math.round(Math.sqrt(destination.distanceSq(px, pz))) + " m";
            ui.icon(right - 27, controlsY + 33, 26, Icon.STOP, "danger", zhEn("停止导航", "Stop navigation"), mx, my, radar::stop);
        }
        if (!radar.pins().isEmpty()) {
            ui.icon(right - 56, controlsY + 33, 26, Icon.TRASH, "text", zhEn("清空临时标记，保留 JourneyMap 航点",
                    "Clear temporary pins only"), mx, my, radar::clearPins);
        }
        int textWidth = w - (filtered ? 92 : 65);
        if (!biome) {
            var puzzles = PuzzleController.get();
            boolean enabled = puzzles.running();
            int buttonW = w >= 360 ? 112 : 26;
            String label = enabled ? zhEn("停止解谜", "Stop solver") : zhEn("开始解谜", "Solve board");
            if (ui.drawIconTextButton(x + textWidth - buttonW, controlsY + 33, buttonW, 26, Icon.BOLT,
                    buttonW > 26 ? label : "", enabled ? "primary" : "ghost", mx, my,
                    () -> toast.accept(puzzles.toggle()), null)) {
                ui.deferTooltip(label + " [" + RtsKeyHandler.keyLabel(RtsKeyHandler.KEY_PRODUCE_HOVER, "K") + "]",
                        zhEn("最近的棋盘 · 空手操作 · 提示 ", "Nearest board · empty hand · hints ")
                                + RtsKeyHandler.keyLabel(RtsKeyHandler.KEY_PUZZLE_HINTS, "L"), mx, my);
            }
            textWidth -= buttonW + 6;
        }
        small.draw(small.trim(status, textWidth), x + 4, controlsY + 39, pal.muted);
        int top = controlsY + 62, listH = h - 62;
        int visible = Math.max(1, listH / 44);
        int offset = ui.registerScrollRegion(region, x, top, w, listH, rows.size(), visible);
        int rw = w - 8;
        boolean overRow = false;
        for (int i = offset; i < Math.min(rows.size(), offset + visible); i++) {
            Point p = rows.get(i);
            int ry = top + (i - offset) * 44;
            boolean pinned = radar.pinned(p);
            boolean hover = !ui.isPopupOpen() && mx >= x && mx < x + rw - 102 && my >= ry && my < ry + 40;
            ui.drawRow(x, ry, rw, 40, p.equals(destination), hover);
            int color = switch (p.evidence()) {
                case OBSERVED -> pal.trmOk();
                case MANUAL -> pal.trmAccentText();
                case BIOME_MATCH -> pal.trmWarn();
                case CANDIDATE -> pal.muted;
            };
            String source = switch (p.evidence()) {
                case OBSERVED -> zhEn("实测", "Scanned");
                case MANUAL -> zhEn("手动", "Manual");
                case BIOME_MATCH -> zhEn("群系吻合", "Biome match");
                case CANDIDATE -> zhEn("预测", "Estimate");
            };
            LiquidGlassRenderer.drawCircle(x + 12, ry + 20, 3, color);
            String distance = Math.round(Math.sqrt(p.distanceSq(px, pz))) + " m";
            int textW = Math.max(45, rw - 128);
            String name = title.trim(p.name(), Math.max(24, textW - small.width(distance) - 8));
            title.draw(name, x + 23, ry + 4, pal.ink);
            small.draw(distance, x + 23 + textW - small.width(distance), ry + 5, pal.muted);
            int markerY = radar.markerY(p);
            String height = p.knownHeight() ? "Y " + markerY
                    : markerY > 0 ? zhEn("地表 ", "Surface ") + markerY : zhEn("地表待测", "Surface pending");
            String pos = "X " + p.x() + "   " + height + "   Z " + p.z();
            String line = source + " · " + pos + (biome ? "  " + p.key() : "");
            String subtitle = small.trim(line, textW);
            small.draw(subtitle, x + 23, ry + 21, pal.muted);
            if (hover) {
                overRow = true;
                if (!p.equals(hovered)) {
                    hovered = p;
                    hoverStart = System.nanoTime();
                } else if (System.nanoTime() - hoverStart > 450_000_000L) {
                    if (p.searchArea()) {
                        ui.deferTooltip(zhEn("仅供前往附近搜索，未确认巫师塔", "Search area only. Tower unconfirmed."),
                                zhEn("可先标记地表，发现附魔台后另列坐标", "Mark the surface now. Tables are listed separately."), mx, my);
                    } else if (p.game() == LootGame.UNKNOWN || p.game() == LootGame.UNOPENED) {
                        ui.deferTooltip(zhEn("点击谜题大师时随机决定玩法", "Game chosen when the puzzle master is activated"),
                                zhEn("扫雷 · 数独 · 记忆灯", "Minesweeper · Sudoku · Game of Light"), mx, my);
                    } else if (!name.equals(p.name()) || !subtitle.equals(line)) {
                        ui.deferTooltip(p.name(), line, mx, my);
                    }
                }
            }
            ui.icon(x + rw - 100, ry + 5, 30, Icon.PIN, pinned ? "primary" : "text",
                    pinned ? zhEn("取消世界标记", "Unpin") : zhEn("临时标记在世界中", "Pin in world"),
                    mx, my, () -> toast.accept(radar.pin(p)));
            String hint = p.knownHeight() ? zhEn("保存 JourneyMap 航点", "Save JourneyMap waypoint") + " · Y " + p.y()
                    : zhEn("保存地表航点 · 加载后校准高度", "Save surface waypoint · adjusts on chunk load");
            ui.icon(x + rw - 67, ry + 5, 30, Icon.SAVE, "text", hint, mx, my, () -> toast.accept(radar.save(p)));
            ui.icon(x + rw - 34, ry + 5, 30, Icon.SEND, "text", zhEn("自动导航到附近", "Navigate to area"),
                    mx, my, () -> toast.accept(radar.navigate(p)));
        }
        if (!overRow) hovered = null;
        ui.drawThinScrollBar(right - 5, top, listH, offset, visible, rows.size());
        if (rows.isEmpty()) {
            boolean needsVisit = !filter.types().isEmpty() && filter.types().stream().allMatch(key ->
                    key.startsWith("lootgames.") && !key.equals(LootGame.UNKNOWN.filterKey()));
            String empty = needsVisit ? zhEn("具体玩法需现场识别，试试「LootGames · 全部」和「全部状态」",
                    "Games require a scan. Try LootGames · All and All states.")
                    : view.searching() ? zhEn("正在搜索…", "Searching…") : view.canPredict() || !filter.source().predicts()
                    ? zhEn("未找到匹配地点，试试扩大范围或取消筛选", "Try a larger radius or clear filters")
                    : biome ? zhEn("暂无记录。远处群系预测需要完整种子及支持的地形", "Remote biomes need a full seed and supported terrain")
                    : zhEn("暂无记录。可在种子反推页应用种子", "No records. Apply a seed to predict structures");
            small.drawCentered(small.trim(empty, w - 16), x + w / 2, top + 24, pal.muted);
        }
    }
}
