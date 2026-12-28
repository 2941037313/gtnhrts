package com.gtnhrts.rts.ui.page.settings;

import static com.gtnhrts.rts.ui.core.theme.ThemeKeys.*;

import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.commander.CommanderPage.PageFrame;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.core.runtime.InputRouter;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.lwjgl.input.Keyboard;

/** Local navigation and filtering only. No editable controls until the host exposes settings commands. */
final class SettingsBrowser implements InputConsumer {
    private static final String KEY = "rts.ui.settings.";
    private static final String ORIGINAL = KEY + "original.";
    private record Group(String title, List<String> names) {
        Group(String id, String names) { this(ORIGINAL + "group." + id, List.of(names.split(" "))); }
        Group(String tab) { this(KEY + "tab." + tab, List.of()); }
    }
    private static final List<Group> GROUPS = List.of(
            new Group("config"), new Group("modules"), new Group("export"),
            new Group("display", "theme ui_scale density panel_width layout_lock combined_terminal nei_sidebars builder_nei ui_animations"),
            new Group("animation", "render_path access_overlay player_status_overlay inventory_button puzzle_hints preview_mode effect_mode range_destroy_skeleton"),
            new Group("hud", "show_hud hud_style hud_preview hud_rotate hud_fps hud_ping hud_clock show_storage_ready_popup show_workflow_panel"),
            new Group("craft", "pattern_policy durability materials"),
            new Group("movement", "sprint takeoff auto_camera free_look path_break path_place keep_mining auto_sleep"),
            new Group("controls", "pan_drag_sensitivity rotate_view_sensitivity keyboard_move_sensitivity wheel_zoom_sensitivity "
                    + "invert_pan_x invert_pan_y start_camera_at_head smooth_camera keyboard_batch_confirm damage_auto_return tool_protection"),
            new Group("helpers", "only_listed_storage container_overlay return_borrowed_tools tool_return_list store_byproducts "
                    + "auto_store shift_import storage_auto_refresh storage_refresh_quiet bd_network placed_recovery"),
            new Group("sound", "rts_sounds placement_sounds break_sounds damage_sound block_sounds_per_tick"),
            new Group("keys", "main_keys build_keys controls_link"),
            new Group("ai", "ai_enabled ai_preset ai_url ai_key ai_model ai_rounds ai_prompt local_server local_mcp local_port local_token test_connection"),
            new Group("server", "survival team radius blueprints blueprint_limit plugin_link mine_width mine_height mine_depth mine_volume mine_targets mine_tier developer"),
            new Group("about", "version logs config tips github discord qq credits"));
    private static final List<String> TABS = GROUPS.stream().map(Group::title).toList();
    private record Row(String label, String value, String color) {}
    private final SettingsPage page;
    private int tab, railFirst, first, railCount, capacity, rowCount;
    private Rect rail, search, clear, list, themeButton, neiButton;
    private double pitch;
    private String query = "";
    private boolean focused;

