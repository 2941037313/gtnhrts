package com.gtnhrts.rts.test.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.rts.core.text.TextResourceSource;
import com.gtnhrts.rts.core.text.TextService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class LangParseTest {

    @Test
    void parsesCommentsBlankLinesEscapesEqualsAndDuplicateFirstWins() {
        String fragment = "# comment\n"
                + "; another comment\n"
                + "\n"
                + "  rts.core.escape.line = line1\\nline2  \n"
                + "rts.core.escape.slash = a\\\\b\n"
                + "rts.core.equals.value = a=b=c\n"
                + "rts.core.dup.value = first\n"
                + "rts.core.dup.value = second\n"
                + "rts.core.unknown.escape = keep\\traw\n";
        Map<String, String> fragments = new LinkedHashMap<>();
        fragments.put("core.lang", fragment);
        RecordingSink sink = new RecordingSink();
        TextService service = new TextService(source(fragments), sink);
        service.reload();
        service.selectLocale(TextLocale.EN_US);
        assertEquals("line1\nline2", service.resolve("rts.core.escape.line"));
        assertEquals("a\\b", service.resolve("rts.core.escape.slash"));
        assertEquals("a=b=c", service.resolve("rts.core.equals.value"));
        assertEquals("first", service.resolve("rts.core.dup.value"));
        assertEquals("keep\\traw", service.resolve("rts.core.unknown.escape"));
        assertEquals(2, sink.events.size());
        DiagnosticEvent event = sink.events.get(0);
        assertEquals("RTS-UI-005", event.reasonCode());
        assertEquals(Severity.WARN, event.severity());
        assertEquals("duplicate-key", event.fields().get("reason"));
        assertEquals("rts.core.dup.value", event.fields().get("key"));
        assertEquals("core", event.moduleId());
        assertFalse(event.fields().containsValue("second"));
    }

    @Test
    void badKeysMissingEqualsEmptyKeyAndEmptyValueAreSkippedAndDiagnosed() {
        String fragment = "rts.core.valid.one=ok\n"
                + "line-without-equals\n"
                + "=empty-key\n"
                + "rts.core.bad-Key=wrong-segment-case\n"
                + "rts.only=too-short\n"
                + "rts.core.empty.value=   \n"
                + "rts.core.valid.two=value2\n";
        Map<String, String> fragments = new LinkedHashMap<>();
        fragments.put("core.lang", fragment);
        RecordingSink sink = new RecordingSink();
        TextService service = new TextService(source(fragments), sink);
        service.reload();
        assertEquals("ok", service.resolve("rts.core.valid.one"));
        assertEquals("value2", service.resolve("rts.core.valid.two"));
        assertFalse(service.hasKey("rts.only"));
        assertFalse(service.hasKey("rts.core.empty.value"));
        assertEquals(10, sink.events.size());
        List<String> reasons = new ArrayList<>();
        for (DiagnosticEvent event : sink.events) {
            assertEquals("RTS-UI-005", event.reasonCode());
            assertEquals(Severity.WARN, event.severity());
            assertEquals("core", event.moduleId());
            assertFalse(event.fields().containsValue("value2"));
            assertFalse(event.fields().containsValue("wrong-segment-case"));
            reasons.add(event.fields().get("reason"));
        }
        assertTrue(reasons.contains("invalid-line"));
        assertTrue(reasons.contains("empty-value"));
        long badKeys = reasons.stream().filter("bad-key"::equals).count();
        assertEquals(6L, badKeys);
    }

    @Test
    void camelCaseLaterSegmentsAreAcceptedForThemeKeys() {
        Map<String, String> fragments = new LinkedHashMap<>();
        fragments.put("ui.theme.lang",
                "rts.ui.theme.contrastLow=Contrast low\nrts.ui.theme.default.name=Dark\n");
        RecordingSink sink = new RecordingSink();
        TextService service = new TextService(source(fragments), sink);
        service.reload();
        assertEquals("Contrast low", service.resolve("rts.ui.theme.contrastLow"));
        assertEquals("Dark", service.resolve("rts.ui.theme.default.name"));
        assertTrue(sink.events.isEmpty());
    }

    private static TextResourceSource source(Map<String, String> fragments) {
        return locale -> fragments;
    }

    private static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }
    }
}
