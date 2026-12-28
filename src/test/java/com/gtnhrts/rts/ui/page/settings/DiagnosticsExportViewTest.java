package com.gtnhrts.rts.ui.page.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.api.ui.ThemeTokens;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import com.gtnhrts.rts.api.ui.UiInputKind;
import com.gtnhrts.rts.ui.commander.CommanderPage;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.core.diag.Redactor;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class DiagnosticsExportViewTest {
    private static final TextMeasurer TEXT = new TextMeasurer() {
        public double width(String text, double scale) { return (text == null ? 0 : text.length()) * 6.0d * scale; }
        public double lineHeight(double scale) { return 9.0d * scale; }
        public double charWidth(int cp, double scale) { return 6.0d * scale; }
    };
    @Test void exportCannotRunWithoutSelectionPreviewOrWithinLimitAndNeedsConfirmation() {
        DiagnosticsExportView v = new DiagnosticsExportView(new Redactor(), 1000L);
        for (String s : new String[]{"events", "failures", "config", "modules", "manifest"}) v.setSelected(s, false);
        var none = v.requestExport(true); assertFalse(none.allowed()); assertEquals("RTS-UI-003", none.code()); assertEquals("rts.ui.settings.export.none", none.messageKey());
        v.setSelected("events", true); v.setSelected("config", true); v.setSize("events", 400); v.setSize("config", 500);
        assertTrue(v.preview().overLimit() == false); assertEquals(900, v.preview().selectedBytes());
        var noPreview = v.requestExport(true); assertFalse(noPreview.allowed()); assertEquals("rts.ui.settings.export.previewRequired", noPreview.messageKey());
        v.markPreviewReady(true); var unconfirmed = v.requestExport(false); assertFalse(unconfirmed.allowed()); assertTrue(unconfirmed.confirmationRequired()); assertEquals("rts.ui.settings.export.confirm", unconfirmed.messageKey()); assertThrows(IllegalStateException.class, () -> v.command("e0", false));
        var okay = v.requestExport(true); assertTrue(okay.allowed()); assertEquals("rts.diag.export", okay.commandType()); assertEquals("redacted", okay.args().get("mode")); assertEquals("events,config", okay.args().get("sections")); assertEquals("true", okay.args().get("preview")); assertEquals("true", okay.args().get("confirm"));
        var command = v.command("e-1", true); assertEquals(CommandOrigin.PLAYER_UI, command.origin()); assertEquals("rts.diag.export", command.type());
        v.setSize("events", 600); var tooBig = v.requestExport(true); assertFalse(tooBig.allowed()); assertEquals("RTS-UI-009", tooBig.code()); assertEquals("rts.ui.settings.export.tooLarge", tooBig.messageKey()); assertThrows(IllegalStateException.class, () -> v.command("e-2", true));
    }
    @Test void realRedactorBoundaryMasksPreviewFieldsAndP010ConfigSecrets() {
        DiagnosticsExportView v = new DiagnosticsExportView(new Redactor()); Map<String,String> raw = new LinkedHashMap<>();
        raw.put("api_key", "synthetic-preview-token"); raw.put("server_address", "https://private.example/endpoint"); raw.put("player_name", "SyntheticPlayer");
        raw.put("chat_message", "synthetic private chat"); raw.put("seed_words", "synthetic seed"); raw.put("coords_x", "123456");
        raw.put("reason_code", "rts.ui.settings.error.range");
        Map<String,String> safe = v.safeFieldPreview(raw);
        String all = safe.toString(); assertFalse(all.contains("synthetic-preview-token")); assertFalse(all.contains("private.example")); assertFalse(all.contains("SyntheticPlayer")); assertFalse(all.contains("synthetic private chat")); assertFalse(all.contains("synthetic seed")); assertFalse(all.contains("123456"));
        assertEquals("***", safe.get("api_key")); assertEquals("rts.ui.settings.error.range", safe.get("reason_code"));
        LinkedHashMap<String,Object> cfg = new LinkedHashMap<>(); cfg.put("rts.ai.token", "synthetic-key"); cfg.put("rts.ai.httpToken", "synthetic-key2"); cfg.put("rts.server.address", "https://private.example"); cfg.put("rts.ui.font.scale", 1.0);
        Map<String,Object> safeCfg = v.safeConfigPreview(cfg); assertEquals("***", safeCfg.get("rts.ai.token")); assertEquals("***", safeCfg.get("rts.ai.httpToken")); assertFalse(safeCfg.toString().contains("private.example")); assertFalse(safeCfg.toString().contains("synthetic-key"));
        var row0 = v.preview().rows().get(0); assertTrue(row0.redactedFields().contains("tokens")); assertFalse(row0.redactedFields().toString().contains("synthetic"));
    }
    @Test void settingsPageStateUsesThemeTokensAndRendersNoRawSecret() {
        MockSupport.FakeConfig config = new MockSupport.FakeConfig(); var schema = ConfigEditorModelTest.schema();
        var editor = new ConfigEditorModel(config, java.util.List.of(schema)); assertTrue(editor.edit("rts.ui.font.scale", "1.5").valid());
        var modules = new ModuleListView(java.util.List.of(new com.gtnhrts.rts.api.module.ModuleDescriptor(new com.gtnhrts.rts.api.module.ModuleId("core"), "1", com.gtnhrts.rts.api.module.ModuleSide.CLIENT, true, true, java.util.Set.of(), java.util.Set.of(), 1, 1)),
                java.util.List.of(new com.gtnhrts.rts.core.module.registry.ModuleStatus(new com.gtnhrts.rts.api.module.ModuleId("core"), "1", com.gtnhrts.rts.api.module.ModuleState.ENABLED, "", "", java.util.List.of(), false, 1)), id -> false, java.util.Set.of());
        DiagnosticsExportView export = new DiagnosticsExportView(new Redactor()); var page = new SettingsPage(editor, modules, export);
        assertEquals("settings", page.page().value()); assertTrue(page.state().restartRequired()); assertTrue(page.state().dirty());
        ThemeStyle theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0d), false, false));
        Canvas2D canvas = new Canvas2D(480, 270); page.render(canvas, new CommanderPage.PageFrame(new Rect(0, 0, 480, 240), theme, TEXT, 1L));
        assertFalse(canvas.ops().isEmpty()); String drawn = canvas.ops().stream().map(o -> o.text()).reduce("", String::concat);
        assertFalse(drawn.contains(ConfigEditorModelTest.RAW_SECRET)); assertFalse(drawn.contains("synthetic-raw-secret")); assertTrue(drawn.contains("***"));
    }
    @Test void originalGroupsSupportSearchAndReadOnlyBrowsingWithoutWrites() {
        var config = new ConfigEditorModelTest.FakeConfig();
        var page = new SettingsPage(new ConfigEditorModel(config, java.util.List.of(ConfigEditorModelTest.schema())),
                new ModuleListView(java.util.List.of(), java.util.List.of(), id -> false, java.util.Set.of()),
                new DiagnosticsExportView(new Redactor()));
        var theme = ThemeStyle.of(new ThemeTokens("test", true, Map.of(), Map.of(ThemeKeys.FONT_SCALE, 1.0), false, false));
        var frame = new CommanderPage.PageFrame(new Rect(16, 23, 408, 198), theme, TEXT, 1);
        var canvas = new Canvas2D();
        assertEquals(15, page.state().tabs().size());
        page.render(canvas, frame);
        var click = new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', 35, 105, 0, 0, 0, false, "");
        assertFalse(page.input().handle(InputOwner.WORLD, click, null).handled());
        assertTrue(page.input().handle(InputOwner.PAGE, click, null).handled());
        assertEquals(3, page.activeTab());
        canvas = new Canvas2D();
        page.render(canvas, frame);
        assertTrue(canvas.ops().stream().anyMatch(o -> o.text().equals("rts.ui.settings.original.theme")));
        assertTrue(canvas.ops().stream().anyMatch(o -> o.text().equals("rts.ui.settings.unavailable")));
        assertTrue(page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.MOUSE_DOWN, 0, '\0', 350, 40, 0, 0, 0, false, ""), null).handled());
        assertTrue(page.input().handle(InputOwner.PAGE, new UiInputEvent(UiInputKind.TEXT, 0, '\0', 0, 0, 0, 0, 0, false, "sprint"), null).handled());
        canvas = new Canvas2D();
        page.render(canvas, frame);
        assertTrue(canvas.ops().stream().anyMatch(o -> o.text().equals("rts.ui.settings.original.sprint")));
        assertTrue(canvas.ops().stream().noneMatch(o -> o.text().equals("rts.ui.settings.original.theme")));
        assertTrue(canvas.invalidOps().isEmpty());
        assertEquals(0, config.writes);
    }
}
