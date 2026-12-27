package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsBadges;
import com.gtnhrts.ui.glass.RtsBadges.Badge;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.screen.LiquidCommanderScreen.Route;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** The catalog stays stable while pinned shortcuts follow the primary tabs. */
final class ToolShelf {
    static final List<Route> TOOLS = List.of(Route.WORLD, Route.BLUEPRINTS, Route.ORESIM, Route.SPECIAL, Route.TINKERS, Route.AI);
    private final List<Route> pins = decode(RtsConfig.pinnedTools);

    static List<Route> decode(String saved) {
        List<Route> out = new ArrayList<>();
        if (saved != null) for (String name : saved.split(",")) {
            for (var route : TOOLS) if (route.name().equals(name.trim()) && !out.contains(route)) out.add(route);
        }
        return out;
    }

    private void toggle(Route route, Runnable invalidate) {
        if (!pins.remove(route)) pins.add(route);
        RtsConfig.pinnedTools = String.join(",", pins.stream().map(Enum::name).toList());
        RtsConfig.save();
        invalidate.run();
    }

    record Header(int tabs, int size, int visible, boolean overflow) {
        int slots() { return visible + (overflow ? 1 : 0); }
    }

    static Header layout(int width, int height, int count) {
        int pages = Route.PRIMARY.size();
        int cap = pages * 108;
        int min = 24;
        int space = width - 4 - pages * 34;
        // If the navigation is already compact, keep one menu target before hiding shortcuts.
        if (width >= pages * 21 + min + 4) space = Math.max(min, space);
        if (count == 0 || space < min || height < min) return new Header(Math.min(width, cap), 0, 0, false);
        int size = Math.min(Math.min(34, height), Math.max(min, space / count));
        int slots = Math.min(count, space / size);
        boolean overflow = slots < count;
        return new Header(Math.min(cap, width - 4 - slots * size), size, overflow ? slots - 1 : slots, overflow);
    }

    Header buildShortcuts(CommanderWidgets k, CommanderBounds left, Route active, Consumer<Route> go, Runnable invalidate) {
        var layout = layout(left.w(), left.h(), pins.size());
        var p = k.colors;
        int size = layout.size();
        for (int i = 0; i < layout.slots(); i++) {
            var box = new CommanderBounds(left.x() + layout.tabs() + 4 + i * size,
                    left.y() + (left.h() - size) / 2, size, size);
            if (i == layout.visible()) {
                k.icon(box, RtsIcons.Icon.MORE, zhEn("更多已钉选的工具", "More pinned tools"), () -> {
                    var options = pins.subList(layout.visible(), pins.size()).stream().map(tool ->
                            LiquidWidgets.MenuOption.action(tool.label(), tool.icon, false, () -> {
                                k.ui.closePopup();
                                go.accept(tool);
                            })).toList();
                    k.ui.openContextMenu("pinned_tools", k.window.x() + box.x(), k.window.y() + box.bottom(),
                            zhEn("已钉选的工具", "Pinned tools"), options);
                });
                continue;
            }
            var tool = pins.get(i);
            k.hit(box, (w,h,over) -> {
                CommanderSkin.tab(p, 1, 1, w - 2, h - 2, over, tool == active);
                RtsBadges.drawFit(sprite(tool), w / 2d, h / 2d, w - 8, h - 8, p.accent);
                if (over) k.tooltip(tool.label() + zhEn(" · 右键取消钉选", " · Right-click to unpin"));
            }, mouse -> {
                if (mouse == 0) go.accept(tool);
                if (mouse == 1) toggle(tool, invalidate);
            });
        }
        return layout;
    }

    void build(CommanderWidgets k, Consumer<Route> go, Runnable invalidate) {
        var b = k.body;
        var p = k.colors;
        int title = CraftingLayout.HEADER;
        var list = b.below(title + CommanderBounds.TOOL_GAP);
        int height = 44;
        int used = Math.min(list.h(), height * TOOLS.size());
        k.section(b.top(title + CommanderBounds.TOOL_GAP + used));
        k.title(b.top(title), zhEn("全部工具", "All tools"), RtsIcons.Icon.FOLDER);
        k.list(list, TOOLS.size(), index -> {
            var tool = TOOLS.get(index);
            boolean pinned = pins.contains(tool);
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
                if (button == 1) toggle(tool, invalidate);
            }));
            row.child(k.action(40, cell, (w, h, over) -> {
                if (pinned) CommanderSkin.tab(p, 2, 4, w - 4, h - 8, over, true);
                RtsIcons.draw(RtsIcons.Icon.PIN, w / 2d, h / 2d, 17, over || pinned ? p.accent : p.muted);
                if (over) k.tooltip(pinned ? zhEn("取消钉选", "Unpin") : zhEn("钉选到顶栏", "Pin to top bar"));
            }, button -> { if (button == 0) toggle(tool, invalidate); }));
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
