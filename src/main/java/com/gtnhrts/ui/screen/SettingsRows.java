package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.value.BoolValue;
import com.cleanroommc.modularui.value.DoubleValue;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.ToggleButton;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Builds only the visible category, or a cross-category search. Row values never enter the search index. */
final class SettingsRows {
    final CommanderWidgets k;
    final CommanderSettings owner;
    final RtsTheme.Palette p;
    final int width;
    final String query;
    final List<IWidget> rows = new ArrayList<>();
    final List<Runnable> defaults = new ArrayList<>();
    private String group = "", heading = "", previous = "";
    private String disabled = "";
    private boolean warning, readOnly;

    SettingsRows(CommanderSettings owner, CommanderWidgets k, int width, String query) {
        this.k = k;
        this.owner = owner;
        this.p = k.colors;
        this.width = width;
        this.query = query.strip().toLowerCase(Locale.ROOT);
    }

    void group(SettingsSectionId section) {
        group = RtsI18n.tr(section.titleKey, section.name());
        heading = disabled = "";
        warning = readOnly = false;
    }

    void heading(String name) { heading = name; }
    void disabled(String reason) { disabled = reason == null ? "" : reason; }
    void readOnly(boolean value) { readOnly = value; }
    void warning(boolean warn) { warning = warn; }
    boolean enabled() { return disabled.isEmpty(); }

    static String title(SettingsId id) { return RtsI18n.tr(id.labelKey, id.name()); }
    static String hint(SettingsId id) { return RtsI18n.tr(id.hintKey, ""); }

    static boolean matchesQuery(SettingsId id, String group, String heading, String label, String hint, String query) {
        String haystack = group + " " + heading + " " + id.name().replace('_', ' ') + " " + label + " " + hint;
        return haystack.toLowerCase(Locale.ROOT).contains(query)
                || com.gtnhrts.building.topdown.util.RtsPinyinSearch.matchesPinyin(label, query);
    }

    boolean accept(SettingsId id, String label, String hint) {
        String name = heading.isEmpty() || !query.isEmpty() ? group : heading;
        if (!query.isEmpty()) {
            if (!matchesQuery(id, group, heading, label, hint, query)) return false;
            if (!heading.isEmpty()) name += "  /  " + heading;
        }
        if (!name.equals(previous)) {
            String caption = name;
            rows.add(k.action(width, 24, (w,h,over) -> {
                strong(caption, 6, 0, w - 12, h, 11, p.muted);
                if (over && RtsTrueTypeFont.bold(11).width(caption) > w - 12) k.tooltip(caption);
            }, null));
            previous = name;
        }
        return true;
    }

    private record Label(String title, String note, String reason, boolean warn) {
        int height() { return note.isEmpty() ? 36 : 48; }
        boolean enabled() { return reason.isEmpty(); }
    }

    private Label label(SettingsId id, String note) {
        return new Label(title(id), note, disabled, warning);
    }

    private void label(Label l, int w, int h, boolean over, boolean changed) {
        int x = l.enabled() ? 10 : 16;
        int ink = l.enabled() ? p.ink : RtsTheme.withAlpha(p.muted, .62f);
        if (over && l.enabled()) rect(0, 2, w, h - 4, 5, CommanderSkin.hover(p));
        if (changed) rect(2, h / 2 - 2, 4, 4, 2, p.accent);
        text(l.title, x, l.note.isEmpty() ? 0 : 3, w - x - 4, l.note.isEmpty() ? h : 22, 13, ink);
        if (!l.note.isEmpty()) text(l.note, x, 23, w - x - 4, h - 27, 11,
                !l.enabled() ? ink : l.warn ? p.trmWarn() : p.muted);
        if (over) {
            if (!l.enabled()) k.tooltip(l.title + "\n" + l.reason);
            else if (RtsTrueTypeFont.regular(13).width(l.title) > w - x - 4
                    || RtsTrueTypeFont.regular(11).width(l.note) > w - x - 4)
                k.tooltip(l.title + (l.note.isEmpty() ? "" : "\n" + l.note));
        }
    }

    private void reset(Flow row, int h, boolean changed, Runnable restore, boolean active) {
        if (changed && !readOnly && query.isEmpty()) defaults.add(restore);
        row.child(k.action(26, h, (w, height, over) -> {
            if (!changed || !active || !(over || row.isHovering())) return;
            if (over) rect(1, height / 2 - 12, 24, 24, 5, p.hover);
            RtsIcons.draw(RtsIcons.Icon.RESUME, w / 2d, height / 2d, 14, over ? p.accent : p.muted);
            if (over) k.tooltip(zhEn("恢复默认值", "Restore default"));
        }, changed && active ? mouse -> { if (mouse == 0) { owner.changed(); restore.run(); } } : null));
        rows.add(row);
    }

    void toggle(SettingsId id, boolean def, BooleanSupplier get, Consumer<Boolean> set) {
        toggle(id, hint(id), def, get, set);
    }

