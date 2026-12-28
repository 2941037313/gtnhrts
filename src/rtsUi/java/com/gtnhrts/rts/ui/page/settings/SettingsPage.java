package com.gtnhrts.rts.ui.page.settings;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.InputConsumer;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** P115 read-only view plus UiCommand emission; no ConfigService.set/reload, file I/O, SecretStore access or module switching. */
public final class SettingsPage implements CommanderPage {
    public static final PageId PAGE = new PageId("settings");
    private final ConfigEditorModel config; private final ModuleListView modules; private final DiagnosticsExportView export;
    private CommanderPageContext context; private String lastFeedbackKey = "";
    private final SettingsBrowser browser = new SettingsBrowser(this);
    private Runnable toggleNei;
    private java.util.function.BooleanSupplier neiVisible;
    public void neiControls(java.util.function.BooleanSupplier visible, Runnable toggle) {
        neiVisible = Objects.requireNonNull(visible);
        toggleNei = Objects.requireNonNull(toggle);
    }
    boolean hasNei() { return toggleNei != null; }
    boolean neiVisible() { return hasNei() && neiVisible.getAsBoolean(); }
    void toggleNei() { if (hasNei()) toggleNei.run(); }
    public SettingsPage(ConfigEditorModel config, ModuleListView modules, DiagnosticsExportView export) {
        this.config = Objects.requireNonNull(config); this.modules = Objects.requireNonNull(modules); this.export = Objects.requireNonNull(export);
    }
    @Override public PageId page() { return PAGE; }
    @Override public String titleKey() { return "rts.ui.settings.title"; }
    @Override public int order() { return 0; }
    @Override public void attach(CommanderPageContext context) { this.context = Objects.requireNonNull(context); }
    public ConfigEditorModel config() { return config; } public ModuleListView modules() { return modules; } public DiagnosticsExportView export() { return export; }
    public int activeTab() { return browser.activeTab(); }
    public void activeTab(int tab) { browser.select(tab); }
    String translate(String key) { return context == null ? key : context.translate(key); }
    void cycleTheme() { if (context != null) context.cycleTheme(); }
    @Override public InputConsumer input() { return browser; }
    @Override public void dispose() { context = null; browser.reset(); }
    public String lastFeedbackKey() { return lastFeedbackKey; }
    public SettingsPageState state() {
        List<SettingsPageState.FieldError> errors = new ArrayList<>();
        for (Map.Entry<String,String> e : config.errors().entrySet()) errors.add(new SettingsPageState.FieldError(e.getKey(), "RTS-UI-003", e.getValue()));
        return new SettingsPageState(SettingsBrowser.tabs(), activeTab(),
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
        browser.render(canvas, frame);
    }
}
