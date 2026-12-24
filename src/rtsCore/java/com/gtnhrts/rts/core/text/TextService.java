package com.gtnhrts.rts.core.text;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Pure text service with immutable volatile snapshots, English fallback, bounded diagnostic
 * de-duplication and side-effect-free formatting. Never returns a raw key.
 */
public final class TextService implements TextResolver {

    public static final String MISSING_TEXT = "\u2026";
    public static final String MODULE_ID = "core";
    public static final String DIAGNOSTIC_CODE = "RTS-UI-005";
    private static final int MAX_DEDUP_KEYS = 256;

    private final TextResourceSource source;
    private final DiagnosticSink sink;
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong suppressedDiagnostics = new AtomicLong();
    private volatile Snapshot snapshot = Snapshot.empty();
    private volatile TextLocale locale = TextLocale.EN_US;
    private volatile Set<String> reported = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public TextService(TextResourceSource source, DiagnosticSink sink) {
        this.source = Objects.requireNonNull(source, "source");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /** Reloads both locales; any I/O failure, malformed UTF-8/BOM or fatal parse preserves the old snapshot. */
    public synchronized void reload() {
        Map<String, String> english;
        Map<String, String> chinese;
        Set<String> cycleReported = Collections.newSetFromMap(new ConcurrentHashMap<>());
        Map<TextLocale, Map<String, String>> raw = new LinkedHashMap<>();
        try {
            raw.put(TextLocale.EN_US, source.loadAll(TextLocale.EN_US));
            raw.put(TextLocale.ZH_CN, source.loadAll(TextLocale.ZH_CN));
        } catch (IOException | RuntimeException failure) {
            diagnostic(Severity.ERROR, "text.reload", fields("reason", "load-failed",
                    "exceptionClass", failure.getClass().getName()), failure.getClass().getName(), cycleReported);
            return;
        }
        Set<String> activeReported = cycleReported;
        LinkedHashMap<TextLocale, Map<String, String>> parsed = new LinkedHashMap<>();
        for (TextLocale candidate : TextLocale.values()) {
            Map<String, String> fragments = raw.get(candidate);
            if (fragments == null) {
                diagnostic(Severity.ERROR, "text.reload", fields("reason", "load-failed",
                        "locale", candidate.code()), null, activeReported);
                return;
            }
            LinkedHashMap<String, String> merged = new LinkedHashMap<>();
            TreeMap<String, String> ordered = new TreeMap<>();
            for (Map.Entry<String, String> fragment : fragments.entrySet()) {
                if (fragment.getKey() == null || fragment.getValue() == null) {
                    diagnostic(Severity.ERROR, "text.reload", fields("reason", "bad-file",
                            "locale", candidate.code()), null, activeReported);
                    return;
                }
                ordered.put(fragment.getKey(), fragment.getValue());
            }
            for (Map.Entry<String, String> fragment : ordered.entrySet()) {
                LangFileParser.ParseResult result = LangFileParser.parse(fragment.getValue());
                if (result.fatal()) {
                    String reason = result.issues().isEmpty() ? "bad-file" : result.issues().get(0).reason();
                    diagnostic(Severity.ERROR, "text.reload", fields("reason", reason,
                            "fragment", fragment.getKey(), "locale", candidate.code()), null, activeReported);
                    return;
                }
                for (LangFileParser.Issue issue : result.issues()) {
                    diagnostic(Severity.WARN, "text.reload", parseFields(candidate, fragment.getKey(), issue),
                            null, activeReported);
                }
                for (Map.Entry<String, String> entry : result.entries().entrySet()) {
                    if (merged.containsKey(entry.getKey())) {
                        diagnostic(Severity.WARN, "text.reload", fields("reason", "duplicate-key",
                                "key", entry.getKey(), "fragment", fragment.getKey(),
                                "locale", candidate.code(), "moduleId", MODULE_ID), null, activeReported);
                    } else {
                        merged.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            parsed.put(candidate, Collections.unmodifiableMap(merged));
        }
        english = parsed.get(TextLocale.EN_US);
        chinese = parsed.get(TextLocale.ZH_CN);
        Snapshot committed = new Snapshot(english, chinese);
        this.reported = activeReported;
        this.snapshot = committed;
        reportAsymmetric(committed, activeReported);
    }

    public synchronized void selectLocale(TextLocale newLocale) {
        this.locale = Objects.requireNonNull(newLocale, "locale");
    }

    public TextLocale locale() {
        return locale;
    }

    public boolean hasKey(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        Snapshot current = snapshot;
        return current.current(locale).containsKey(key) || current.en().containsKey(key);
    }

    @Override
    public String resolve(String key) {
        Snapshot current = snapshot;
        TextLocale currentLocale = locale;
        if (key == null || key.isEmpty()) {
            reportMissing("", currentLocale, true);
            return MISSING_TEXT;
        }
        String localized = current.current(currentLocale).get(key);
        if (localized != null) {
            return localized;
        }
        String english = current.en().get(key);
        if (english != null) {
            if (currentLocale != TextLocale.EN_US) {
                reportMissing(key, currentLocale, false);
            }
            return english;
        }
        reportMissing(key, currentLocale, true);
        return MISSING_TEXT;
    }

    @Override
    public String resolve(String key, Object... args) {
        String template = resolve(key);
        if (MISSING_TEXT.equals(template)) {
            return MISSING_TEXT;
        }
        Object[] parameters = args == null ? new Object[0] : args;
        StringBuilder out = new StringBuilder(template.length());
        for (int i = 0; i < template.length(); i++) {
            char ch = template.charAt(i);
            if (ch == '{' && i + 2 < template.length()
                    && template.charAt(i + 1) >= '0' && template.charAt(i + 1) <= '9'
                    && template.charAt(i + 2) == '}') {
                int index = template.charAt(i + 1) - '0';
                if (index < parameters.length) {
                    Object value = parameters[index];
                    out.append(value == null ? "" : String.valueOf(value));
                    i += 2;
                    continue;
                }
            }
            out.append(ch);
        }
        return out.toString();
    }

    private void reportAsymmetric(Snapshot committed, Set<String> activeReported) {
        for (String key : committed.en().keySet()) {
            if (!committed.zh().containsKey(key)) {
                diagnosticForLocale(Severity.WARN, "text.reload", TextLocale.ZH_CN,
                        fields("reason", "missing-translation", "key", key,
                                "locale", TextLocale.ZH_CN.code(), "moduleId", MODULE_ID), activeReported);
            }
        }
        for (String key : committed.zh().keySet()) {
            if (!committed.en().containsKey(key)) {
                diagnosticForLocale(Severity.WARN, "text.reload", TextLocale.EN_US,
                        fields("reason", "missing-translation", "key", key,
                                "locale", TextLocale.EN_US.code(), "moduleId", MODULE_ID), activeReported);
            }
        }
    }

    private void reportMissing(String key, TextLocale currentLocale, boolean bothMissing) {
        String reason = bothMissing ? "missing-key" : "missing-translation";
        // zh_CN missing while English exists is an English fallback (WARN); any other miss is ERROR.
        Severity severity = bothMissing || currentLocale == TextLocale.EN_US ? Severity.ERROR : Severity.WARN;
        diagnosticForLocale(severity, "text.resolve", currentLocale,
                fields("reason", reason, "key", key, "locale", currentLocale.code(), "moduleId", MODULE_ID),
                reported);
    }

    private void diagnosticForLocale(
            Severity severity, String operation, TextLocale locale, Map<String, String> fields, Set<String> dedup) {
        String token = locale.code() + "|" + fields.getOrDefault("key", "") + "|"
                + fields.getOrDefault("reason", "");
        synchronized (dedup) {
            if (dedup.contains(token)) {
                return;
            }
            if (dedup.size() >= MAX_DEDUP_KEYS) {
                suppressedDiagnostics.incrementAndGet();
                return;
            }
            dedup.add(token);
        }
        emit(severity, operation, fields, null);
    }

    private void diagnostic(
            Severity severity, String operation, Map<String, String> fields, String exceptionClass, Set<String> dedup) {
        String token = fields.getOrDefault("locale", "") + "|" + fields.getOrDefault("fragment", "")
                + "|" + fields.getOrDefault("reason", "") + "|" + fields.getOrDefault("line", "")
                + "|" + fields.getOrDefault("key", "");
        synchronized (dedup) {
            if (!dedup.add(token)) {
                return;
            }
            if (dedup.size() > MAX_DEDUP_KEYS) {
                dedup.remove(token);
                suppressedDiagnostics.incrementAndGet();
                return;
            }
        }
        emit(severity, operation, fields, exceptionClass);
    }

    private void emit(Severity severity, String operation, Map<String, String> fields, String exceptionClass) {
        DiagnosticEvent event = new DiagnosticEvent(
                sequence.getAndIncrement(), 0L, MODULE_ID, DIAGNOSTIC_CODE, severity,
                operation, "core.text", fields, exceptionClass, null);
        try {
            sink.emit(event);
        } catch (Throwable ignored) {
            // Diagnostics must never break text resolution.
        }
    }

    private static Map<String, String> parseFields(TextLocale locale, String fragment, LangFileParser.Issue issue) {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("reason", issue.reason());
        fields.put("fragment", fragment);
        fields.put("locale", locale.code());
        fields.put("moduleId", MODULE_ID);
        fields.put("line", Integer.toString(issue.line()));
        if (!issue.key().isEmpty()) {
            fields.put("key", issue.key());
        }
        return fields;
    }

    private static Map<String, String> fields(String... pairs) {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1] == null ? "" : pairs[i + 1]);
        }
        return map;
    }

    private static final class Snapshot {
        private final Map<String, String> en;
        private final Map<String, String> zh;

        Snapshot(Map<String, String> en, Map<String, String> zh) {
            this.en = en;
            this.zh = zh;
        }

        static Snapshot empty() {
            return new Snapshot(Collections.emptyMap(), Collections.emptyMap());
        }

        Map<String, String> en() {
            return en;
        }

        Map<String, String> zh() {
            return zh;
        }

        Map<String, String> current(TextLocale locale) {
            return locale == TextLocale.ZH_CN ? zh : en;
        }
    }
}