    void toggle(SettingsId id, String note, boolean def, BooleanSupplier get, Consumer<Boolean> set) {
        var l = label(id, note);
        if (!accept(id, l.title, l.note)) return;
        boolean resettable = id.supportsDefaultReset();
        boolean changed = resettable && get.getAsBoolean() != def;
        int h = l.height(), w = width - 26;
        var row = Flow.row().size(width, h);
        var widget = new ToggleButton().size(w, h).invisible().value(new BoolValue.Dynamic(get, v -> {
            if (l.enabled() && get.getAsBoolean() != v) {
                if (resettable) owner.changed();
                set.accept(v);
            }
        }));
        widget.background((ctx,x,y,ww,hh,t) -> {
            boolean over = widget.isBelowMouse() && !k.ui.isPopupOpen();
            if (over && l.enabled()) rect(0, 2, ww, hh - 4, 5, CommanderSkin.hover(p));
            label(l, ww - 45, hh, over, changed);
            CommanderSkin.toggle(p, ww - 40, hh / 2d, get.getAsBoolean() ? 1 : 0, l.enabled());
        });
        row.child(widget);
        if (resettable) reset(row, h, changed, () -> set.accept(def), l.enabled());
        else rows.add(row);
    }

    /** Keep the presets together, even if the player has a separate row of custom palettes. */
    void themeChoice(SettingsId id, String[] labels, int selected, IntConsumer set) {
        var l = label(id, "");
        if (!accept(id, l.title, String.join(" ", labels))) return;
        boolean changed = selected != 0;
        var header = Flow.row().size(width, 26);
        header.child(k.action(width - 26, 26, (w, h, over) -> {
            if (!RtsTheme.isStoneborn()) {
                label(l, w, h, over, changed);
                return;
            }
            String state = CommanderSkin.usesStoneborn()
                    ? zhEn("原包生效", "Pack active") : zhEn("内置风格", "Built-in style");
            label(new Label(l.title + " · " + state, "", l.reason, l.warn), w, h, over, changed);
        }, null));
        reset(header, 26, changed, () -> set.accept(0), l.enabled());
        var font = RtsTrueTypeFont.regular(13);
        int widest = 0;
        for (var caption : labels) widest = Math.max(widest, (int) Math.ceil(font.width(caption)));
        int columns = Math.max(1, Math.min(RtsTheme.all().size(), width / (widest + 20)));
        for (int start = 0; start < labels.length; start += columns) {
            int count = Math.min(columns, labels.length - start);
            var row = Flow.row().size(width, 32);
            for (int slot = 0; slot < count; slot++) {
                int index = start + slot;
                int cell = (slot + 1) * width / count - slot * width / count;
                row.child(k.action(cell, 32, (w, h, over) -> {
                    boolean current = selected == index;
                    CommanderSkin.tab(p, 1, 2, w - 2, h - 4, over && l.enabled(), current);
                    int ink = !l.enabled() ? p.muted : current ? p.trmAccentText() : p.ink;
                    int size = font.width(labels[index]) <= w - 10 ? 13 : 11;
                    center(labels[index], 4, 0, w - 8, h, size, ink);
                    if (over) {
                        String tip = labels[index];
                        if (current && RtsTheme.isStoneborn()) {
                            tip += "\n" + (CommanderSkin.usesStoneborn()
                                    ? zhEn("已使用启用中的资源包。", "Using the enabled resource pack.")
                                    : zhEn("使用内置风格。切换主题不会下载资源包。",
                                            "Built-in style. Switching themes does not download a pack."));
                        }
                        k.tooltip(l.enabled() ? tip : l.reason);
                    }
                }, mouse -> {
                    if (mouse == 0 && l.enabled() && selected != index) { set.accept(index); owner.changed(); }
                }));
            }
            rows.add(row);
        }
    }

    void choice(SettingsId id, String[] labels, int selected, int def, IntConsumer set) {
        choice(id, hint(id), labels, selected, def, set);
    }

