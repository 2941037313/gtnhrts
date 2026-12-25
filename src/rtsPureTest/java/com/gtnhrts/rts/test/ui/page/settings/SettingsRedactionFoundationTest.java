package com.gtnhrts.rts.test.ui.page.settings;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.diag.Redactor;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pure-source-set guard of the P010 boundary consumed by P115; rtsPureTest does not depend on rtsUi. */
final class SettingsRedactionFoundationTest {
    @Test void settingsSecretAndAddressFieldsStayMaskedAtRedactorBoundary() {
        LinkedHashMap<String,Object> raw = new LinkedHashMap<>();
        raw.put("rts.ai.token", "synthetic-token"); raw.put("rts.ai.httpToken", "synthetic-legacy-token"); raw.put("rts.server.address", "https://private.example/path"); raw.put("rts.ui.font.scale", 1.0);
        Map<String,Object> clean = new Redactor().redactConfig(raw);
        assertEquals("***", clean.get("rts.ai.token")); assertEquals("***", clean.get("rts.ai.httpToken")); assertEquals("***", clean.get("rts.server.address"));
        assertFalse(clean.toString().contains("synthetic")); assertFalse(clean.toString().contains("private.example")); assertEquals(1.0, clean.get("rts.ui.font.scale"));
    }
}
