package com.gtnhrts.rts.core.diag;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Stateless strict redactor. Safe output never contains sensitive values or raw paths/addresses. */
public class Redactor {
    public static final String MASK = "***";
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,31}(\\.[a-z][a-z0-9_]{0,31})*");
    private static final Pattern CONFIG_KEY = Pattern.compile("[a-z][A-Za-z0-9_]*(\\.[a-z][A-Za-z0-9_]*)+");
    private static final Pattern SAFE_EXCEPTION = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]{0,127}");
    private static final Pattern SAFE_REF = Pattern.compile("[A-Za-z0-9_./-]{1,128}");
    private static final Pattern IP = Pattern.compile("(?<![A-Za-z0-9])(?:\\d{1,3}\\.){3}\\d{1,3}(?![A-Za-z0-9])");
    private static final Pattern HOST_PORT = Pattern.compile("(?i)(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?):\\d{2,5}");
    private static final Pattern URL = Pattern.compile("(?i)(?:https?|ftp)://\\S+|www\\.\\S+");
    private static final Pattern WINDOWS_ABS = Pattern.compile("(?i)(?:^|\\s)[A-Za-z]:[\\\\/]\\S*");
    private static final Pattern UNIX_ABS = Pattern.compile("(?:^|\\s)/[A-Za-z0-9_.-]+/\\S*");
    private static final Set<String> SENSITIVE_WORDS = Set.of("token", "secret", "password", "passwd", "apikey",
            "authorization", "cookie", "credential", "credentials", "session");
    private static final Set<String> REMOVED_FIELDS = Set.of("player", "playername", "username", "chat", "message",
            "seed", "coords", "coordinates", "x", "y", "z", "pos", "position", "server", "address", "host");

    public Map<String, String> redactFields(Map<String, String> input) {
        if (input == null) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        int count = 0;
        for (Map.Entry<String, String> entry : input.entrySet()) {
            if (count >= 32) {
                break;
            }
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null || value.length() > 512 || !KEY.matcher(key).matches()) {
                continue;
            }
            String normalized = key.toLowerCase(Locale.ROOT).replace("-", "");
            String last = normalized.contains(".") ? normalized.substring(normalized.lastIndexOf('.') + 1) : normalized;
            if (REMOVED_FIELDS.contains(last) || REMOVED_FIELDS.contains(normalized)) {
                continue;
            }
            boolean sensitive = false;
            for (String segment : normalized.split("[._]")) {
                for (String word : SENSITIVE_WORDS) {
                    if (segment.contains(word)) {
                        sensitive = true;
                    }
                }
            }
            if (normalized.contains("apikey") || normalized.contains("accesskey")) {
                sensitive = true;
            }
            out.put(key, sensitive ? MASK : redactValue(value));
            count++;
        }
        return Collections.unmodifiableMap(out);
    }

    private String redactValue(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        if (IP.matcher(value).find() || HOST_PORT.matcher(value).find() || URL.matcher(value).find()
                || WINDOWS_ABS.matcher(value).find() || UNIX_ABS.matcher(value).find()
                || lower.contains("bearer ") || lower.contains("stacktrace") || value.contains("\\Users\\")
                || value.contains("/home/")) {
            return MASK;
        }
        return value;
    }

    public DiagnosticEvent redactEvent(DiagnosticEvent raw, long seq, long atMs, String sessionId) {
        Objects.requireNonNull(raw, "event");
        if (!safeText(raw.moduleId(), 64) || !safeText(raw.reasonCode(), 96) || raw.severity() == null) {
            throw new IllegalArgumentException("invalid event identity");
        }
        Map<String, String> fields = redactFields(raw.fields());
        return new DiagnosticEvent(seq, atMs, raw.moduleId(), raw.reasonCode(), raw.severity(),
                safeReferenceText(raw.operationId()) ? raw.operationId() : null,
                sessionId == null ? "" : sessionId, fields, safeException(raw.exceptionClass()),
                safeStackRef(raw.stackRef()));
    }

    private static boolean safeText(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max && value.matches("[A-Za-z0-9_.:-]+");
    }

    private static boolean safeReferenceText(String value) {
        return value == null || value.length() <= 128 && value.matches("[A-Za-z0-9_.:-]+");
    }

    public String safeException(String value) {
        if (value == null || value.isEmpty() || value.length() > 128 || !SAFE_EXCEPTION.matcher(value).matches()) {
            return null;
        }
        return value;
    }

    public String safeStackRef(String value) {
        if (value == null || value.isEmpty() || value.length() > 128 || value.contains("..")
                || value.startsWith("/") || value.contains(":") || value.contains("\\")
                || !SAFE_REF.matcher(value).matches()) {
            return null;
        }
        return value;
    }

    public Map<String, Object> redactConfig(Map<String, Object> values) {
        if (values == null) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || !CONFIG_KEY.matcher(key).matches()) {
                continue;
            }
            String normalized = key.toLowerCase(Locale.ROOT).replace("-", "");
            boolean sensitive = normalized.contains("secret") || normalized.contains("token") || normalized.contains("password")
                    || normalized.contains("apikey") || normalized.contains("api_key");
            Object value = entry.getValue();
            if (sensitive) {
                out.put(key, MASK);
            } else if (value instanceof String s) {
                out.put(key, redactValue(s));
            } else if (value instanceof Number || value instanceof Boolean) {
                out.put(key, value);
            } else if (value == null) {
                out.put(key, MASK);
            } else {
                out.put(key, MASK);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public ModuleExport redactModule(ModuleExport module) {
        Objects.requireNonNull(module, "module");
        List<String> missing = new ArrayList<>();
        for (String m : module.missing()) {
            missing.add(m == null ? MASK : redactValue(m));
        }
        return new ModuleExport(redactValue(module.moduleId()), redactValue(module.version()),
                module.state(), module.reasonCode() == null ? null : redactValue(module.reasonCode()), missing);
    }
}
