package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.features.mining.SurfaceOilNavigation;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.world.BlockPos3;

import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 在世界探索中直接寻找露天油池，不要求地下油田的预测数据。 */
final class SurfaceOilPage {
    private List<BlockPos3> sorted = List.of();
    private List<BlockPos3> previous = List.of();
    private int fromX, fromZ;

    private static double distance(BlockPos3 feet, BlockPos3 point) {
        return Math.hypot((double) point.x - feet.x, (double) point.z - feet.z);
    }

    void draw(LiquidWidgets ui, SurfaceOilNavigation search, int x, int y, int w, int h,
              int mx, int my, Consumer<String> toast) {
        var pal = CommanderSkin.palette();
        var heading = RtsTrueTypeFont.bold(13);
        var normal = RtsTrueTypeFont.regular(12);
        var here = RtsUiApi.world().getPlayerFeet();
        if (here == null || RtsUiApi.world().getCurrentDimensionId() != 0) {
            normal.draw(zhEn("前往主世界后可寻找地表石油", "Visit the Overworld to search for oil pools"), x + 12, y + 14, pal.muted);
            return;
        }
        var points = search.pools();
        if (!points.equals(previous) || fromX != here.x || fromZ != here.z) {
            previous = points;
            fromX = here.x;
            fromZ = here.z;
            sorted = points.stream().sorted(Comparator.comparingDouble(p -> distance(here, p))).toList();
        }
        boolean active = search.active();
        int button = Math.min(108, Math.max(74, w / 4));
        int reserved = active ? button : 2 * button + 6;
        String count = zhEn("已发现油池 ", "Oil pools ") + sorted.size();
        heading.draw(heading.trim(count, w - reserved - 8), x + 4, y + 9, pal.ink);
        if (active) {
            ui.drawIconTextButton(x + w - button, y, button, 30, Icon.STOP, zhEn("停止", "Stop"), "danger",
                    mx, my, () -> toast.accept(search.stop()), null);
        } else {
            if (ui.drawIconTextButton(x + w - reserved, y, button, 30, Icon.SEARCH, zhEn("扫描附近", "Scan here"),
                    "outline", mx, my, () -> toast.accept(search.scan()), null))
                ui.deferTooltip(zhEn("只查看周围已加载的区块，角色留在原地", "Check loaded chunks without moving"), mx, my);
            if (ui.drawIconTextButton(x + w - button, y, button, 30, Icon.NAVIGATE, zhEn("向外找油", "Explore"),
                    "primary", mx, my, () -> toast.accept(search.explore()), null))
                ui.deferTooltip(zhEn("由近到远寻找新油池，找到后前往岸边", "Search outward for new pools and stop on the shore"), mx, my);
        }
        String status = search.status();
        if (status.isEmpty()) status = zhEn("无需种子 · 按水平距离排序 · 抵达岸边后落地",
                "No seed required · Nearest first · Land on dry ground");
        normal.draw(normal.trim(status, w - 8), x + 4, y + 39, active ? pal.accent : pal.muted);
        int top = y + 60, height = h - 60, step = 42;
        if (height < step) return;
        if (sorted.isEmpty()) {
            ui.drawCard(x, top, w, Math.min(height, 70), false);
            String help = active ? zhEn("发现油池后会在这里显示距离和坐标。", "Detected pools will appear here with distance and coordinates.")
                    : zhEn("还没发现地表石油。点「扫描附近」原地查看，或点「向外找油」出发。",
                    "No surface oil yet. Scan here without moving, or select Explore to set out.");
            int rowY = top + 12;
            for (var line : normal.wrap(help, w - 28, Math.min(2, (height - 14) / 17))) {
                normal.draw(line, x + 14, rowY, pal.muted);
                rowY += 17;
            }
            return;
        }
        int visible = height / step;
        int first = ui.registerScrollRegion("surface_oil", x, top, w, height, sorted.size(), visible);
        int rowWidth = w - (visible < sorted.size() ? 10 : 0);
        for (int i = first; i < sorted.size() && i < first + visible; i++) {
            var pool = sorted.get(i);
            int rowY = top + (i - first) * step;
            ui.drawRow(x, rowY, rowWidth, step - 3, false, false);
            com.gtnhrts.ui.glass.RtsIcons.draw(Icon.FLUID, x + 17, rowY + 19, 17, pal.accent);
            String distance = Math.round(distance(here, pool)) + " m";
            heading.draw(distance, x + 35, rowY + 4, pal.ink);
            String xyz = "X " + pool.x + "    Y " + pool.y + "    Z " + pool.z;
            normal.draw(normal.trim(xyz, rowWidth - (active ? 42 : button + 48)), x + 35, rowY + 21, pal.muted);
            if (!active && ui.drawIconTextButton(x + rowWidth - button - 6, rowY + 5, button, 28, Icon.NAVIGATE,
                    zhEn("前往岸边", "To shore"), "text", mx, my, () -> toast.accept(search.visit(pool)), null))
                ui.deferTooltip(zhEn("前往油池岸边 ", "Go to the shore of ") + pool, mx, my);
        }
        ui.drawThinScrollBar(x + w - 5, top, height, first, visible, sorted.size());
    }
}