    SettingsBrowser(SettingsPage page) { this.page = page; }
    static List<String> tabs() { return TABS; }
    int activeTab() { return tab; }
    void reset() { focused = false; query = ""; first = railFirst = tab = 0; rail = search = clear = list = themeButton = neiButton = null; }
    void select(int index) {
        tab = clamp(index, TABS.size() - 1);
        railFirst = Math.min(tab, Math.max(railFirst, tab + 1 - Math.max(1, railCount)));
        query = "";
        first = 0;
        focused = false;
    }
    private static int clamp(int n, int max) { return Math.max(0, Math.min(n, max)); }
    private List<Row> rows() {
        List<Row> rows = new ArrayList<>();
        String filter = query.strip().toLowerCase(Locale.ROOT);
        for (int i = 0; i < GROUPS.size(); i++) {
            if (i != tab && filter.isEmpty()) continue;
            Group group = GROUPS.get(i);
            int from = rows.size();
            switch (i) {
                case 0 -> {
                    for (ConfigRow row : page.config().rows()) {
                        String value = row.type() == ConfigType.SECRET ? (row.secretConfigured() ? "***" : KEY + "secret.unset")
                                : String.valueOf(row.value());
                        rows.add(new Row(row.labelKey() + (row.restartRequired() ? " *" : ""), value,
                                row.error().isEmpty() ? TEXT : DANGER));
                    }
                }
                case 1 -> {
                    for (ModuleRow row : page.modules().rows()) {
                        rows.add(new Row(row.nameKey() + "  " + row.version(), KEY + "status." + row.state().name()
                                + (row.reasonCode().isEmpty() ? "" : "  " + row.reasonCode()), row.state() == ModuleState.ENABLED ? OK : WARN));
                    }
                }
                case 2 -> {
                    for (ExportRow row : page.export().preview().rows()) {
                        rows.add(new Row(KEY + "export." + row.kind(), (row.selected() ? "[x]  " : "[ ]  ") + row.size() + " B", TEXT_MUTED));
                    }
                }
                default -> {
                    for (String name : group.names()) rows.add(new Row(ORIGINAL + name, KEY + "unavailable", TEXT_MUTED));
                }
            }
            if (!filter.isEmpty() && !matches(group.title(), filter)) {
                rows.subList(from, rows.size()).removeIf(row -> !matches(row.label(), filter));
            }
        }
        return rows;
    }
    private boolean matches(String key, String filter) {
        return page.translate(key).toLowerCase(Locale.ROOT).contains(filter) || key.substring(key.lastIndexOf('.') + 1)
                .toLowerCase(Locale.ROOT).contains(filter);
    }
    void render(Canvas2D c, PageFrame f) {
        themeButton = neiButton = null;
        Rect b = f.bounds();
        if (b.w() < 120 || b.h() < 90) { rail = search = clear = list = null; return; }
        double rw = Math.min(148, Math.floor(b.w() * .26));
        pitch = Math.max(b.h() < 320 ? 23 : 30, Math.ceil(16 * f.theme().metric(FONT_SCALE)));
        rail = new Rect(b.x(), b.y(), rw, b.h());
        Rect panel = new Rect(b.x() + rw + 8, b.y(), b.w() - rw - 8, b.h());
        c.fillRoundRect(rail, f.theme().argb(BG_PANEL), 8);
        c.fillRoundRect(panel, f.theme().argb(BG_PANEL), 8);
        railCount = (int) ((rail.h() - 12) / pitch);
        railFirst = clamp(railFirst, TABS.size() - railCount);
        for (int i = railFirst; i < Math.min(TABS.size(), railFirst + railCount); i++) {
            boolean selected = query.isBlank() && i == tab;
            Rect cell = new Rect(rail.x() + 5, rail.y() + 6 + (i - railFirst) * pitch, rw - 12, pitch - 2);
            if (selected) c.fillRoundRect(cell, f.theme().argb(BG_PANEL_ALT), 5);
            label(c, f, cell, TABS.get(i), selected ? ACCENT : TEXT, TextAlign.LEFT);
        }
        scrollBar(c, f, rail, railFirst, railCount, TABS.size());
        boolean filtered = !query.isBlank();
        double x = panel.x() + 8, y = panel.y() + 7, width = panel.w() - 16;
        double heading = Math.min(148, width * .36);
        label(c, f, new Rect(x, y, heading, 23), filtered ? KEY + "results" : TABS.get(tab), ACCENT, TextAlign.LEFT);
        search = new Rect(x + heading, y, width - heading, 23);
        c.fillRoundRect(search, f.theme().argb(BG_PANEL_ALT), 5);
        c.strokeRoundRect(search, f.theme().argb(focused ? FOCUS : BORDER), 1, 5);
        label(c, f, search, query.isEmpty() && !focused ? KEY + "search" : query + (focused ? "|" : ""),
                focused ? TEXT : TEXT_MUTED, TextAlign.LEFT);
        list = new Rect(x, y + 29, width, b.h() - 67);
        List<Row> rows = rows();
        rowCount = rows.size();
        capacity = (int) (list.h() / pitch);
        first = clamp(first, rowCount - capacity);
        if (rows.isEmpty()) label(c, f, list, filtered ? KEY + "noResults" : KEY + "empty", TEXT_MUTED, TextAlign.CENTER);
        for (int i = first; i < Math.min(first + capacity, rowCount); i++) {
            Row row = rows.get(i);
            double top = list.y() + (i - first) * pitch;
            double valueWidth = Math.min(220, width * .38);
            Rect value = new Rect(x + width - valueWidth - 6, top + 2, valueWidth, pitch - 5);
            label(c, f, new Rect(x, top, width - valueWidth - 8, pitch), row.label(), TEXT, TextAlign.LEFT);
            c.fillRoundRect(value, f.theme().argb(BG_PANEL_ALT), 5);
            if (row.label().equals(ORIGINAL + "theme")) {
                themeButton = value;
                String palette = switch (f.theme().id()) {
                    case "clear", "stoneborn", "cozy" -> f.theme().id();
                    default -> "classic";
                };
                c.strokeRoundRect(value, f.theme().argb(ACCENT), 1, 5);
                label(c, f, value, KEY + "palette." + palette, ACCENT, TextAlign.CENTER);
            } else if (page.hasNei() && row.label().equals(ORIGINAL + "nei_sidebars")) {
                neiButton = value;
                c.strokeRoundRect(value, f.theme().argb(ACCENT), 1, 5);
                label(c, f, value, KEY + (page.neiVisible() ? "status.ENABLED" : "status.DISABLED"), ACCENT, TextAlign.CENTER);
            } else label(c, f, value, row.value(), row.color(), TextAlign.CENTER);
            c.fillRect(new Rect(x + 4, top + pitch - 1, width - 11, 1), f.theme().argb(BORDER));
        }
        scrollBar(c, f, list, first, capacity, rowCount);
        String status = page.lastFeedbackKey();
        if (status.isEmpty() && page.config().restartRequired()) status = KEY + "restartRequired";
        String action = filtered ? KEY + "clear" : KEY + switch (tab) {
            case 0 -> "edit";
            case 1 -> "switch";
            case 2 -> "saveExport";
            default -> "reset";
        };
        double footWidth = Math.min(184, status.isEmpty() ? width : width * .55);
        Rect foot = new Rect(x + width - footWidth, b.y() + b.h() - 27, footWidth, 21);
        clear = filtered ? foot : null;
        if (!status.isEmpty()) label(c, f, new Rect(x, foot.y(), width - footWidth, 21), status, WARN, TextAlign.LEFT);
        label(c, f, foot, action, filtered ? ACCENT : TEXT_MUTED, TextAlign.RIGHT);
    }
    private static void scrollBar(Canvas2D c, PageFrame f, Rect r, int first, int count, int total) {
        if (total <= count || count == 0) return;
        double track = r.h() - 12, height = Math.max(8, track * count / total);
        double y = r.y() + 6 + (track - height) * first / (total - count);
        c.fillRoundRect(new Rect(r.x() + r.w() - 4, y, 2, height), f.theme().argb(TEXT_MUTED), 1);
    }
    private static void label(Canvas2D c, PageFrame f, Rect r, String key, String ink, TextAlign align) {
        if (r.w() <= 10 || r.h() <= 0) return;
        c.drawText(key, new Rect(r.x() + 5, r.y(), r.w() - 10, r.h()),
                TextStyle.of(f.theme().metric(FONT_SCALE), f.theme().argb(ink), false, align));
    }
    private static boolean inside(Rect r, UiInputEvent e) {
        return r != null && e.mouseX() >= r.x() && e.mouseX() < r.x() + r.w()
                && e.mouseY() >= r.y() && e.mouseY() < r.y() + r.h();
    }
    @Override public UiInputReply handle(InputOwner owner, UiInputEvent e, InputRouter.Context context) {
        boolean handled = owner == InputOwner.PAGE && e != null && accept(e);
        return new UiInputReply(handled, InputOwner.PAGE, handled, handled, false, false, handled && focused);
    }
    private boolean accept(UiInputEvent e) {
        if (e.kind() == UiInputKind.FOCUS_LOST) { focused = false; return false; }
        if (e.kind() == UiInputKind.WHEEL && e.wheel() != 0) {
            int delta = e.wheel() > 0 ? -2 : 2;
            if (inside(rail, e)) railFirst = clamp(railFirst + delta, TABS.size() - railCount);
            else if (inside(list, e)) first = clamp(first + delta, rowCount - capacity);
            else return false;
            return true;
        }
        if (e.kind() == UiInputKind.MOUSE_DOWN && e.button() == 0) {
            focused = inside(search, e);
            if (inside(themeButton, e)) { page.cycleTheme(); return true; }
            if (inside(neiButton, e)) { page.toggleNei(); return true; }
            if (inside(clear, e)) { query = ""; first = 0; }
            else if (inside(rail, e)) {
                double offset = e.mouseY() - rail.y() - 6;
                int i = (int) (offset / pitch);
                if (offset >= 0 && i < railCount && railFirst + i < TABS.size()) select(railFirst + i);
            } else return focused || inside(list, e);
            return true;
        }
        if (e.composing()) return false;
        if (e.kind() == UiInputKind.KEY_DOWN) {
            if (e.keyCode() == Keyboard.KEY_ESCAPE && (focused || !query.isEmpty())) {
                focused = false; query = ""; first = 0; return true;
            }
            if (e.keyCode() == Keyboard.KEY_F && (e.modifiers() & 2) != 0) { focused = true; return true; }
            if (focused && e.keyCode() == Keyboard.KEY_RETURN) { focused = false; return true; }
            if (focused && e.keyCode() == Keyboard.KEY_BACK) {
                if (!query.isEmpty()) query = query.substring(0, query.offsetByCodePoints(query.length(), -1));
                first = 0; return true;
            }
        }
        if (!focused || (e.kind() != UiInputKind.TEXT && e.kind() != UiInputKind.CHAR && e.kind() != UiInputKind.KEY_DOWN)) return false;
        String incoming = e.text().isEmpty() ? String.valueOf(e.ch()) : e.text();
        if ((e.modifiers() & 14) == 0 && incoming.codePoints().noneMatch(Character::isISOControl) && query.length() + incoming.length() <= 64) {
            query += incoming; first = 0;
        }
        return true;
    }
}
