package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.value.BoolValue;
import com.cleanroommc.modularui.value.DoubleValue;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.ToggleButton;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.island.RtsDynamicIsland;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StorageAccessConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** The HUD only has presentation options here. World clicks and machine rules belong to the work area. */
final class CommanderSettings {
    private int page;
    private boolean widthChanged;
    private ToolMaterialPicker picker;
    private boolean orderPicker;
    private record View(int tab, boolean combined, boolean hud, int style, ToolMaterialPicker picker, String query, GtCraftTools tools) {}

    Object view() { return new View(page, RtsConfig.uiCombinedTerminal, RtsConfig.showHud, RtsConfig.uiIslandStyle, picker,
            picker == null ? "" : picker.query(), ProductionQueue.get().toolPreferences()); }

    void openPicker(ToolMaterialPicker picker) {
        this.picker = picker;
        orderPicker = true;
    }

    void closePicker() {
        if (picker != null) picker.finish(null);
        picker = null;
        orderPicker = false;
    }

    CommanderBounds modalBounds(int w, int h) {
        return picker == null ? bounds(w, h) : picker.bounds(w, h);
    }

    static CommanderBounds bounds(int w, int h) {
        int width = Math.min(524, w - 24), height = Math.min(355, h - 24);
        return new CommanderBounds((w - width) / 2, (h - height) / 2, width, height);
    }

    void saveWidth() {
        if (widthChanged) {
            widthChanged = false;
            RtsConfig.save();
        }
    }

