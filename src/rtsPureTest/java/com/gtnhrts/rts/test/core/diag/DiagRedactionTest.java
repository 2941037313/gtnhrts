package com.gtnhrts.rts.test.core.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.core.diag.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class DiagRedactionTest {
    @Test
    void sensitiveFieldsAreMaskedOrRemovedAndBoundsHold() {
        Redactor redactor = new Redactor();
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("token", "Bearer abc.def.ghi");
        raw.put("password", "hunter2");
        raw.put("host", "play.example.com:25565");
        raw.put("endpoint", "http://192.168.1.5:8080/private");
        raw.put("location", "C:\\Users\\jiran\\secret.txt");
        raw.put("player", "Notch");
        raw.put("chat", "secret chat text");
        raw.put("seed", "123456789");
        raw.put("message_key", "rts.ui.ok");
        raw.put("Bad-Key", "drop");
        raw.put("longvalue", "x".repeat(600));
        for (int i = 0; i < 40; i++) raw.put("field_" + i, "v" + i);
        Map<String, String> clean = redactor.redactFields(raw);
        assertTrue(clean.size() <= 32);
        assertEquals("***", clean.get("token"));
        assertEquals("***", clean.get("password"));
        assertFalse(clean.containsKey("host"));
        assertEquals("***", clean.get("endpoint"));
        assertEquals("***", clean.get("location"));
        assertFalse(clean.containsKey("player"));
        assertFalse(clean.containsKey("chat"));
        assertFalse(clean.containsKey("seed"));
        assertFalse(clean.containsKey("Bad-Key"));
        assertFalse(clean.containsKey("longvalue"));
        assertEquals("rts.ui.ok", clean.get("message_key"));
        String all = clean.toString();
        for (String secret : List.of("hunter2", "abc.def", "192.168.1.5", "play.example.com", "jiran", "Notch", "secret chat")) {
            assertFalse(all.contains(secret), secret);
        }
        DiagnosticEvent event = redactor.redactEvent(new DiagnosticEvent(0, 0, "ai", "RTS-MOD-007", Severity.ERROR,
                null, "", raw, "java.lang.IllegalStateException", "../escape"), 7, 1000, "session");
        assertEquals(7, event.seq());
        assertEquals(1000, event.atMs());
        assertEquals("java.lang.IllegalStateException", event.exceptionClass());
        assertNull(event.stackRef());
        DiagnosticEvent bad = redactor.redactEvent(new DiagnosticEvent(0, 0, "ai", "RTS-X", Severity.WARN,
                null, "", Map.of(), "C:\\Users\\jiran\\Bad.java", "C:\\abs\\trace"), 8, 1, "s");
        assertNull(bad.exceptionClass());
        assertNull(bad.stackRef());
        Map<String, Object> config = redactor.redactConfig(new LinkedHashMap<>(Map.of(
                "rts.ai.apiKey", "sk-secret", "rts.ai.providerUrl", "https://api.example.com/v1",
                "rts.core.log.level", "INFO", "rts.ai.retries", 3)));
        assertEquals("***", config.get("rts.ai.apiKey"));
        assertEquals("***", config.get("rts.ai.providerUrl"));
        assertEquals("INFO", config.get("rts.core.log.level"));
        assertEquals(3, config.get("rts.ai.retries"));
    }
}
