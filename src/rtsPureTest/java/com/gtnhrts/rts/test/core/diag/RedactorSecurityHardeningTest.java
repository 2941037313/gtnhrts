package com.gtnhrts.rts.test.core.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.core.diag.Redactor;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RedactorSecurityHardeningTest {
    private static final List<String> SYNTHETIC_SECRETS = List.of(
            "PrivatePlayerValue", "PrivatePlayerValue2", "PrivateChatContent", "PrivateChatMessage", "PrivateSeedWords",
            "PrivateSeedWords2", "PrivateApiKeyValue", "PrivateCoordX2", "mc.private.example", "PrivateHostValue",
            "PrivateAddressValue", "PrivateSessionValue");
    @Test void f150CompositeAndUnderscoreKeysAreMaskedOrRemovedNotLeaked() {
        Redactor redactor = new Redactor();
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("player.name", "PrivatePlayerValue"); raw.put("player_name", "PrivatePlayerValue2");
        raw.put("chat.content", "PrivateChatContent"); raw.put("chat_message", "PrivateChatMessage");
        raw.put("seed.words", "PrivateSeedWords"); raw.put("seed_words", "PrivateSeedWords2");
        raw.put("api_key", "PrivateApiKeyValue"); raw.put("coords_x", "PrivateCoordX2");
        raw.put("server_name", "mc.private.example"); raw.put("hostname", "PrivateHostValue");
        raw.put("address", "PrivateAddressValue"); raw.put("session_id", "PrivateSessionValue");
        raw.put("player_uuid", "PrivatePlayerValue"); raw.put("chat.text", "PrivateChatContent");
        raw.put("seed_value", "PrivateSeedWords"); raw.put("coordinates.y", "PrivateCoordX2");
        raw.put("host_name", "PrivateHostValue"); raw.put("access_key", "PrivateApiKeyValue");
        raw.put("client_secret", "PrivateApiKeyValue"); raw.put("auth_token", "PrivateApiKeyValue");
        Map<String, String> clean = redactor.redactFields(raw);
        String serialized = clean.toString();
        for (String secret : SYNTHETIC_SECRETS) assertFalse(serialized.contains(secret), "leaked " + secret + " in " + clean);
        for (String key : List.of("token", "password")) assertEquals("***", redactor.redactFields(Map.of(key, "synthetic-sensitive")).get(key));
        assertEquals("***", clean.get("api_key")); assertEquals("***", clean.get("player.name")); assertEquals("***", clean.get("hostname"));
        assertEquals("***", clean.get("chat_message")); assertEquals("***", clean.get("seed.words")); assertEquals("***", clean.get("coords_x"));
        assertEquals("***", clean.get("player_uuid")); assertEquals("***", clean.get("host_name"));
        // Exact legacy removed fields stay omitted rather than becoming retained keys.
        Map<String, String> legacy = redactor.redactFields(Map.of("player", "PrivatePlayerValue", "chat", "PrivateChatContent", "seed", "PrivateSeedWords", "host", "mc.private.example"));
        assertTrue(legacy.isEmpty());
    }
    @Test void benignMetadataSurvivesWhileCompositeIdentityAndGenericPayloadsStayMasked() {
        Redactor redactor = new Redactor();
        Map<String, String> raw = new LinkedHashMap<>();
        raw.put("message_key", "rts.ui.invalid"); raw.put("message_key.alt", "not-an-rts-key");
        raw.put("operation", "fetch"); raw.put("reason_code", "RTS-AI-007"); raw.put("status", "READY");
        raw.put("count", "42"); raw.put("duration_ms", "17"); raw.put("model_name", "gpt-4o-mini");
        raw.put("description", "ordinary human phrase"); raw.put("value", "ordinary value");
        raw.put("detail", "ordinary detail"); raw.put("prompt", "ordinary prompt"); raw.put("response", "ordinary response");
        raw.put("result", "ordinary result"); raw.put("payload", "ordinary payload");
        Map<String, String> clean = redactor.redactFields(raw);
        assertEquals("rts.ui.invalid", clean.get("message_key")); assertEquals("***", clean.get("message_key.alt"));
        assertEquals("fetch", clean.get("operation")); assertEquals("RTS-AI-007", clean.get("reason_code")); assertEquals("READY", clean.get("status"));
        assertEquals("42", clean.get("count")); assertEquals("17", clean.get("duration_ms")); assertEquals("gpt-4o-mini", clean.get("model_name"));
        assertEquals("ordinary human phrase", clean.get("description"));
        for (String generic : List.of("value", "detail", "prompt", "response", "result", "payload")) assertEquals("***", clean.get(generic), generic);
        assertFalse(clean.toString().contains("ordinary value")); assertFalse(clean.toString().contains("ordinary detail"));
    }
    @Test void hostnamesDomainsIpsAndEscapedFormsAreMaskedInValuesButNotOrdinaryText() {
        Redactor redactor = new Redactor();
        Map<String, String> raw = new LinkedHashMap<>();
        List<String> sensitiveValues = List.of("mc.private.example", "api.private.example:8443", "localhost", "server1.local",
                "backend.internal", "play.example.com", "192.168.50.7", "2001:db8::1", "de:ad:be:ef:12:34",
                "mc\\u002eprivate\\u002eexample", "mc%2eprivate%2eexample", "mc&#46;private&#46;example",
                "https://mc.private.example/private?q=x", "www.private.example", "alice@private.example");
        for (int i = 0; i < sensitiveValues.size(); i++) raw.put("description_" + i, sensitiveValues.get(i));
        raw.put("description_ok", "ordinary human phrase"); raw.put("description_key", "rts.ui.ok"); raw.put("description_num", "42"); raw.put("description_ver", "1.2.3");
        Map<String, String> clean = redactor.redactFields(raw);
        for (int i = 0; i < sensitiveValues.size(); i++) assertEquals("***", clean.get("description_" + i), sensitiveValues.get(i));
        assertEquals("ordinary human phrase", clean.get("description_ok")); assertEquals("rts.ui.ok", clean.get("description_key"));
        assertEquals("42", clean.get("description_num")); assertEquals("1.2.3", clean.get("description_ver"));
        String serialized = clean.toString();
        for (String value : sensitiveValues) assertFalse(serialized.contains(value), value);
    }
    @Test void configRedactsCompositeKeysAndRecursesIntoMapsAndCollectionsWithoutMutatingInput() {
        Redactor redactor = new Redactor();
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("token", "PrivateApiKeyValue"); nested.put("player_name", "PrivatePlayerValue"); nested.put("endpoint", "mc.private.example"); nested.put("mode", "safe");
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("rts.ai.api_key", "PrivateApiKeyValue"); raw.put("rts.ai.hostname", "mc.private.example");
        raw.put("rts.core.log.level", "INFO"); raw.put("rts.ai.retries", 3); raw.put("rts.ui.theme.mode", "dark");
        raw.put("rts.ai.settings", nested); raw.put("rts.ai.backups", List.of("ordinary", "mc.private.example", "192.168.50.7", new LinkedHashMap<>(Map.of("hostname", "PrivateHostValue", "label", "kept"))));
        raw.put("rts.core.secret_settings", new LinkedHashMap<>(Map.of("label", "must-be-masked")));
        raw.put("rts.core.player_name", "PrivatePlayerValue2"); raw.put("rts.ai.unknownObject", new Object());
        Map<String, Object> clean = redactor.redactConfig(raw);
        assertEquals("***", clean.get("rts.ai.api_key")); assertEquals("***", clean.get("rts.ai.hostname"));
        assertEquals("INFO", clean.get("rts.core.log.level")); assertEquals(3, clean.get("rts.ai.retries")); assertEquals("dark", clean.get("rts.ui.theme.mode"));
        assertEquals("***", clean.get("rts.core.secret_settings")); assertEquals("***", clean.get("rts.core.player_name")); assertEquals("***", clean.get("rts.ai.unknownObject"));
        @SuppressWarnings("unchecked") Map<String, Object> cleanNested = (Map<String, Object>) clean.get("rts.ai.settings");
        assertEquals("***", cleanNested.get("token")); assertEquals("***", cleanNested.get("player_name")); assertEquals("***", cleanNested.get("endpoint")); assertEquals("safe", cleanNested.get("mode"));
        @SuppressWarnings("unchecked") List<Object> backups = (List<Object>) clean.get("rts.ai.backups");
        assertEquals("ordinary", backups.get(0)); assertEquals("***", backups.get(1)); assertEquals("***", backups.get(2));
        @SuppressWarnings("unchecked") Map<String, Object> nestedEntry = (Map<String, Object>) backups.get(3);
        assertEquals("***", nestedEntry.get("hostname")); assertEquals("kept", nestedEntry.get("label"));
        String serialized = clean.toString();
        for (String secret : List.of("PrivateApiKeyValue", "PrivatePlayerValue", "PrivatePlayerValue2", "mc.private.example", "192.168.50.7", "PrivateHostValue", "must-be-masked")) assertFalse(serialized.contains(secret), secret);
        assertEquals("PrivateApiKeyValue", nested.get("token"), "input map not mutated"); assertEquals("mc.private.example", raw.get("rts.ai.hostname"));
    }
    @Test void redactedEventAndConfigUseHardenedPathsTogether() {
        Redactor redactor = new Redactor();
        DiagnosticEvent raw = new DiagnosticEvent(0, 0, "ai", "RTS-MOD-007", Severity.ERROR, "op-1", "", Map.of("player_name", "PrivatePlayerValue", "value", "PrivateApiKeyValue", "message_key", "rts.ui.invalid"), "java.lang.IllegalStateException", "safe/ref");
        DiagnosticEvent clean = redactor.redactEvent(raw, 9, 123, "session");
        assertEquals("***", clean.fields().get("player_name")); assertEquals("***", clean.fields().get("value")); assertEquals("rts.ui.invalid", clean.fields().get("message_key"));
        assertEquals("java.lang.IllegalStateException", clean.exceptionClass()); assertEquals("safe/ref", clean.stackRef()); assertEquals(123, clean.atMs());
        assertFalse(clean.fields().toString().contains("Private"));
        assertThrows(IllegalArgumentException.class, () -> redactor.redactEvent(new DiagnosticEvent(0, 0, "ai", "bad/code", Severity.WARN, null, "", Map.of(), null, null), 0, 0, ""));
    }
}