    void build(CommanderWidgets k, Consumer<String> toast, Runnable close, Runnable workArea) {
        if (picker != null) {
            picker.build(k, toast, orderPicker ? close : this::closePicker);
            return;
        }
        var head = k.header.inset(k.pad, 0);
        var size = Math.min(32, head.h());
        var left = head.w() < 390 ? 0 : 66;
        if (left > 0) k.title(head.left(left), zhEn("设置", "Settings"));
        k.tabs(head.after(left).before(size + 8), new String[]{
                zhEn("界面", "Display"), zhEn("任务提示", "HUD"), zhEn("自动化", "Automation")
        }, page, index -> page = index);
        k.icon(head.right(size), Icon.CLOSE, zhEn("关闭", "Close"), close);

        var cfg = RtsUiApi.config();
        var rows = new ArrayList<IWidget>();
        var b = k.body.inset(k.pad, 0);
        int w = b.w() - 9;
        int h = Math.max(32, Math.min(48, b.h() / 6));
        switch (page) {
            case 0 -> {
                rows.add(choice(k, w, h, zhEn("主题", "Theme"),
                        new String[]{zhEn("浅色", "Light"), zhEn("深色", "Dark")}, k.colors.dark ? 1 : 0,
                        i -> RtsTheme.select(i == 0 ? "trm-light" : "trm-dark")));
                rows.add(choice(k, w, h, zhEn("终端和样板", "Terminal and patterns"),
                        new String[]{zhEn("分开", "Separate"), zhEn("合并", "Combined")},
                        RtsConfig.uiCombinedTerminal ? 1 : 0, i -> {
                            if (RtsConfig.uiCombinedTerminal == (i == 1)) return;
                            RtsConfig.uiCombinedTerminal = i == 1;
                            RtsConfig.save();
                            toast.accept(i == 1 ? zhEn("终端包含样板，合成队列单独显示", "Patterns share the terminal. Queue has its own page.")
                                    : zhEn("终端单独显示，合成队列在样板页", "Queue is on the Patterns page."));
                        }));
                rows.add(widthSlider(k, w, h));
                rows.add(toggle(k,w,h,zhEn("显示 NEI 侧栏", "Show NEI sidebars"),
                        () -> RtsConfig.uiShowNeiSidebars, v -> { RtsConfig.uiShowNeiSidebars = v; RtsConfig.save(); }));
                rows.add(toggle(k,w,h,zhEn("显示寻路路线", "Show path"), () -> RtsConfig.renderPath, cfg::setRenderPath));
                rows.add(toggle(k,w,h,zhEn("显示工作区边界", "Show work area boundaries"),
                        () -> RtsConfig.showAccessOverlay, v -> { RtsConfig.showAccessOverlay = v; RtsConfig.save(); }));
            }
            case 1 -> {
                rows.add(toggle(k,w,h,zhEn("显示任务浮窗", "Show task HUD"),
                        () -> RtsConfig.showHud, cfg::setShowHud));
                if (RtsConfig.showHud) hud(k, w, h, rows, toast);
            }
            case 2 -> {
                if (workArea != null) rows.add(k.action(w, h, (width, height, over) -> {
                    if (over) rect(0, 2, width, height - 4, 4, k.colors.hover);
                    var range = StorageAccessConfig.get().workChunks();
                    text(zhEn("工作范围", "Work area"), 5, 0, 92, height, 13, k.colors.ink);
                    String detail = range.usesClaims() ? zhEn("本队认领 ", "Team claims ") + range.size() + zhEn(" 区块", " chunks")
                            : range.productionOrigin() != null ? zhEn("开工位置 ", "Order origin ") + range.productionOrigin()
                            : zhEn("跟随玩家 ", "Follow ") + range.followRange().dimensions();
                    right(detail + "  ›", 98, 0, width - 108, height, 13, k.colors.accent);
                    if (over) k.tooltip(range.productionOrigin() != null ? zhEn("本轮生产结束后重新跟随玩家",
                            "Follows the player again after production") : zhEn("选择跟随玩家或使用本队认领的区块",
                            "Follow the player or use your team’s claims"));
                }, mouse -> { if (mouse == 0) workArea.run(); }));
                rows.add(toggle(k,w,h,zhEn("强制使用样板", "Require patterns"),
                        zhEn("本单手选优先，其次用样板。开启后不自动找配方。", "Order choices override patterns. Turn on to block automatic recipes."),
                        () -> RtsConfig.requirePatterns, required -> {
                            RtsConfig.requirePatterns = required;
                            RtsConfig.save();
                            ProductionQueue.get().setRequirePatterns(required);
                            RtsUiApi.crafting().requestQueuePreview();
                            toast.accept(required
                                    ? zhEn("缺少样板时请手选配方，已有库存照常使用", "Pick recipes for missing patterns. Stock is still used.")
                                    : zhEn("手选优先于样板，两者都没有时自动选配方", "Order choices override patterns. Auto-select if neither exists."));
                        }));
                rows.add(toggle(k,w,h,zhEn("一并保存手选子配方", "Save manually selected subrecipes"),
                        zhEn("只包含这条分支里手选的做法。关闭后只存当前配方。", "Include hand-picked inputs on this branch. Off saves only this recipe."),
                        () -> RtsConfig.saveManualSubpatterns, v -> { RtsConfig.saveManualSubpatterns = v; RtsConfig.save(); }));
                rows.add(toggle(k,w,h,zhEn("开工时保存手选成品配方", "Save chosen output on start"),
                        zhEn("只存打开合成树前选定的成品配方。“只用这次”不会保存。", "Only save the output chosen before opening the tree. This order stays temporary."),
                        () -> RtsConfig.autoSaveManualTreePatternOnStart, v -> { RtsConfig.autoSaveManualTreePatternOnStart = v; RtsConfig.save(); }));
                rows.add(toggle(k,w,h,zhEn("寻路时疾跑", "Sprint while moving"),
                        () -> RtsConfig.allowSprint, cfg::setAllowSprint));
                rows.add(toggle(k,w,h,zhEn("自动起飞", "Take off automatically"),
                        () -> RtsConfig.autoTakeoff, cfg::setAutoTakeoff));
                rows.add(toggle(k,w,h,zhEn("允许自动转动视角", "Allow automatic camera movement"),
                        () -> RtsConfig.automationCamera, cfg::setAutomationCamera));
                toolSettings(k, w, h, rows, toast);
            }
        }
        k.list(b, rows.size(), rows::get);
    }

