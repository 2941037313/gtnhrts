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

/** The rail keeps primary destinations visible ahead of user-pinned tools. */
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

    record Rail(int pitch, int visible, boolean overflow) {
        int slots() { return visible + (overflow ? 1 : 0); }
    }

    static Rail layout(int height, int count) {
        int pages = Route.PRIMARY.size();
        int pitch = Math.min(44, height / pages);
        if (count == 0 || height < (pages + 1) * 26 + 10) return new Rail(pitch, 0, false);
        pitch = Math.min(44, Math.max(30, (height - 10) / (pages + count)));
        pitch = Math.min(pitch, (height - 10) / (pages + 1));
        int slots = Math.min(count, (height - 10) / pitch - pages);
        boolean overflow = slots < count;
        return new Rail(pitch, overflow ? slots - 1 : slots, overflow);
    }

    void navigation(CommanderWidgets k, CommanderFrame frame, Route active, Consumer<Route> go, Runnable invalidate) {
        var bar = frame.rail();
        var layout = layout(bar.h(), pins.size());
        int pitch = layout.pitch();
        int inset = frame.expanded() ? 4 : bar.w() >= 50 ? 7 : 3;
        var next = bar.inset(inset, 0);
        boolean toolOpen = TOOLS.contains(active) && !pins.subList(0, layout.visible()).contains(active);
        for (var page : Route.PRIMARY) {
            destination(k, next.top(pitch), page, page == active || page == Route.TOOLS && toolOpen, go, null);
            next = next.below(pitch);
        }
        if (layout.slots() == 0) return;
        k.paint(next.top(10), (w,h,over) -> rect(w / 5, 4, w * 3 / 5, 1, 0, k.colors.trmHairline()));
        next = next.below(10);
        for (int i = 0; i < layout.visible(); i++) {
            var tool = pins.get(i);
            destination(k, next.top(pitch), tool, active == tool, go, () -> toggle(tool, invalidate));
            next = next.below(pitch);
        }
        if (layout.overflow()) {
            k.icon(next.top(pitch), RtsIcons.Icon.MORE, zhEn("更多已钉选的工具", "More pinned tools"), () -> {
                var options = pins.subList(layout.visible(), pins.size()).stream().map(tool ->
                        LiquidWidgets.MenuOption.action(tool.label(), tool.icon, false, () -> go.accept(tool))).toList();
                k.ui.openPointerMenu("pinned_tools", zhEn("已钉选的工具", "Pinned tools"), options);
            });
        }
    }

    private static void destination(CommanderWidgets k, CommanderBounds box, Route page, boolean selected,
                                    Consumer<Route> go, Runnable unpin) {
        var p = k.colors;
        k.hit(box, (w,h,over) -> {
            boolean named = w > 64;
            int cy = h / 2;
            if (selected || over) rect(1, 2, w - 2, h - 4, 9, selected ? p.accentSoft() : p.hover);
            if (selected) rect(0, cy - h / 5, 3, 2 * (h / 5), 1, p.accent);
            int ink = selected ? p.trmAccentText() : over ? p.ink : p.muted;
            RtsIcons.draw(page.icon, named ? 18 : w / 2d, h / 2d, Math.min(21, h - 6), ink);
            if (named) {
                String name = page.label();
                int size = com.gtnhrts.client.RtsI18n.isChinese() && name.length() > 4 ? 10 : 12;
                label(name, 32, 0, w - 36, h, size, ink, selected, -1);
            }
            if (over) k.tooltip(page.label() + (unpin == null ? "" : zhEn(" · 右键取消钉选", " · Right-click to unpin")));
        }, mouse -> {
            if (mouse == 0) go.accept(page);
            if (mouse == 1 && unpin != null) unpin.run();
        });
    }

    void build(CommanderWidgets k, Consumer<Route> go, Runnable invalidate) {
        var b = k.body;
        var p = k.colors;
        int title = CraftingLayout.HEADER;
        var list = b.below(title + CommanderBounds.TOOL_GAP);
        int height = Math.max(44, list.h() / TOOLS.size());
        k.section(b);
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
                strong(tool.label(), size + 19, h / 2 - 20, w - size - 25, 21, 13, p.ink);
                text(hint(tool), size + 19, h / 2, w - size - 25, 19, 11, p.muted);
                if (over) k.tooltip(hint(tool));
            }, button -> {
                if (button == 0) go.accept(tool);
                if (button == 1) toggle(tool, invalidate);
            }));
            row.child(k.action(40, cell, (w, h, over) -> {
                if (pinned) CommanderSkin.tab(p, 2, 4, w - 4, h - 8, over, true);
                RtsIcons.draw(RtsIcons.Icon.PIN, w / 2d, h / 2d, 17, over || pinned ? p.accent : p.muted);
                    if (over) k.tooltip(pinned ? zhEn("取消钉选", "Unpin") : zhEn("钉选到侧栏", "Pin to sidebar"));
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
            case WORLD -> zhEn("投影建造、逐格拆除、扳手连接", "Projections, demolition and wrench");
            case BLUEPRINTS -> zhEn("保存、预览、放置建筑", "Capture, preview and place blueprints");
            case ORESIM -> zhEn("坐标寻路、矿脉、油田、地表石油", "Coordinates, veins, oilfields and surface oil");
            case SPECIAL -> zhEn("作物、养蜂、神秘时代、血魔法", "Crops, bees, Thaumcraft, Blood Magic");
            case TINKERS -> zhEn("造工具、换部件", "Assemble tools or replace parts");
            case AI -> zhEn("用对话下指令", "Give instructions in chat");
            default -> "";
        };
    }
}
