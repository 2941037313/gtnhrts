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

final class TextFallbackTest {

    @Test
    void chineseMissingKeyFallsBackToEnglishAndDiagnosesOnce() {
        List<DiagnosticEvent> events = new ArrayList<>();
        TextResourceSource source = locale -> locale == TextLocale.EN_US
                ? Map.of("core.lang", "rts.core.hello.world=Hello world")
                : Map.of("core.lang", "# empty Chinese fragment\n");
        TextService service = new TextService(source, events::add);
        service.reload();
        service.selectLocale(TextLocale.ZH_CN);
        assertEquals("Hello world", service.resolve("rts.core.hello.world"));
        assertEquals("Hello world", service.resolve("rts.core.hello.world"));
        assertEquals("Hello world", service.resolve("rts.core.hello.world"));
        assertEquals(1, events.size());
        DiagnosticEvent event = events.get(0);
        assertEquals("RTS-UI-005", event.reasonCode());
        assertEquals(Severity.WARN, event.severity());
        assertEquals("missing-translation", event.fields().get("reason"));
        assertEquals("rts.core.hello.world", event.fields().get("key"));
        assertEquals("zh_CN", event.fields().get("locale"));
        assertEquals("core", event.fields().get("moduleId"));
        assertFalse(event.fields().containsValue("Hello world"));
    }

    @Test
    void missingInBothLanguagesReturnsEllipsisDiagnosesAndNeverReturnsKey() {
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(locale -> Map.of(), events::add);
        service.reload();
        service.selectLocale(TextLocale.ZH_CN);
        String key = "rts.core.does.not.exist";
        assertEquals(TextService.MISSING_TEXT, service.resolve(key));
        assertEquals("\u2026", service.resolve(key));
        assertEquals("\u2026", service.resolve("rts.core.another.missing"));
        assertEquals("\u2026", service.resolve(null));
        assertEquals("\u2026", service.resolve(""));
        assertFalse(service.hasKey(key));
        assertFalse(key.equals(service.resolve(key)));
        assertEquals(3, events.size());
        DiagnosticEvent first = events.get(0);
        assertEquals("RTS-UI-005", first.reasonCode());
        assertEquals(Severity.ERROR, first.severity());
        assertEquals("missing-key", first.fields().get("reason"));
        assertEquals(key, first.fields().get("key"));
        assertEquals("zh_CN", first.fields().get("locale"));
        assertEquals("core", first.moduleId());
        assertEquals("text.resolve", first.operationId());
        assertFalse(first.fields().containsValue("rts.core.another.missing"));
    }

    @Test
    void throwingSinkNeverBreaksResolutionOrReload() {
        TextResourceSource source = locale -> locale == TextLocale.EN_US
                ? Map.of("core.lang", "rts.core.greeting.text=Hello")
                : Map.of("core.lang", "rts.core.other.text=Other");
        TextService service = new TextService(source, event -> {
            throw new IllegalStateException("sink down");
        });
        service.reload();
        service.selectLocale(TextLocale.ZH_CN);
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        assertEquals("\u2026", service.resolve("rts.core.never.defined"));
        assertTrue(service.hasKey("rts.core.greeting.text"));
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
    }

    @Test
    void diagnosticDeduplicationIsBoundedAt256PerReload() {
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(locale -> Map.of(), events::add);
        service.reload();
        for (int i = 0; i < 300; i++) {
            assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.missing.k" + i));
        }
        assertEquals(256, events.size());
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.missing.k0"));
        assertEquals(256, events.size());
        service.reload();
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.missing.k0"));
        assertEquals(257, events.size());
    }

    @Test
    void localeMappingOnlyAcceptsSimplifiedChinese() {
        assertEquals(TextLocale.ZH_CN, TextLocale.fromGameLocale("zh_CN"));
        assertEquals(TextLocale.ZH_CN, TextLocale.fromGameLocale("zh_cn"));
        assertEquals(TextLocale.EN_US, TextLocale.fromGameLocale("zh_TW"));
        assertEquals(TextLocale.EN_US, TextLocale.fromGameLocale("en_US"));
        assertEquals(TextLocale.EN_US, TextLocale.fromGameLocale(""));
        assertEquals(TextLocale.EN_US, TextLocale.fromGameLocale(null));
        assertEquals("en_US", TextLocale.EN_US.code());
        assertEquals("zh_CN", TextLocale.ZH_CN.code());
    }
}