    private void toolSettings(CommanderWidgets k, int w, int h, List<IWidget> rows, Consumer<String> toast) {
        var queue = ProductionQueue.get();
        if (java.util.Arrays.stream(GtCraftTools.Role.values()).noneMatch(role -> queue.toolPreferences().get(role) != null)) return;
        rows.add(k.action(w, h, (width, height, over) -> strong(zhEn("工具材料", "Tool materials"),
                5, 0, width - 10, height, 13, k.colors.ink), null));
        for (var role : GtCraftTools.Role.values()) {
            String material = queue.toolPreferences().get(role);
            if (material == null) continue;
            String label = role.title() + " · " + ToolMaterialPicker.name(material);
            rows.add(Flow.row().size(w, h).childPadding(4)
                    .child(k.action(w - 78, h, (width, height, over) -> {
                        if (over) rect(0, 2, width, height - 4, 4, k.colors.hover);
                        text(label, 5, 0, width - 71, height, 13, k.colors.ink);
                        right(zhEn("更改", "Change"), width - 66, 0, 62, height, 13, k.colors.accent);
                    }, mouse -> {
                        if (mouse == 0) picker = new ToolMaterialPicker(role, false,
                                selected -> selected == null || queue.setToolPreference(role, selected));
                    }))
                    .child(k.action(74, h, (width, height, over) -> {
                        if (over) rect(0, 2, width, height - 4, 4, k.colors.hover);
                        center(zhEn("清除", "Clear"), 0, 0, width, height, 13, k.colors.ink);
                    }, mouse -> {
                        if (mouse == 0 && !queue.setToolPreference(role, null))
                            toast.accept(zhEn("无法保存更改，请重试。", "Could not save. Try again."));
                    })));
        }
    }

    private void hud(CommanderWidgets k, int w, int h, List<IWidget> rows, Consumer<String> toast) {
        int[] styles = {RtsDynamicIsland.STYLE_LIQUID_GLASS, RtsDynamicIsland.STYLE_PILL,
                RtsDynamicIsland.STYLE_COMPACT, RtsDynamicIsland.STYLE_BOUNCE, RtsDynamicIsland.STYLE_MUSIC_CAPSULE};
        String[] labels = {zhEn("玻璃", "Glass"), zhEn("经典", "Classic"), zhEn("紧凑", "Compact"),
                zhEn("回弹", "Bounce"), zhEn("音乐", "Music")};
        int active = 0;
        for (int i = 0; i < styles.length; i++) if (RtsConfig.uiIslandStyle == styles[i]) active = i;
        rows.add(choice(k, w, h, "", labels, active, i -> {
            MuoniumIslandBridge.setIslandStyle(styles[i]);
            MuoniumIslandBridge.publishNotice(zhEn("提示样式", "HUD style"), labels[i], "info");
        }));
        rows.add(toggle(k,w,h,zhEn("空闲时轮流显示状态和队列", "Rotate status and queue when idle"),
                () -> RtsConfig.uiIslandRotate, v -> { RtsConfig.uiIslandRotate = v; RtsConfig.save(); }));
        int half = (w - 6) / 2;
        rows.add(Flow.row().size(w, h).childPadding(6)
                .child(toggle(k,half,h,zhEn("显示帧率", "Show FPS"),
                        () -> RtsConfig.uiIslandShowFps, v -> { RtsConfig.uiIslandShowFps = v; RtsConfig.save(); }))
                .child(toggle(k,half,h,zhEn("显示延迟", "Show ping"),
                        () -> RtsConfig.uiIslandShowPing, v -> { RtsConfig.uiIslandShowPing = v; RtsConfig.save(); })));
        rows.add(toggle(k,w,h,zhEn("显示时钟", "Show clock"),
                () -> RtsConfig.uiIslandShowClock, v -> { RtsConfig.uiIslandShowClock = v; RtsConfig.save(); }));
        String preview = zhEn("预览提示", "Preview notification");
        rows.add(k.action(w, h, (width,height,over) -> {
            if (over) rect(0,2,width,height - 4,4,k.colors.hover);
            center(preview,0,0,width,height,13,k.colors.accent);
            if (over) k.tooltip(zhEn("任务浮窗会避开小地图和坐标", "The task HUD leaves the minimap and coordinates clear"));
        }, button -> {
            if (button != 0) return;
            MuoniumIslandBridge.publishNotice(zhEn("任务提示", "Notifications"), preview, "ok");
            if (toast != null) toast.accept(preview);
        }));
    }

