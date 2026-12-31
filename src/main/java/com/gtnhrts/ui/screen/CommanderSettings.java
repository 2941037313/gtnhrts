package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.core.settings.SettingsSectionUiCatalog;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import org.lwjgl.input.Keyboard;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** One settings session per host. The builder and the main menu keep their own input/scroll state. */
final class CommanderSettings {
    private static final List<SettingsSectionId> GROUPS = SettingsSectionUiCatalog.registrations().stream()
            .map(r -> r.getValue().getSection()).toList();
    static final String SEARCH = "settings_search";
    private static final String EDIT = "settings_edit";
    private int page, revision;
    private boolean sliderDirty, orderPicker, flightZones;
    private ToolMaterialPicker picker;
    private ItemPriorityPage carriers;
    private LiquidWidgets.TextInput search;
    private LiquidWidgets ui;
    private long savedUntil;
    private String status = "";
    private String previousQuery = "";
    private Editor editor;
    private ActionConfirmation confirmation;
    boolean developer, previewHud;
    final SettingsServices services = new SettingsServices(this);

    private record Editor(SettingsId id, String initial, LiquidWidgets.TextInput[] fields,
                          boolean secret, Function<String,String> commit) {
        String text() {
            if (fields.length == 1) return fields[0].value;
            return String.join("\n", java.util.Arrays.stream(fields).map(f -> f.value).toList()).stripTrailing();
        }
    }
    private record View(int tab, int revision, String lang, ToolMaterialPicker picker, String selected, String query,
                        GtCraftTools tools, boolean hud, boolean locked, StorageScopeSwitch storage) {}

    Object view() {
        return new View(page, revision, RtsI18n.activeLanguageCode(), picker,
                picker == null ? "" : picker.selection(), picker == null ? query() : picker.query(),
                ProductionQueue.get().toolPreferences(),
                RtsConfig.showHud, RtsConfig.uiLayoutLocked,
                page == GROUPS.indexOf(SettingsSectionId.HELPERS) || !query().isEmpty() ? SettingsOptions.storageState() : null);
    }

    void open(SettingsSectionId section) {
        clearEditor();
        confirmation = null;
        developer = previewHud = flightZones = false;
        carriers = null;
        page = GROUPS.indexOf(section);
        clearSearch();
        revision++;
    }

    private String query() { return search == null ? "" : search.value.trim(); }

    private void clearSearch() {
        if (search != null) {
            search.value = "";
            search.syncCaret();
            search.allSelected = false;
        }
        if (ui != null) ui.setFocusedInputId(null);
    }

    void openCarriers() {
        if (ui != null) ui.setFocusedInputId(null);
        carriers = new ItemPriorityPage(false);
        revision++;
    }

    void openBackpacks() {
        if (ui != null) ui.setFocusedInputId(null);
        carriers = new ItemPriorityPage(true);
        revision++;
    }

    void openNoFlyZones() {
        if (ui != null) ui.setFocusedInputId(null);
        flightZones = true;
        revision++;
    }

    void openPicker(ToolMaterialPicker picker) {
        this.picker = picker;
        orderPicker = true;
    }

    void chooseTool(GtCraftTools.Role role) {
        picker = new ToolMaterialPicker(role, false, material -> {
            if (material == null) return true;
            boolean success = ProductionQueue.get().setToolPreference(role, material);
            if (success) changed();
            return success;
        });
        orderPicker = false;
        ui.setFocusedInputId(null);
    }

