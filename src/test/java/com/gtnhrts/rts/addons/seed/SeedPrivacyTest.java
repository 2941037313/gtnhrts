package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class SeedPrivacyTest {

    @Test
    void seedInputExposesOnlyRedactedStringPubliclyAndKeepsFieldPrivate() throws Exception {
        SeedInput input = SeedParser.parse("123456789").orElseThrow();
        assertEquals("SeedInput[REDACTED]", input.toString());
        assertEquals("SeedInput[REDACTED]", SeedPrivacy.describeInput(input));
        List<String> publicDeclared = new ArrayList<>();
        for (Method method : SeedInput.class.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic()) {
                publicDeclared.add(method.getName());
            }
        }
        assertEquals(List.of("toString"), publicDeclared);
        var field = SeedInput.class.getDeclaredField("canonicalSeed");
        assertTrue(Modifier.isPrivate(field.getModifiers()));
        assertFalse(Modifier.isStatic(field.getModifiers()));
        assertEquals("SeedInput[REDACTED]", SeedTestSupport.input(77).toString());
    }

    @Test
    void diagnosticWhitelistDropsOtherFieldsAndRejectsSecretShapedValues() {
        LinkedHashMap<String, String> input = new LinkedHashMap<>();
        input.put("reason", "SEED.INPUT.INVALID");
        input.put("modelId", "test-model");
        input.put("modelVersion", "1.0");
        input.put("dimension", "0");
        input.put("count", "12");
        input.put("limit", "256");
        input.put("seed", "123456789");
        input.put("rawText", SeedTestSupport.SECRET_TEXT);
        input.put("candidateId", "cand-123456789");
        Map<String, String> safe = SeedPrivacy.safeDiagnosticFields(input);
        assertEquals(List.of("reason", "modelId", "modelVersion", "dimension", "count", "limit"),
                new ArrayList<>(safe.keySet()));
        assertFalse(safe.toString().contains("123456789"));
        assertFalse(safe.toString().contains(SeedTestSupport.SECRET_TEXT));
        assertThrows(UnsupportedOperationException.class, () -> safe.put("x", "y"));

        LinkedHashMap<String, String> bad = new LinkedHashMap<>();
        bad.put("reason", "seed value 12345");
        bad.put("modelId", "has spaces " + SeedTestSupport.SECRET_TEXT);
        bad.put("modelVersion", "bad version with spaces");
        bad.put("dimension", "three");
        bad.put("count", "-1");
        bad.put("limit", "not-a-number");
        assertTrue(SeedPrivacy.safeDiagnosticFields(bad).isEmpty());
        assertTrue(SeedPrivacy.safeDiagnosticFields(null).isEmpty());
    }

    @Test
    void diagnosticsUseOnlyWhitelistedFieldsAndNeverEchoInputOrExceptionText() {
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedDiagnostics diagnostics = new SeedDiagnostics(sink);
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("modelId", "test-model");
        fields.put("modelVersion", "1.0");
        fields.put("dimension", "0");
        fields.put("count", "3");
        fields.put("limit", "10");
        fields.put("seed", "9988776655");
        fields.put("raw", SeedTestSupport.SECRET_TEXT);
        fields.put("reason", SeedTestSupport.SECRET_TEXT);
        diagnostics.emit(SeedDiagnostics.CODE_BUDGET_EXCEEDED, Severity.WARN, "not-a-uuid", "infer", fields);

        assertEquals(1, sink.events.size());
        DiagnosticEvent event = sink.events.get(0);
        assertEquals("seed", event.moduleId());
        assertEquals(SeedDiagnostics.CODE_BUDGET_EXCEEDED, event.reasonCode());
        assertEquals("infer", event.operationId());
        assertEquals("none", event.sessionId());
        assertEquals(0L, event.atMs());
        assertTrue(SeedPrivacy.DIAGNOSTIC_FIELD_NAMES.containsAll(event.fields().keySet()));
        assertEquals(SeedDiagnostics.CODE_BUDGET_EXCEEDED, event.fields().get("reason"));
        String all = event.toString();
        assertFalse(all.contains("9988776655"));
        assertFalse(all.contains(SeedTestSupport.SECRET_TEXT));
        assertFalse(all.contains("not-a-uuid"));

        SeedDiagnostics badReason = new SeedDiagnostics(new SeedTestSupport.RecordingSink());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> badReason.emit("bad " + SeedTestSupport.SECRET_TEXT, Severity.ERROR, null, "open", Map.of()));
        assertFalse(ex.getMessage().contains(SeedTestSupport.SECRET_TEXT));
        assertFalse(ex.toString().contains(SeedTestSupport.SECRET_TEXT));

        SeedDiagnostics throwingSink = new SeedDiagnostics(event1 -> {
            throw new RuntimeException("sink details " + SeedTestSupport.SECRET_TEXT);
        });
        throwingSink.emit(SeedDiagnostics.CODE_MODEL_UNAVAILABLE, Severity.WARN, null, "predict", Map.of());
    }

    @Test
    void redactionAndCandidateDescriptionNeverExposeSeedMaterial() {
        String text = "prefix " + SeedTestSupport.SECRET_TEXT + " suffix";
        String redacted = SeedPrivacy.redactText(text, SeedTestSupport.SECRET_TEXT);
        assertFalse(redacted.contains(SeedTestSupport.SECRET_TEXT));
        assertTrue(redacted.contains(SeedPrivacy.REDACTED));
        assertEquals(null, SeedPrivacy.redactText(null, SeedTestSupport.SECRET_TEXT));

        SeedCandidate candidate = new SeedCandidate("cand-" + java.util.UUID.randomUUID(), 3, 1, 2, 1);
        assertFalse(candidate.toString().contains(SeedTestSupport.SECRET_TEXT));
        assertTrue(SeedPrivacy.describeCandidate(candidate).contains("hits=3"));
        assertEquals(candidate.hits(), 3);
    }
}
