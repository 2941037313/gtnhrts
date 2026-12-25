package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.LiquidCommanderScreen.Route;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Each tool has one entry. Pinning moves it, so a shortcut never duplicates a row. */
final class ToolShelf {
    static final List<Route> TOOLS = List.of(Route.WORLD, Route.BLUEPRINTS, Route.ORESIM, Route.SPECIAL, Route.TINKERS, Route.AI);
    private boolean folded;
    private final List<Route> pins = decode(RtsConfig.pinnedTools);

    static List<Route> decode(String saved) {
        List<Route> out = new ArrayList<>();
        if (saved != null) for (String name : saved.split(",")) {
            for (var route : TOOLS) if (route.name().equals(name.trim()) && !out.contains(route)) out.add(route);
            if (out.size() == 3) break;
        }
        return out;
    }

    private void toggle(Route route, Runnable invalidate, Consumer<String> toast) {
        if (!pins.remove(route)) {
            if (pins.size() >= 3) {
                toast.accept(zhEn("最多固定三个工具，请先取消一个", "Unpin a tool before adding another"));
                return;
            }
            pins.add(route);
        } else folded = false;
        RtsConfig.pinnedTools = String.join(",", pins.stream().map(Enum::name).toList());
        RtsConfig.save();
        invalidate.run();
    }

    void build(CommanderWidgets k, Consumer<Route> go, Runnable invalidate, Consumer<String> toast) {
        var b = k.body;
        var p = k.colors;
        int gap = k.pad;
        int title = Math.min(36, Math.max(26, b.h() / 12));
        int tileH = Math.max(54, Math.min(142, b.h() / 4));
        if (!pins.isEmpty()) {
            k.title(b.top(title), zhEn("常用工具", "Pinned tools"));
            var group = b.below(title + gap / 2).top(tileH);
            for (int i = 0; i < pins.size(); i++) {
                Route tool = pins.get(i);
                var cell = group.cell(i, pins.size(), gap);
                int pinSize = Math.min(30, cell.w() / 4);
                k.hit(cell, (w, h, over) -> {
                    rect(0, 0, w, h, 6, over ? p.accent : p.border);
                    rect(1, 1, w - 2, h - 2, 5, over ? p.hover : p.surface);
                    RtsIcons.draw(tool.icon, w / 2d, h * .36, Math.min(44, h * .43), p.accent);
                    center(tool.label(), 4, h * 3 / 5, w - 8, h * 2 / 5, h > 85 ? 15 : 12, p.ink);
                }, button -> {
                    if (button == 0) go.accept(tool);
                    if (button == 1) toggle(tool, invalidate, toast);
                });
                k.icon(cell.right(pinSize + 4).top(pinSize + 4).inset(2), RtsIcons.Icon.PIN,
                        zhEn("取消固定", "Unpin"), () -> toggle(tool, invalidate, toast));
            }
            b = b.below(title + gap / 2 + tileH + gap);
        }
        var toggle = b.top(title);
        k.hit(toggle, (w, h, over) -> {
            strong(pins.isEmpty() ? zhEn("全部工具", "All tools") : zhEn("其他工具", "Other tools"),
                    0, 0, w - 30, h, 15, over ? p.accent : p.ink);
            RtsIcons.draw(folded ? RtsIcons.Icon.CHEVRON_RIGHT : RtsIcons.Icon.CHEVRON_DOWN, w - 16, h / 2d, 14, p.muted);
        }, button -> { if (button == 0 && !pins.isEmpty()) { folded = !folded; invalidate.run(); } });
        if (folded && !pins.isEmpty()) return;
        var rest = TOOLS.stream().filter(tool -> !pins.contains(tool)).toList();
        var list = b.below(title + gap / 2);
        int height = Math.max(44, Math.min(94, list.h() / rest.size()));
        k.list(list, rest.size(), index -> {
            var tool = rest.get(index);
            int size = Math.min(36, height - 18);
            int width = list.w() - 10;
            var row = com.cleanroommc.modularui.widgets.layout.Flow.row().size(width, height);
            row.child(k.action(width - 40, height, (w, h, over) -> {
                if (over) rect(0, 1, w, h - 2, 5, p.hover);
                rect(0, h - 1, w, 1, 0, p.trmHairline());
                RtsIcons.draw(tool.icon, 14 + size / 2.0, h / 2d, size, p.ink);
                strong(tool.label(), size + 27, h / 2 - 21, w - size - 33, 22, 14, p.ink);
                text(hint(tool), size + 27, h / 2 + 1, w - size - 33, 20, 12, p.muted);
            }, button -> {
                if (button == 0) go.accept(tool);
                if (button == 1) toggle(tool, invalidate, toast);
            }));
            row.child(k.action(40, height, (w, h, over) -> {
                RtsIcons.draw(RtsIcons.Icon.PIN, w / 2d, h / 2d, 17, over ? p.accent : p.muted);
                if (over) k.tooltip(zhEn("固定到上方", "Pin to top"));
            }, button -> { if (button == 0) toggle(tool, invalidate, toast); }));
            return row;
        });
    }

    private static String hint(Route tool) {
        return switch (tool) {
            case WORLD -> zhEn("建造、拆除和前往指定位置", "Build, dismantle or navigate");
            case BLUEPRINTS -> zhEn("保存、预览和放置蓝图", "Capture, preview and place blueprints");
            case ORESIM -> zhEn("查找矿脉和油田", "Find veins and oil fields");
            case SPECIAL -> zhEn("作物育种、养蜂和神秘研究", "Crops, bees and research");
            case TINKERS -> zhEn("制作工具或更换部件", "Assemble tools or replace parts");
            case AI -> zhEn("查询配方和基地信息", "Look up recipes and base information");
            default -> "";
        };
    }
}