    private IWidget widthSlider(CommanderWidgets k, int w, int h) {
        if (RtsConfig.uiLayoutLocked) return k.action(w, h, (width, height, over) -> {
            text(zhEn("窗口宽度", "Width") + "  " + RtsConfig.uiCommanderWidthPercent + "%",
                    5, 0, width / 2, height, 13, k.colors.ink);
            CommanderWidgets.right(zhEn("布局已锁定", "Layout locked"), width / 2, 0, width / 2 - 7, height, 12, k.colors.muted);
            if (over) k.tooltip(zhEn("点击主窗口顶部的锁解锁", "Use the lock in the main window to unlock"));
        }, null);
        int label = Math.min(138, w / 2);
        var line = Flow.row().size(w,h);
        line.child(new Widget<>().size(label,h).invisible().background((ctx,x,y,width,height,theme) ->
                text(zhEn("窗口宽度", "Width") + "  " + RtsConfig.uiCommanderWidthPercent + "%",
                        5,0,width - 8,height,13,k.colors.ink)));
        SliderWidget slider = new SliderWidget().bounds(CommanderLayout.MIN_WIDTH_PERCENT, CommanderLayout.MAX_WIDTH_PERCENT)
                .value(new DoubleValue.Dynamic(() -> RtsConfig.uiCommanderWidthPercent, value -> {
                    int width = CommanderLayout.clampWidthPercent((int) Math.round(value));
                    if (width != RtsConfig.uiCommanderWidthPercent) {
                        RtsConfig.uiCommanderWidthPercent = width;
                        widthChanged = true;
                    }
                })).size(w - label - 6,h).sliderSize(13,17).invisible();
        slider.background((ctx,x,y,width,height,theme) -> {
            rect(0,height / 2 - 2,width,4,2,k.colors.border);
            rect(0,height / 2 - 2,slider.valueToPos(RtsConfig.uiCommanderWidthPercent) + 6,4,2,k.colors.accent);
        });
        slider.sliderTexture((ctx,x,y,width,height,theme) -> rect(x,y,width,height,6,k.colors.accent));
        return line.child(slider);
    }

    private IWidget toggle(CommanderWidgets k, int w, int h, String text, BooleanSupplier get, Consumer<Boolean> set) {
        return toggle(k, w, h, text, "", get, set);
    }

    private IWidget toggle(CommanderWidgets k, int w, int h, String text, String hint, BooleanSupplier get, Consumer<Boolean> set) {
        var button = new ToggleButton().size(w, h).invisible().value(new BoolValue.Dynamic(get, set::accept));
        button.background((ctx,x,y,width,height,theme) -> {
            var p = k.colors;
            boolean on = get.getAsBoolean(), over = button.isBelowMouse();
            if (over) rect(0,2,width,height - 4,4,p.hover);
            if (hint.isEmpty()) CommanderWidgets.text(text, 5, 0, width - 54, height, 13, p.ink);
            else {
                CommanderWidgets.text(text, 5, 1, width - 54, height / 2, 13, p.ink);
                CommanderWidgets.text(hint, 5, height / 2, width - 54, height / 2 - 1, 11, p.muted);
            }
            rect(width - 40,height / 2 - 9,35,18,9,on ? p.accent : p.border);
            rect(width - (on ? 21 : 38),height / 2 - 7,14,14,7,on ? p.onAccent() : p.muted);
            if (over) {
                if (hint.isEmpty()) k.tooltip(text + (on ? zhEn(" · 已开启", " · On") : zhEn(" · 已关闭", " · Off")));
                else if (RtsTrueTypeFont.regular(13).width(text) > width - 54
                        || RtsTrueTypeFont.regular(11).width(hint) > width - 54) k.tooltip(text + "\n" + hint);
            }
        });
        return button;
    }

    private IWidget choice(CommanderWidgets k, int w, int h, String name,
                           String[] labels, int active, IntConsumer set) {
        var row = Flow.row().size(w,h);
        int label = name.isBlank() ? 0 : w / 2;
        if (label > 0) row.child(new Widget<>().size(label,h).invisible().background((ctx,x,y,width,height,theme) ->
                text(name, 5,0,width - 10,height,13,k.colors.ink)));
        for (int i = 0; i < labels.length; i++) {
            int option = i;
            row.child(k.action((w - label) / labels.length,h,(width,height,over) -> {
                boolean selected = option == active;
                if (over || selected) rect(1,4,width-2,height-8,5,selected ? k.colors.trmAccentSoft() : k.colors.hover);
                center(labels[option],1,0,width-2,height,13,selected ? k.colors.accent : k.colors.ink);
                if (over) k.tooltip(labels[option]);
            }, mouse -> { if (mouse == 0 && active != option) set.accept(option); }));
        }
        return row;
    }
}
