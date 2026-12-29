package com.rtsforeman.ui.hud;

import com.rtsforeman.input.CursorTracker;
import com.rtsforeman.legacy.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.rtsforeman.legacy.craftorder.WorkOrderHudSnapshot;
import com.rtsforeman.ui.core.*;
import com.rtsforeman.ui.theme.UiTheme;
import net.minecraft.client.Minecraft;

/** One order, with a sliding window around the task currently owning execution. */
final class WorkOrderWidget extends UiWidget {
    private WorkOrderHudSnapshot order;
    private int lastTick = -1;
    private int world;
    private UiMetrics screen;
    private String tooltip;

    WorkOrderWidget() {
        super(UiAnchor.TOP_LEFT, 6, 6, 180, 124);
    }

    @Override public void layout(UiMetrics m) {
        screen = m;
        Minecraft mc = Minecraft.getMinecraft();
        int tick = mc.thePlayer == null ? 0 : mc.thePlayer.ticksExisted;
        int worldId = System.identityHashCode(mc.theWorld);
        if (world != worldId || lastTick < 0 || tick < lastTick || tick - lastTick >= 4) {
            world = worldId;
            lastTick = tick;
            order = null;
            try {
                order = WorkOrderHudSnapshot.read(mc);
            } catch (RuntimeException ignored) {
                // A world transition or stale entry must not disable other HUD controls.
            }
        }
        width = Math.min(206, Math.max(146, m.width / 3));
        height = order == null ? 24 : Math.min(141, HudLayout.inventoryTop(m.width, m.height) - 10);
        super.layout(m);
    }

    private void line(UiDraw d, String value, int x, int y, int width, int color) {
        if (value == null || value.isEmpty()) return;
        if (d.textWidth(value) > width) {
            if (CursorTracker.hasPosition() && new UiRect(x, y, width, 10)
                    .contains(CursorTracker.guiX(d.mc), CursorTracker.guiY(d.mc))) tooltip = value;
            value = d.font.trimStringToWidth(value, width - d.textWidth("…")) + "…";
        }
        d.text(value, x, y, color);
    }

    @Override public void render(UiDraw d) {
        int x = bounds.x, y = bounds.y, w = bounds.w;
        d.nineSlice(x, y, w, height, UiTheme.BG, UiTheme.BORDER);
        if (order == null) {
            d.text("MES   /   暂无工单", x + 8, y + 8, UiTheme.TEXT_DIM);
            return;
        }
        tooltip = null;
        var graphics = new LegacyGuiGraphics(d.mc, screen.width, screen.height);
        String state = switch (order.state()) {
            case "BLOCKED" -> "阻塞";
            case "FAILED" -> "失败";
            case "PAUSED" -> "暂停";
            case "WAIT" -> "等待";
            case "DEPOSIT" -> "归仓";
            case "QUEUED" -> "排队";
            case "CHECKING" -> "复核";
            default -> "执行";
        };
        int color = switch (order.state()) {
            case "BLOCKED" -> 0xFFFFA454;
            case "FAILED" -> 0xFFFF7474;
            case "PAUSED" -> 0xFFADB9BC;
            case "WAIT", "DEPOSIT" -> 0xFF82BFFF;
            default -> UiTheme.BORDER;
        };
        int left = x + 7;
        if (order.icon() != null) {
            graphics.renderItem(order.icon(), left, y + 5);
            left += 20;
        }
        line(d, order.title(), left, y + 5, x + w - left - 34, UiTheme.TEXT);
        d.textRight(state, x + w - 6, y + 5, color);
        String count = order.done() + " / " + order.total();
        int bar = x + w - 12 - d.textWidth(count) - left;
        d.rect(left, y + 18, bar, 3, UiTheme.HOVER_BG);
        d.rect(left, y + 18, bar * order.done() / Math.max(1, order.total()), 3, color);
        d.textRight(count, x + w - 6, y + 15, UiTheme.TEXT_DIM);
        int gap = (height - 30) / 7;
        int row = y + 27;
        line(d, "上步   " + (order.previous().isEmpty() ? "—" : order.previous()), x + 7, row, w - 14, 0xFF92CBA8);
        row += gap;
        d.rect(x + 2, row - 2, w - 4, 3 * gap, UiTheme.HOVER_BG);
        d.rect(x + 2, row - 2, 2, 3 * gap, color);
        line(d, "当前   " + order.current(), x + 7, row, w - 14, UiTheme.TEXT);
        line(d, order.progress(), x + 12, row + gap, w - 19, UiTheme.TEXT_DIM);
        line(d, order.action(), x + 12, row + gap * 2, w - 19, color);
        for (int i = 0; i < order.next().size(); i++)
            line(d, "+" + (i + 1) + "    " + order.next().get(i), x + 8, row + gap * (3 + i),
                    w - 15, i == 0 ? UiTheme.TEXT_DIM : UiTheme.TEXT_MUTED);
        if (tooltip != null) graphics.renderTooltipText(tooltip, CursorTracker.guiX(d.mc), CursorTracker.guiY(d.mc));
    }
}