    void closePicker() {
        if (picker != null) picker.finish(null);
        picker = null;
        orderPicker = false;
        if (ui != null && ToolMaterialPicker.SEARCH_ID.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
    }

    CommanderBounds modalBounds(int w, int h) {
        if (picker != null) return picker.bounds(w, h);
        if (confirmation != null) return confirmation.bounds(w,h);
        if (editor != null) {
            int width = Math.min(460, w - 20);
            int height = Math.min(h - 16, editor.fields.length == 1 ? 164 : 258);
            return new CommanderBounds((w - width) / 2, (h - height) / 2, width, height);
        }
        return flightZones ? NoFlyZonePage.bounds(w,h) : bounds(w,h);
    }

    static CommanderBounds bounds(int w, int h) {
        if (w < 560) return new CommanderBounds(0, 0, w, h);
        int width = Math.min(720, w - 20), height = Math.min(480, h - 20);
        return new CommanderBounds((w - width) / 2, (h - height) / 2, width, height);
    }

    void invalidate() { revision++; }
    void changed() {
        revision++;
        message(zhEn("已保存", "Saved"));
    }

    void message(String result) {
        status = result;
        savedUntil = System.currentTimeMillis() + 2300;
    }

    void touchedSlider() { sliderDirty = true; }

    void saveWidth() {
        if (!sliderDirty) return;
        sliderDirty = false;
        RtsConfig.save();
        RtsClientUiStateStore.cache().flushIfDirty();
        changed();
    }

    boolean canDismissOutside() { return confirmation == null && editor == null && picker == null && carriers == null; }

    void finish() {
        carriers = null;
        saveWidth();
        closePicker();
        clearEditor();
        confirmation = null;
        if (ui != null && SEARCH.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
    }

    void confirm(String title, String message, String action, Runnable accept) {
        ui.setFocusedInputId(null);
        confirmation = new ActionConfirmation(title, message, action, true, accept);
        revision++;
    }

    void editNumber(SettingsId id, int value, int min, int max, IntConsumer set) {
        edit(id, Integer.toString(value), false, 10, s -> {
            try {
                int n = Integer.parseInt(s.trim());
                if (n >= min && n <= max) {
                    set.accept(n);
                    return "";
                }
            } catch (NumberFormatException ignored) {}
            return zhEn("请输入整数 ", "Enter a whole number from ") + min + " – " + max;
        });
    }

    void edit(SettingsId id, String value, boolean secret, int length, Function<String,String> commit) {
        var fields = new LiquidWidgets.TextInput[id == SettingsId.AI_PROMPT ? 4 : 1];
        String[] lines = value.split("\\R", fields.length);
        for (int i = 0; i < fields.length; i++) {
            var field = ui.registerInput(EDIT + i, "", "", length);
            field.value = i < lines.length ? lines[i] : "";
            field.syncCaret();
            field.password = secret;
            field.imeEnabled = !secret && (id == SettingsId.AI_PROMPT || id == SettingsId.AI_MODEL || id == SettingsId.NO_FLY_ZONES);
            field.allSelected = fields.length == 1;
            int next = i + 1;
            field.onEnter = () -> {
                if (next == fields.length) commitEdit();
                else ui.setFocusedInputId(fields[next].id);
            };
            fields[i] = field;
        }
        editor = new Editor(id, value, fields, secret, commit);
        status = "";
        ui.setFocusedInputId(fields[0].id);
        revision++;
    }

    private void commitEdit() {
        if (editor == null) return;
        String result = editor.commit.apply(editor.text());
        if (!result.isEmpty()) { message(result); return; }
        clearEditor();
        changed();
    }

    private void clearEditor() {
        if (editor == null) return;
        ui.setFocusedInputId(null);
        for (var field : editor.fields) {
            field.onEnter = null;
            field.value = "";
            field.syncCaret();
            field.password = true;
        }
        editor = null;
        status = "";
        revision++;
    }

    private void back(Runnable close) {
        if (confirmation != null) { confirmation = null; revision++; return; }
        if (editor != null) {
            if (editor.text().equals(editor.initial)) clearEditor();
            else confirm(zhEn("放弃更改？", "Discard changes?"), SettingsRows.title(editor.id),
                    zhEn("放弃更改", "Discard changes"), this::clearEditor);
            return;
        }
        if (picker != null) { if (orderPicker) close.run(); else closePicker(); return; }
        if (flightZones) { flightZones = false; revision++; return; }
        if (carriers != null) {
            if (!carriers.back()) carriers = null;
            revision++;
            return;
        }
        if (!query().isEmpty()) { clearSearch(); return; }
        close.run();
    }

    void handleKey(LiquidWidgets ui, char c, int key, boolean ctrl, Runnable close) {
        if (ui != null && ui.isPopupOpen()) { if (key == Keyboard.KEY_ESCAPE) ui.handleEscape(); else ui.handleKeyTyped(c, key, ctrl); return; }
        if (key == Keyboard.KEY_ESCAPE) {
            if (ui != null && ui.hasFocusedInput() && (editor != null || query().isEmpty() && picker == null)) {
                ui.setFocusedInputId(null);
            } else back(close);
        } else if (ui != null && confirmation == null) {
            if (!flightZones && carriers == null && ctrl && key == Keyboard.KEY_F && picker == null && editor == null) {
                ui.setFocusedInputId(SEARCH);
                if (search != null) search.allSelected = true;
            } else if (ui.hasFocusedInput()) ui.handleKeyTyped(c, key, ctrl);
        }
    }

    private static Icon icon(SettingsSectionId section) {
        return switch (section) {
            case DISPLAY -> Icon.PALETTE;
            case ANIMATION -> Icon.EYE;
            case HUD -> Icon.ISLAND;
            case CRAFT -> Icon.CRAFTING;
            case MOVEMENT -> Icon.ROUTE;
            case CONTROLS -> Icon.CUBE_3D;
            case HELPERS -> Icon.STORAGE;
            case SOUND -> Icon.SPEAKER;
            case KEYS -> Icon.KEYBOARD;
            case AI -> Icon.AI_SPARK;
            case SERVER -> Icon.SERVER;
            case ABOUT -> Icon.INFO;
        };
    }

    void build(CommanderWidgets k, Consumer<String> toast, Runnable close) {
        ui = k.ui;
        if (picker != null) {
            picker.build(k, toast, orderPicker ? close : this::closePicker);
            return;
        }
        if (confirmation != null || editor != null) { dialog(k, close); return; }
        if (carriers != null) {
            carriers.build(this, k, () -> back(close), toast);
            return;
        }
        if (flightZones) {
            NoFlyZonePage.build(this, k, () -> back(close));
            return;
        }
        search = ui.registerInput(SEARCH, "", zhEn("搜索设置", "Search settings"), 64);
        String query = query();
        var p = k.colors;
        boolean narrow = k.window.w() < 520;
        var header = k.header.inset(k.pad, 0);
        int rail = narrow ? 40 : k.window.w() < 605 ? 124 : 148;
        int title = narrow ? Math.min(90, header.w() / 4) : rail;
        // The 32px gear has four transparent rows on each side of its 24px silhouette.
        boolean badge = title >= 108;
        if (badge) k.paint(header.left(34), (w,h,o) -> com.gtnhrts.ui.glass.RtsBadges.drawFit(
                com.gtnhrts.ui.glass.RtsBadges.Badge.SETTINGS_HEADER, w / 2d, h / 2d, w, 32, k.colors.accent));
        k.title(header.left(title - 4).after(badge ? 38 : 0), zhEn("设置", "Settings"));
        k.content(header.after(title + 4).before(narrow ? 36 : 118).inset(0, 3), (x,y,w,h,mx,my) ->
                ui.drawTextInput(null, search, x,y,w,h));
        k.icon(header.right(28), Icon.CLOSE, zhEn("关闭", "Close"), close);
        if (!narrow) k.paint(header.before(32).right(84), (w,h,over) -> saved(k,w,h,over));

        var nav = k.body.left(rail);
        var list = k.body.after(rail + 8);
        var foot = list.bottom(30);
        var content = list.above(34);
        k.paint(nav.after(rail - 1), (w,h,o) -> rect(0,0,1,h,0,p.trmHairline()));
        String railId = "settings_rail";
        if (ui.getScrollOffset(railId) == 0 && page * 32 + 32 > nav.h())
            ui.setScrollOffset(railId, (page + 1) * 32 - nav.h());
        k.list(railId, nav, GROUPS.size(), index -> {
            var section = GROUPS.get(index);
            var name = RtsI18n.tr(section.titleKey, section.name());
            int rowWidth = nav.w() - 9;
            return k.action(rowWidth,32,(w,h,o) -> {
                boolean selected = index == page && query.isEmpty();
                if (selected) CommanderSkin.selected(p,0,1,w,h - 2,o,false);
                else if (o) rect(0,1,w,h - 2,5,CommanderSkin.hover(p));
                int color = selected ? p.accent : p.ink;
                RtsIcons.drawDual(icon(section), narrow ? w / 2d : 17, h / 2d, 16, selected ? p.accent : p.muted,
                        selected ? p.ink : p.trmAccentText());
                if (!narrow) text(name, 30, 0,w - 32,h,13,color);
                if (o && (narrow || RtsTrueTypeFont.regular(13).width(name) > w - 32)) k.tooltip(name);
            }, mouse -> {
                if (mouse != 0) return;
                previewHud = false;
                page = index;
                clearSearch();
                revision++;
            });
        });

        SettingsRows r = new SettingsRows(this, k, content.w() - 9, query);
        for (var group : GROUPS) {
            if (!query.isEmpty() || group == GROUPS.get(page)) {
                r.group(group);
                SettingsOptions.build(r, group, toast);
            }
        }
        if (r.rows.isEmpty()) {
            k.paint(content, (w,h,o) -> center(zhEn("没有找到相关设置", "No matching settings"),0,0,w,h,13,p.muted));
        }
        if (!query.equals(previousQuery)) ui.setScrollOffset("settings_results", 0);
        previousQuery = query;
        k.list(query.isEmpty() ? "settings_group_" + page : "settings_results", content, r.rows.size(), r.rows::get);
        k.paint(foot.top(1), (w,h,o) -> rect(0,0,w,1,0,p.trmHairline()));
        if (narrow || !status.isEmpty()) k.paint(foot.before(172), (w,h,o) -> {
            if (narrow || !status.equals(zhEn("已保存", "Saved"))) saved(k,w,h,o);
        });
        if (query.isEmpty()) {
            var group = GROUPS.get(page);
            String reset = zhEn("恢复本组默认", "Reset this group");
            if (!r.defaults.isEmpty() || group != SettingsSectionId.ABOUT && group != SettingsSectionId.KEYS)
                k.button(foot.right(159).below(3),reset,Icon.REFRESH,Style.TEXT,
                        r.defaults.isEmpty() ? zhEn("本组已是默认值", "Already at defaults") : null,
                        r.defaults.isEmpty() ? null : () -> confirm(reset,
                                RtsI18n.tr(group.titleKey, group.name()) + " · " + r.defaults.size() + zhEn(" 项", " settings"),
                                zhEn("恢复默认", "Restore defaults"), () -> { changed(); r.defaults.forEach(Runnable::run); }));
        } else k.button(foot.right(120).below(3),zhEn("清空搜索","Clear search"),Style.TEXT,this::clearSearch);
    }

    String currentMessage() {
        return savedUntil > System.currentTimeMillis() ? status : "";
    }

    private void saved(CommanderWidgets k, int w, int h, boolean over) {
        long left = savedUntil - System.currentTimeMillis();
        if (left <= 0 || status.isEmpty()) return;
        int ink = com.gtnhrts.ui.theme.RtsTheme.withAlpha(k.colors.trmOk(), Math.min(1, left / 350f));
        right(status,0,0,w - 5,h,11,ink);
        if (over) k.tooltip(status);
    }

    private void dialog(CommanderWidgets k, Runnable close) {
        var c = confirmation;
        if (c != null) {
            c.build(k, () -> back(close), () -> {
                if (confirmation != c) return;
                confirmation = null;
                revision++;
                c.accept().run();
            });
            return;
        }
        var e = editor;
        var head = k.header.inset(k.pad,0);
        k.title(head.before(32), e.id == SettingsId.NO_FLY_ZONES ? zhEn("重命名禁飞区", "Rename no-fly zone")
                : SettingsRows.title(e.id));
        k.icon(head.right(28),Icon.CLOSE,zhEn("返回","Back"),() -> back(close));
        var body = k.body;
        var bottom = body.bottom(28);
        var content = body.above(32);
        int step = Math.min(36, Math.max(20, (content.h() - 20) / e.fields.length));
        for (int i = 0; i < e.fields.length; i++) {
            var field = e.fields[i];
            var line = content.below(i * step).top(step - 2);
            k.content(line.before(e.secret ? 74 : 0), (x,y,w,h,mx,my) -> ui.drawTextInput(null,field,x,y,w,h));
            if (e.secret) k.button(line.right(70),field.password ? zhEn("显示","Show") : zhEn("隐藏","Hide"),Style.OUTLINE,() -> {
                field.password = !field.password;
                revision++;
            });
        }
        k.paint(content.bottom(20), (w,h,o) -> {
            text(status,2,0,w - 4,h,11,k.colors.trmWarn());
            if (o && !status.isBlank()) k.tooltip(status);
        });
        k.button(bottom.cell(0,2,6),zhEn("取消","Cancel"),Style.OUTLINE,() -> back(close));
        k.button(bottom.cell(1,2,6),zhEn("应用","Apply"),Style.PRIMARY,this::commitEdit);
    }
}