    void choice(SettingsId id, String note, String[] labels, int selected, int def, IntConsumer set) {
        var l = label(id, note);
        if (!accept(id, l.title, l.note)) return;
        boolean changed = def != selected;
        int avail = width - 26;
        int h = l.height(), control = Math.min(220, Math.max(120, avail / 2));
        boolean stacked = avail < 255 || control < labels.length * 45;
        int cw = (stacked ? avail : control) / labels.length;
        int lw = stacked ? avail : avail - cw * labels.length;
        if (stacked) rows.add(k.action(avail, h - 6, (w,hh,over) -> label(l, w, hh, over, changed), null));
        var row = Flow.row().size(width, stacked ? 32 : h);
        if (!stacked) row.child(k.action(lw, h, (w,hh,over) -> label(l, w, hh, over, changed), null));
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            row.child(k.action(cw, stacked ? 32 : h, (w,hh,over) -> {
                boolean current = selected == index;
                CommanderSkin.tab(p, 1, hh / 2 - 13, w - 2, 26, over && l.enabled(), current);
                center(labels[index], 2, 0, w - 4, hh, w < 75 ? 11 : 13, !l.enabled() ? p.muted : current ? p.trmAccentText() : p.ink);
                if (over) k.tooltip(l.enabled() ? labels[index] : l.reason);
            }, mouse -> {
                if (mouse == 0 && l.enabled() && selected != index) { set.accept(index); owner.changed(); }
            }));
        }
        reset(row, stacked ? 32 : h, changed, () -> set.accept(def), l.enabled());
    }

    void slider(SettingsId id, String hint, int min, int max, int def, IntSupplier get, IntConsumer set,
                IntFunction<String> format) {
        var l = label(id, hint);
        if (!accept(id, l.title, l.note)) return;
        int h = l.height(), cw = Math.min(220, Math.max(102, (width - 26) / 2)), lw = width - cw - 26;
        var row = Flow.row().size(width, h);
        row.child(k.action(lw, h, (w,hh,over) -> label(l, w, hh, over, get.getAsInt() != def), null));
        if (l.enabled()) {
            var slider = new SliderWidget().bounds(min, max).value(new DoubleValue.Dynamic(get::getAsInt, value -> {
                int next = Math.max(min, Math.min(max, (int)Math.round(value)));
                if (get.getAsInt() != next) { set.accept(next); owner.touchedSlider(); }
            })).size(cw - 48, h).sliderSize(8, 16).invisible();
            slider.background((ctx, x, y, w, hh, t) -> CommanderSkin.slider(p, 0, 0, w, hh,
                    (get.getAsInt() - min) / (double) Math.max(1, max - min), slider.isHovering()));
            // The skin draws the thumb and track together. Keep MUI's drag handling and bounds.
            slider.sliderTexture((ctx, x, y, w, hh, t) -> {});
            row.child(slider);
        }
        row.child(k.action(l.enabled() ? 48 : cw, h, (w,hh,over) -> {
            right(format.apply(get.getAsInt()), 0, 0, w - 5, hh, 13, l.enabled() ? p.ink : p.muted);
            if (over && !l.enabled()) k.tooltip(l.reason);
        }, null));
        reset(row, h, get.getAsInt() != def, () -> { set.accept(def); owner.touchedSlider(); owner.saveWidth(); }, l.enabled());
    }

    void number(SettingsId id, int value, int min, int max, int def, IntConsumer set) {
        stepper(id, value, min, max, def, set, Integer::toString, true);
    }

    void stepper(SettingsId id, int value, int min, int max, int def, IntConsumer set,
                 IntFunction<String> format, boolean editable) {
        var l = label(id, hint(id));
        if (!accept(id, l.title, l.note)) return;
        var row = Flow.row().size(width, l.height());
        int space = Math.min(130, Math.max(92, width / 3));
        row.child(k.action(width - space - 26, l.height(), (w,h,o) -> label(l,w,h,o,value != def), null));
        for (int i = -1; i <= 1; i++) {
            int delta = i;
            boolean valid = l.enabled() && (i == 0 || (i < 0 ? value > min : value < max));
            row.child(k.action(i == 0 ? space - 48 : 24, l.height(), (w,h,o) -> {
                if (valid && o && (delta != 0 || editable)) rect(0,h / 2 - 12,w,24,5,p.hover);
                if (delta == 0) center(format.apply(value), 0,0,w,h,13,valid ? p.ink : p.muted);
                else RtsIcons.draw(delta < 0 ? RtsIcons.Icon.MINUS : RtsIcons.Icon.PLUS,w / 2d,h / 2d,14,
                        valid ? p.accent : p.muted);
                if (o) k.tooltip(l.enabled() ? l.title + " · " + format.apply(min) + " – " + format.apply(max) : l.reason);
            }, mouse -> {
                if (mouse != 0 || !valid) return;
                if (delta == 0) { if (editable) owner.editNumber(id, value, min, max, set); }
                else { set.accept(value + delta); owner.changed(); }
            }));
        }
        reset(row,l.height(),value != def,() -> set.accept(def),l.enabled());
    }

    void link(SettingsId id, String detail, Runnable click) { link(id, title(id), hint(id), detail, click); }

    void link(SettingsId id, String title, String note, String detail, Runnable click) {
        var l = new Label(title, note, disabled, warning);
        if (!accept(id, title, note)) return;
        boolean active = l.enabled() && click != null;
        rows.add(k.action(width, l.height(), (w,h,over) -> {
            int right = active ? 23 : 8;
            int reserve = detail.isEmpty() ? 0 : Math.min(w * 2 / 5, (int) Math.ceil(RtsTrueTypeFont.regular(13).width(detail)) + 12);
            int space = w - reserve - right;
            label(l, space, h, over, false);
            right(detail, space, 0, reserve - 3, h, 13, l.warn ? p.trmWarn() : active ? p.accent : p.muted);
            if (active) RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, w - 11, h / 2d, 14, p.accent);
            if (over && l.enabled() && reserve > 0 && RtsTrueTypeFont.regular(13).width(detail) > reserve - 3)
                k.tooltip(title + "\n" + detail);
        }, active ? mouse -> { if (mouse == 0) click.run(); } : null));
    }
}
