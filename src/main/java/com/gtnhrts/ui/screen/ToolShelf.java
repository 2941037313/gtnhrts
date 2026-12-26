package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.RtsBadges;
import com.gtnhrts.ui.glass.RtsBadges.Badge;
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
        int gap = CommanderBounds.GAP;
        int title = CraftingLayout.HEADER;
        boolean split = b.w() >= 600 && b.h() >= 320 && !folded && !pins.isEmpty();
        int tileH = 72;
        int stride = tileH + gap;
        var rest = TOOLS.stream().filter(tool -> !pins.contains(tool)).toList();
        if (!pins.isEmpty()) {
            var shelf = split ? b.left(b.drawerWidth(216, 312)) : b;
            k.section(shelf.top(split ? title + CommanderBounds.TOOL_GAP + pins.size() * stride - gap
                    : title + CommanderBounds.TOOL_GAP + tileH));
            k.title(shelf.top(title), zhEn("常用工具", "Pinned tools"), RtsIcons.Icon.PIN);
            var group = shelf.below(title + CommanderBounds.TOOL_GAP);
            for (int i = 0; i < pins.size(); i++) {
                Route tool = pins.get(i);
                var cell = split ? group.below(i * stride).top(tileH)
                        : group.top(tileH).cell(i, pins.size(), gap);
                int pinSize = Math.min(30, cell.w() / 4);
                k.hit(cell, (w, h, over) -> {
                    tileBackground(p, 0, 0, w, h, over, false);
                    if (w >= 188) {
                        RtsBadges.drawFit(sprite(tool), 30, h / 2d, 40, 40, p.accent);
                        strong(tool.label(), 58, 8, w - 58 - pinSize - 4, 26, 13, p.ink);
                        text(hint(tool), 58, 34, w - 65, 24, 11, p.muted);
                    } else {
                        int box = Math.min(40, w - 2 * pinSize);
                        RtsBadges.drawFit(sprite(tool), w / 2d, 23, box, box, p.accent);
                        center(tool.label(), 4, 44, w - 8, 24, 12, p.ink);
                    }
                    if (over) k.tooltip(tool.label() + " · " + hint(tool));
                }, button -> {
                    if (button == 0) go.accept(tool);
                    if (button == 1) toggle(tool, invalidate, toast);
                });
                k.icon(cell.right(pinSize + 4).top(pinSize + 4).inset(2), RtsIcons.Icon.PIN,
                        zhEn("取消固定", "Unpin"), () -> toggle(tool, invalidate, toast));
            }
            b = split ? b.after(shelf.w() + gap) : b.below(title + CommanderBounds.TOOL_GAP + tileH + gap);
        }
        var toggle = b.top(title);
        boolean collapsed = folded && !pins.isEmpty();
        var list = b.below(title + CommanderBounds.TOOL_GAP);
        int height = 44;
        int used = Math.min(list.h(), height * rest.size());
        k.section(collapsed ? toggle : b.top(title + CommanderBounds.TOOL_GAP + used));
        k.hit(toggle, (w, h, over) -> {
            RtsIcons.draw(RtsIcons.Icon.FOLDER, 9, h / 2d, 16, p.accent);
            strong(pins.isEmpty() ? zhEn("全部工具", "All tools") : zhEn("其他工具", "Other tools"),
                    22, 0, w - 52, h, 13, over && !pins.isEmpty() ? p.accent : p.ink);
            if (!pins.isEmpty()) RtsIcons.draw(folded ? RtsIcons.Icon.CHEVRON_RIGHT : RtsIcons.Icon.CHEVRON_DOWN, w - 16, h / 2d, 14, p.muted);
        }, button -> { if (button == 0 && !pins.isEmpty()) { folded = !folded; invalidate.run(); } });
        if (collapsed) return;
        k.list(list, rest.size(), index -> {
            var tool = rest.get(index);
            int size = 32;
            int width = list.w() - 10;
            int cell = height;
            var row = com.cleanroommc.modularui.widgets.layout.Flow.row().size(width, cell);
            row.child(k.action(width - 40, cell, (w, h, over) -> {
                tileBackground(p, 0, 1, w, h - 2, over, false);
                RtsBadges.drawFit(sprite(tool), 10 + size / 2.0, h / 2d, size, size, p.accent);
                strong(tool.label(), size + 19, 2, w - size - 25, 21, 13, p.ink);
                text(hint(tool), size + 19, 22, w - size - 25, 19, 11, p.muted);
                if (over) k.tooltip(hint(tool));
            }, button -> {
                if (button == 0) go.accept(tool);
                if (button == 1) toggle(tool, invalidate, toast);
            }));
            row.child(k.action(40, cell, (w, h, over) -> {
                RtsIcons.draw(RtsIcons.Icon.PIN, w / 2d, h / 2d, 17, over ? p.accent : p.muted);
                if (over) k.tooltip(zhEn("固定到常用工具", "Pin tool"));
            }, button -> { if (button == 0) toggle(tool, invalidate, toast); }));
            return row;
        });
    }

    private static Badge sprite(Route tool) {
        return switch (tool) {
            case WORLD -> Badge.TOOL_WORLD;
            case BLUEPRINTS -> Badge.TOOL_BLUEPRINTS;
            case ORESIM -> Badge.TOOL_ORESIM;
            case SPECIAL -> Badge.TOOL_SPECIAL;
            case TINKERS -> Badge.TOOL_TINKERS;
            case AI -> Badge.TOOL_AI;
            default -> throw new IllegalArgumentException(tool.name());
        };
    }

    private static String hint(Route tool) {
        return switch (tool) {
            case WORLD -> zhEn("投影建造、拆除、寻路", "Build, dismantle or navigate");
            case BLUEPRINTS -> zhEn("保存、预览、放置建筑", "Capture, preview and place blueprints");
            case ORESIM -> zhEn("矿脉、油田、结构", "Veins, oil and structures");
            case SPECIAL -> zhEn("作物、养蜂、神秘时代、血魔法", "Crops, bees, Thaumcraft, Blood Magic");
            case TINKERS -> zhEn("造工具、换部件", "Assemble tools or replace parts");
            case AI -> zhEn("用对话下指令", "Give instructions in chat");
            default -> "";
        };
    }
}
