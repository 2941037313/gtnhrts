package com.gtnhrts.ui.screen;

import com.gtnhrts.production.execution.ItemMovements;
import com.gtnhrts.production.execution.ItemMovements.Entry;
import com.gtnhrts.production.execution.ItemMovements.Status;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.RtsIcons.Icon;

import java.time.format.DateTimeFormatter;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** The same list opens from the queue, individual orders and completed or cancelled orders. */
final class MovementPanel {
    private static final String LIST = "item_movements";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final LiquidCommanderScreen host;
    private LiquidWidgets.TextInput search;
    private String order;
    private ItemKey selected;
    private boolean confirmed;

    MovementPanel(LiquidCommanderScreen host) { this.host = host; }

    static String title() { return zhEn("物品调度记录", "Item movements"); }

    void open(LiquidWidgets ui, String id) {
        ui.closePopup();
        order = id;
        confirmed = false;
        search = ui.registerInput("movement_filter", "", zhEn("搜物品 / 订单", "Item or order"), 96);
        search.value = "";
        search.syncCaret();
        search.onChange = () -> {
            selected = null;
            refresh(ui);
        };
        refresh(ui);
    }

    private void refresh(LiquidWidgets ui) {
        ui.setScrollOffset(LIST, 0);
        host.refreshView();
    }

    private String shortId(String id) { return id.substring(0, Math.min(8, id.length())); }

    Object key() {
        return List.of(ItemMovements.revision(), order == null ? "" : order, search.value, confirmed);
    }

    void build(CommanderWidgets k, Runnable back) {
        var p = k.colors;
        var area = k.body.inset(HomeLayout.PAD);
        k.surface(k.body);
        var header = area.top(28);
        k.icon(header.left(30), Icon.BACK, zhEn("返回", "Back"), back);
        var rows = ItemMovements.rows(order, search.value);
        if (selected != null) rows = rows.stream().filter(e -> e.item().equals(selected)).toList();
        var last = ItemMovements.lastConfirmed(rows, selected);
        String subtitle = last == null ? zhEn("当前会话，最近 4096 条", "Current session, last 4,096")
                : zhEn("最近确认 ", "Last confirmed ") + TIME.format(last.time()) + " · " + last.to();
        k.paint(header.after(36), (w,h,over) -> {
            strong(title() + "  ·  " + subtitle, 0,0,w,h,13,p.ink);
            if (over) k.tooltip(subtitle);
        });
        var bar = area.below(32).top(28);
        int button = Math.min(110, bar.w() / 3);
        if (order != null) {
            k.button(bar.left(button), "#" + shortId(order) + " ×", null, Style.OUTLINE,
                    zhEn("显示全部订单", "Show all orders"), () -> { order = null; refresh(k.ui); });
            bar = bar.after(button + 4);
        }
        k.content(bar.before(button + 4), (x,y,w,h,mx,my) -> k.ui.drawTextInputWithIcon(search,x,y,w,h,Icon.SEARCH));
        k.button(bar.right(button), zhEn("仅已确认", "Confirmed"), confirmed ? Style.PRIMARY : Style.OUTLINE,
                () -> { confirmed = !confirmed; refresh(k.ui); });

        if (confirmed) rows = rows.stream().filter(e -> e.status() == Status.CONFIRMED).toList();
        var list = area.below(66);
        if (rows.isEmpty()) {
            k.paint(list, (w,h,over) -> center(zhEn("本次会话没有匹配的调度记录", "No matching movements this session"),
                    0,0,w,h,13,p.muted));
            return;
        }
        List<Entry> visible = rows;
        k.virtualList(LIST, list, visible.size(), 48, 24, i -> visible.get(i).item(),
                i -> ItemKeyAdapter.toStack(visible.get(i).item()), (i,w,h,over) -> {
            var e = visible.get(i);
            if (over) rect(0,0,w,h-1,4,p.hover);
            rect(0,h-1,w,1,0,p.trmHairline());
            String label = e.action().label() + " · " + e.status().label();
            int color = switch (e.status()) {
                case CONFIRMED -> p.trmOk();
                case UNKNOWN, CANCELLED -> p.trmDanger();
                case SKIPPED -> p.trmWarn();
                default -> p.muted;
            };
            String item = RecipeLabels.name(e.item()) + (e.amount() > 0 ? " " + HomeStatus.queueCount(e.item(), e.amount()) : "");
            String context = e.order().isEmpty() ? zhEn("独立操作", "Standalone")
                    : "#" + shortId(e.order()) + " " + e.product()
                    + (e.stage() >= 0 ? zhEn(" · 工序 ", " · Step ") + (e.stage() + 1) : "");
            String path = e.from() + (e.to().isEmpty() ? "" : " → " + e.to());
            if (e.detail() != null && !e.detail().isBlank()) path = path.isBlank() ? e.detail() : path + " · " + e.detail();
            int labelW = Math.min(w / 3, 150);
            strong(item, 36, 1, w-labelW-42, 23, 12, p.ink);
            right(label, w-labelW-4, 1, labelW, 23, 11, color);
            text(TIME.format(e.time()) + " · " + path + " · " + context, 36, 23, w-40, 22, 11, p.muted);
            if (over) k.tooltip(TIME.format(e.time()) + " · " + label + "\n" + item + "\n" + context + "\n" + path
                    + "\n" + zhEn("左键筛选物品，右键筛选本单", "Click to filter by item, right-click for this order"));
        }, (i,mouse) -> {
            var e = visible.get(i);
            if (mouse == 0) {
                selected = e.item();
                search.value = selected.displayName;
                search.syncCaret();
            } else if (mouse == 1 && !e.order().isEmpty()) order = e.order();
            refresh(k.ui);
        });
    }
}
