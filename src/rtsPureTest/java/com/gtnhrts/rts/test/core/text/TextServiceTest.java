package com.gtnhrts.rts.test.core.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.text.TextLocale;
import com.gtnhrts.rts.core.text.TextResourceSource;
import com.gtnhrts.rts.core.text.TextService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class TextServiceTest {

    @Test
    void reloadLoadsBothLocalesAndSelectLocaleSwitchesWithoutSourceRead() throws IOException {
        MutableSource source = new MutableSource();
        source.put(TextLocale.EN_US, "core.lang", "rts.core.greeting.text=Hello");
        source.put(TextLocale.ZH_CN, "core.lang", "rts.core.greeting.text=你好");
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(source, events::add);
        assertEquals(TextLocale.EN_US, service.locale());
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.greeting.text"));
        assertTrue(events.get(0).severity() == Severity.ERROR);
        events.clear();
        service.reload();
        assertEquals(1, source.loads(TextLocale.EN_US));
        assertEquals(1, source.loads(TextLocale.ZH_CN));
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        service.selectLocale(TextLocale.ZH_CN);
        assertEquals("你好", service.resolve("rts.core.greeting.text"));
        service.selectLocale(TextLocale.ZH_CN);
        assertEquals(1, source.loads(TextLocale.EN_US));
        assertEquals(1, source.loads(TextLocale.ZH_CN));
        assertTrue(service.hasKey("rts.core.greeting.text"));
        assertFalse(service.hasKey(""));
        assertFalse(service.hasKey(null));
        service.reload();
        assertEquals(2, source.loads(TextLocale.EN_US));
        assertEquals(2, source.loads(TextLocale.ZH_CN));
        assertEquals("你好", service.resolve("rts.core.greeting.text"));
        assertTrue(events.isEmpty());
        assertThrows(NullPointerException.class, () -> service.selectLocale(null));
    }

    @Test
    void bomFragmentIsRejectedAndOldSnapshotIsPreserved() throws IOException {
        MutableSource source = new MutableSource();
        source.put(TextLocale.EN_US, "core.lang", "rts.core.greeting.text=Hello");
        source.put(TextLocale.ZH_CN, "core.lang", "rts.core.greeting.text=你好");
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(source, events::add);
        service.reload();
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        source.put(TextLocale.EN_US, "core.lang", "\uFEFFrts.core.greeting.text=Changed");
        service.reload();
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        service.selectLocale(TextLocale.ZH_CN);
        assertEquals("你好", service.resolve("rts.core.greeting.text"));
        assertEquals(1, events.size());
        DiagnosticEvent event = events.get(0);
        assertEquals("RTS-UI-005", event.reasonCode());
        assertEquals(Severity.ERROR, event.severity());
        assertEquals("bom", event.fields().get("reason"));
        assertEquals("core.lang", event.fields().get("fragment"));
        assertEquals("en_US", event.fields().get("locale"));
    }

    @Test
    void ioFailurePreservesOldSnapshotAndRecordsError() throws IOException {
        MutableSource source = new MutableSource();
        source.put(TextLocale.EN_US, "core.lang", "rts.core.greeting.text=Hello");
        source.put(TextLocale.ZH_CN, "core.lang", "rts.core.greeting.text=你好");
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(source, events::add);
        service.reload();
        source.failWith = new IOException("simulated unreadable fragment");
        service.reload();
        source.failWith = null;
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        assertEquals(1, events.size());
        DiagnosticEvent event = events.get(0);
        assertEquals("RTS-UI-005", event.reasonCode());
        assertEquals(Severity.ERROR, event.severity());
        assertEquals("load-failed", event.fields().get("reason"));
        assertEquals("text.reload", event.operationId());
        assertEquals(IOException.class.getName(), event.exceptionClass());
        assertFalse(event.fields().containsValue("simulated unreadable fragment"));
    }

    @Test
    void parseIssuesDoNotDiscardOtherValidKeysAndErrorEventCarriesWhitelistedFields() throws IOException {
        MutableSource source = new MutableSource();
        source.put(TextLocale.EN_US, "core.lang", "rts.core.greeting.text=Hello");
        source.put(TextLocale.ZH_CN, "core.lang", "rts.core.greeting.text=你好");
        source.put(TextLocale.EN_US, "extra.lang", "rts.core.bad.key.with space=nope\nrts.core.good.extra=yes\n");
        List<DiagnosticEvent> events = new ArrayList<>();
        TextService service = new TextService(source, events::add);
        service.reload();
        assertEquals("Hello", service.resolve("rts.core.greeting.text"));
        assertEquals("yes", service.resolve("rts.core.good.extra"));
        assertTrue(service.hasKey("rts.core.good.extra"));
        assertEquals(2, events.size());
        assertTrue(events.stream().anyMatch(e -> "bad-key".equals(e.fields().get("reason"))));
        assertTrue(events.stream().anyMatch(e -> "missing-translation".equals(e.fields().get("reason"))));
    }

    @Test
    void sinkFailureNeverEscapesEvenWhenSourceFails() {
        TextResourceSource broken = locale -> {
            throw new IOException("offline");
        };
        TextService service = new TextService(broken, event -> {
            throw new RuntimeException("sink broken");
        });
        service.reload();
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.any.key"));
        assertEquals(TextService.MISSING_TEXT, service.resolve("rts.core.any.key"));
    }

    private static final class MutableSource implements TextResourceSource {
        private final Map<TextLocale, Map<String, String>> fragments = new LinkedHashMap<>();
        private final Map<TextLocale, Integer> loadCounts = new LinkedHashMap<>();
        IOException failWith;

        void put(TextLocale locale, String fragment, String content) {
            fragments.computeIfAbsent(locale, ignored -> new LinkedHashMap<>()).put(fragment, content);
        }

        int loads(TextLocale locale) {
            return loadCounts.getOrDefault(locale, 0);
        }

        @Override
        public Map<String, String> loadAll(TextLocale locale) throws IOException {
            loadCounts.merge(locale, 1, Integer::sum);
            if (failWith != null) {
                throw failWith;
            }
            return fragments.getOrDefault(locale, Map.of());
        }
    }
}
