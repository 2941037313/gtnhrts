package com.gtnhrts.rts.test.core.migrate.config;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.migrate.config.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LegacyUnknownKeyTest {
    @Test
    void unknownsAndServerTeamKeysStayOnlyInRedactedReportAndNeverCfg() {
        var h = new LegacyConfigDryRunTest.Harness();
        LegacyConfigReport plan = h.mapper.plan("unknown-report", 20, List.of(
                new LegacyConfigValue("B:foo", "bar", "gtnhrts.cfg"),
                new LegacyConfigValue("team.ownerSecret", "team-only-value", "gtnhrts.cfg"),
                new LegacyConfigValue("server.address", "play.example.invalid", "gtnhrts.cfg"),
                new LegacyConfigValue("ai.aiApiBaseUrl", "https://user:pass@host.invalid/v1", "gtnhrts.cfg"),
                new LegacyConfigValue("ai.aiSystemPromptExtra", "private prompt text", "gtnhrts.cfg"),
                new LegacyConfigValue("ui.uiCustomPaletteJson", "{\"color\":\"#ff00ff\"}", "gtnhrts.cfg"),
                new LegacyConfigValue("fooToken", "unknown-secret-value", "gtnhrts.cfg")));
        assertEquals(4, plan.count(LegacyConfigReport.Status.UNKNOWN));
        assertEquals(3, plan.count(LegacyConfigReport.Status.UNSUPPORTED));
        assertEquals(0, plan.count(LegacyConfigReport.Status.MIGRATE));
        Map<String, String> unknown = plan.unknownKeys();
        assertEquals("bar", unknown.get("foo"));
        assertEquals("***", unknown.get("team.ownerSecret"));
        assertEquals("***", unknown.get("server.address"));
        assertEquals("***", unknown.get("ai.aiApiBaseUrl"));
        assertEquals("***", unknown.get("ai.aiSystemPromptExtra"));
        assertEquals("***", unknown.get("fooToken"));
        assertTrue(unknown.containsKey("ui.uiCustomPaletteJson"));
        assertTrue(unknown.get("ui.uiCustomPaletteJson").contains("#ff00ff"));
        String table = plan.unknownKeysJson();
        String summary = plan.summaryJson();
        for (String sensitive : List.of("team-only-value", "play.example.invalid", "user:pass", "private prompt text", "unknown-secret-value")) {
            assertFalse(table.contains(sensitive), sensitive);
            assertFalse(summary.contains(sensitive), sensitive);
        }
        assertTrue(table.contains("\"foo\":\"bar\""));
        assertTrue(table.contains("uiCustomPaletteJson") || table.contains("uiCustomPaletteJson"));
        LegacyConfigReport applied = h.mapper.apply(plan, true);
        assertEquals(4, applied.count(LegacyConfigReport.Status.UNKNOWN));
        assertEquals(3, applied.count(LegacyConfigReport.Status.UNSUPPORTED));
        assertEquals(0, h.config.snapshot().revision());
        assertTrue(h.ops.files().isEmpty(), "unknown/unsupported values are never inserted into new cfg");
        // A caller may persist only the redacted table under imports/<id>/unknown-keys.json.
        h.ops.put("imports/unknown-report/unknown-keys.json", applied.unknownKeysJson());
        for (String content : h.ops.files().values()) {
            for (String sensitive : List.of("team-only-value", "play.example.invalid", "user:pass", "private prompt text", "unknown-secret-value")) {
                assertFalse(content.contains(sensitive));
            }
        }
        assertThrows(IllegalStateException.class, () -> h.mapper.apply(applied, true));
    }
}
