package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextAlign;
import com.gtnhrts.rts.ui.kit.text.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** P115 read-only view plus UiCommand emission; no ConfigService.set/reload, file I/O, SecretStore access or module switching. */
public final class SettingsPage implements CommanderPage {
    public static final PageId PAGE = new PageId("settings");
    private final ConfigEditorModel config; private final ModuleListView modules; private final DiagnosticsExportView export;
    private CommanderPageContext context; private int activeTab; private String lastFeedbackKey = "";
    public SettingsPage(ConfigEditorModel config, ModuleListView modules, DiagnosticsExportView export) {
        this.config = Objects.requireNonNull(config); this.modules = Objects.requireNonNull(modules); this.export = Objects.requireNonNull(export);
    }
    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return "rts.ui.settings.title"; }
    @Override public int order() { return 0; }
    @Override public void attach(CommanderPageContext context) { this.context = Objects.requireNonNull(context); }
    public ConfigEditorModel config() { return config; } public ModuleListView modules() { return modules; } public DiagnosticsExportView export() { return export; }
    public int activeTab() { return activeTab; } public void activeTab(int tab) { activeTab = Math.max(0, Math.min(2, tab)); }
    public String lastFeedbackKey() { return lastFeedbackKey; }
    public SettingsPageState state() {
        List<SettingsPageState.FieldError> errors = new ArrayList<>();
        for (Map.Entry<String,String> e : config.errors().entrySet()) errors.add(new SettingsPageState.FieldError(e.getKey(), "RTS-UI-003", e.getValue()));
        return new SettingsPageState(List.of("rts.ui.settings.tab.config", "rts.ui.settings.tab.modules", "rts.ui.settings.tab.export"), activeTab,
                config.sections(), modules.rows(), config.dirty(), errors, config.restartRequired(), export.preview());
    }
    public UiResult submitConfig(String key, String requestId) {
        requireContext(); UiCommand command = config.commandFor(key, requestId); return submit(command);
    }
    public UiResult submitSecret(String key, String replacement, String requestId) {
        requireContext(); return submit(config.secretCommand(key, replacement, requestId));
    }
    public ModuleDetailView moduleDetail(com.gtnhrts.rts.api.module.ModuleId id) { return modules.detail(id); }
    public UiResult submitExport(String requestId, boolean confirmed) { requireContext(); return submit(export.command(requestId, confirmed)); }
    public UiResult submitModule(ModuleDetailView view, ModuleDetailView.Decision decision, String requestId) { requireContext(); return submit(view.command(requestId, decision)); }
    private UiResult submit(UiCommand command) {
        UiResult result = context.submit(command);
        if (result == null) { lastFeedbackKey = "rts.ui.settings.error.command"; }
        else if (result.pending() && result.ok()) { lastFeedbackKey = "rts.ui.settings.command.pending"; }
        else if (!result.ok()) { lastFeedbackKey = result.messageKey().isEmpty() ? "rts.ui.settings.error.command" : result.messageKey(); }
        else { lastFeedbackKey = ""; }
        return result;
    }
    private void requireContext() { if (context == null) throw new IllegalStateException("settings page not attached"); }
    @Override public void render(Canvas2D canvas, PageFrame frame) {
        Rect b = frame.bounds(); double scale = 1.0d; double y = b.y() + 4.0d; double line = 12.0d * scale;
        draw(canvas, frame, "rts.ui.settings.title", b.x() + 4, y, ThemeKeys.TEXT, TextAlign.LEFT); y += line + 2;
        draw(canvas, frame, "rts.ui.settings.tab.config", b.x() + 8, y, activeTab == 0 ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED, TextAlign.LEFT);
        draw(canvas, frame, "rts.ui.settings.tab.modules", b.x() + 120, y, activeTab == 1 ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED, TextAlign.LEFT);
        draw(canvas, frame, "rts.ui.settings.tab.export", b.x() + 240, y, activeTab == 2 ? ThemeKeys.ACCENT : ThemeKeys.TEXT_MUTED, TextAlign.LEFT); y += line + 2;
        for (SettingsPageState.Section section : config.sections()) {
            if (y + line > b.y() + b.h()) break;
            draw(canvas, frame, section.labelKey(), b.x() + 4, y, ThemeKeys.TEXT_MUTED, TextAlign.LEFT); y += line;
            for (ConfigRow row : section.rows()) {
                if (y + line > b.y() + b.h()) break;
                String value = row.type() == com.gtnhrts.rts.api.config.ConfigType.SECRET ? (row.secretConfigured() ? "***" : "rts.ui.settings.secret.unset") : String.valueOf(row.value());
                draw(canvas, frame, row.labelKey() + " = " + value + (row.restartRequired() ? " *" : ""), b.x() + 10, y, row.error().isEmpty() ? ThemeKeys.TEXT : ThemeKeys.DANGER, TextAlign.LEFT);
                y += line;
            }
        }
        if (y + line <= b.y() + b.h()) { draw(canvas, frame, "rts.ui.settings.tab.modules", b.x() + 4, y, ThemeKeys.TEXT_MUTED, TextAlign.LEFT); y += line;
            for (ModuleRow row : modules.rows()) { if (y + line > b.y() + b.h()) break; draw(canvas, frame, row.nameKey() + " : " + row.state().name() + (row.reasonCode().isEmpty() ? "" : " (" + row.reasonCode() + ")"), b.x() + 10, y, row.state() == com.gtnhrts.rts.api.module.ModuleState.ENABLED ? ThemeKeys.TEXT : ThemeKeys.WARN, TextAlign.LEFT); y += line; }
        }
        if (y + line <= b.y() + b.h()) { draw(canvas, frame, "rts.ui.settings.tab.export", b.x() + 4, y, ThemeKeys.TEXT_MUTED, TextAlign.LEFT); y += line; for (ExportRow row : export.preview().rows()) { if (y + line > b.y() + b.h()) break; draw(canvas, frame, row.kind() + (row.selected() ? " [x] " : " [ ] ") + row.size(), b.x() + 10, y, ThemeKeys.TEXT, TextAlign.LEFT); y += line; } }
        if (config.restartRequired() && y + line <= b.y() + b.h()) draw(canvas, frame, "rts.ui.settings.restartRequired", b.x() + 4, y, ThemeKeys.WARN, TextAlign.LEFT);
        if (!lastFeedbackKey.isEmpty() && y + line <= b.y() + b.h()) draw(canvas, frame, lastFeedbackKey, b.x() + 4, b.y() + b.h() - line, ThemeKeys.WARN, TextAlign.LEFT);
    }
    private static void draw(Canvas2D canvas, PageFrame frame, String key, double x, double y, String colorKey, TextAlign align) {
        canvas.drawText(key, new Rect(x, y, Math.max(0.0d, frame.bounds().x() + frame.bounds().w() - x - 4.0d), 12.0d), TextStyle.of(1.0d, frame.theme().argb(colorKey), false, align));
    }
}
