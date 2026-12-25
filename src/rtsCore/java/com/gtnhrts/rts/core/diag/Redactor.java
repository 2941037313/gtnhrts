package com.gtnhrts.rts.core.diag;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Stateless strict redactor. Safe output never contains sensitive values or raw paths/addresses. */
public class Redactor {
    public static final String MASK = "***";
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,31}(\\.[a-z][a-z0-9_]{0,31})*");
    private static final Pattern CONFIG_KEY = Pattern.compile("[a-z][A-Za-z0-9_]*(\\.[a-z][A-Za-z0-9_]*)+");
    private static final Pattern LOOSE_KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");
    private static final Pattern SAFE_EXCEPTION = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$.]{0,127}");
    private static final Pattern SAFE_REF = Pattern.compile("[A-Za-z0-9_./-]{1,128}");
    private static final Pattern IP = Pattern.compile("(?<![A-Za-z0-9])(?:\\d{1,3}\\.){3}\\d{1,3}(?![A-Za-z0-9])");
    private static final Pattern HOST_PORT = Pattern.compile("(?i)(?:[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?):\\d{2,5}");
    private static final Pattern URL = Pattern.compile("(?i)(?:https?|ftp)://\\S+|www\\.\\S+");
    private static final Pattern WINDOWS_ABS = Pattern.compile("(?i)(?:^|\\s)[A-Za-z]:[\\\\/]\\S*");
    private static final Pattern UNIX_ABS = Pattern.compile("(?:^|\\s)/[A-Za-z0-9_.-]+/\\S*");
    /** Dotted host/domain forms. Key-like suffixes such as rts.ui.ok are deliberately not common TLDs. */
    private static final Pattern DOMAIN = Pattern.compile("(?i)(?<![A-Za-z0-9-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+(?:com|net|org|edu|gov|mil|int|io|ai|dev|app|co|uk|de|cn|jp|fr|au|ca|ru|br|in|eu|us|me|tv|info|biz|xyz|online|site|tech|cloud|pro|local|internal|lan|home|arpa|example|test|invalid)(?![A-Za-z0-9.-])");
    private static final Pattern LOCALHOST = Pattern.compile("(?i)(?<![A-Za-z0-9-])localhost(?![A-Za-z0-9-])");
    private static final Pattern MAC = Pattern.compile("(?i)(?<![0-9a-f])(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}(?![0-9a-f])");
    private static final Set<String> SENSITIVE_WORDS = Set.of("token", "secret", "password", "passwd", "apikey",
            "authorization", "cookie", "credential", "credentials", "session");
    private static final Set<String> REMOVED_FIELDS = Set.of("player", "playername", "username", "chat", "message",
            "seed", "coords", "coordinates", "x", "y", "z", "pos", "position", "server", "address", "host");
    /** Boundary tokens for identity/content/contact data. Message metadata is handled separately below. */
    private static final Set<String> SENSITIVE_KEY_TOKENS = Set.of("player", "players", "playername", "username",
            "chat", "chats", "seed", "seeds", "seedwords", "coord", "coords", "coordinate", "coordinates", "host",
            "hostname", "server", "servername", "address", "message");
    private static final List<String> SENSITIVE_KEY_PREFIXES = List.of("player", "playername", "username", "chat",
            "seed", "coord", "hostname", "servername", "message");
    private static final Set<String> GENERIC_UNSAFE_FIELDS = Set.of("value", "detail", "raw", "text", "data", "payload",
            "argument", "arguments", "prompt", "response", "result", "body", "content", "input", "output");

    public Map<String, String> redactFields(Map<String, String> input) {
        if (input == null) return Map.of();
        Map<String, String> out = new LinkedHashMap<>(); int count = 0;
        for (Map.Entry<String, String> entry : input.entrySet()) {
            if (count >= 32) break;
            String key = entry.getKey(); String value = entry.getValue();
            if (key == null || value == null || value.length() > 512 || !KEY.matcher(key).matches()) continue;
            String normalized = key.toLowerCase(Locale.ROOT).replace("-", "");
            String last = normalized.contains(".") ? normalized.substring(normalized.lastIndexOf('.') + 1) : normalized;
            if (REMOVED_FIELDS.contains(last) || REMOVED_FIELDS.contains(normalized)) continue;
            boolean sensitive = isSensitiveKey(key);
            if (GENERIC_UNSAFE_FIELDS.contains(canonicalKey(key))) sensitive = true;
            out.put(key, sensitive ? MASK : canonicalKey(key).equals("messagekey") ? redactMessageKeyValue(value) : redactValue(value));
            count++;
        }
        return Collections.unmodifiableMap(out);
    }

    /** Lower-case alphanumeric key with separators removed; only used on keys, never on values. */
    private static String canonicalKey(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
    private static List<String> keyTokens(String key) {
        String spaced = key.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replaceAll("[^A-Za-z0-9]+", "_");
        List<String> out = new ArrayList<>();
        for (String token : spaced.split("_")) if (!token.isEmpty()) out.add(token.toLowerCase(Locale.ROOT));
        return out;
    }
    private static boolean isSensitiveKey(String key) {
        List<String> tokens = keyTokens(key); String canonical = String.join("", tokens);
        if (canonical.equals("messagekey")) return false;
        for (String word : SENSITIVE_WORDS) if (canonical.contains(word)) return true;
        if (canonical.contains("accesskey") || canonical.contains("privatekey") || canonical.contains("clientsecret")) return true;
        for (String token : tokens) if (SENSITIVE_KEY_TOKENS.contains(token)) return true;
        // Collapsed composite keys such as api_key, server_name, seed_words, coords_x and player_name.
        for (String prefix : SENSITIVE_KEY_PREFIXES) if (canonical.startsWith(prefix)) return true;
        return false;
    }

    private static String inspectable(String value) {
        StringBuilder b = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                if (next == 'u' && i + 5 < value.length()) {
                    try { b.append((char) Integer.parseInt(value.substring(i + 2, i + 6), 16)); i += 5; continue; }
                    catch (NumberFormatException ignored) { }
                } else if (next == '.' || next == ':' || next == '/' || next == '\\' || next == '@') { b.append(next); i++; continue; }
            }
            if (c == '%' && i + 2 < value.length() && isHex(value.charAt(i + 1)) && isHex(value.charAt(i + 2))) {
                try { b.append((char) Integer.parseInt(value.substring(i + 1, i + 3), 16)); i += 2; continue; }
                catch (NumberFormatException ignored) { }
            }
            if (c == '&' && i + 3 < value.length() && value.charAt(i + 1) == '#') {
                int semi = value.indexOf(';', i + 2);
                if (semi > i + 2 && semi - i <= 9) {
                    try {
                        String digits = value.substring(i + 2, semi);
                        int code = digits.startsWith("x") || digits.startsWith("X") ? Integer.parseInt(digits.substring(1), 16) : Integer.parseInt(digits);
                        if (code >= 0 && code <= 0xFFFF) { b.append((char) code); i = semi; continue; }
                    } catch (NumberFormatException ignored) { }
                }
            }
            b.append(c);
        }
        return b.toString();
    }
    private static boolean isHex(char c) { return c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F'; }
    private static boolean looksLikeIpv6(String text) {
        Matcher m = Pattern.compile("(?i)(?<![0-9a-f])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![0-9a-f])").matcher(text);
        while (m.find()) {
            String token = m.group();
            if (token.contains("::") || count(token, ':') >= 4) return true;
        }
        return false;
    }
    private static int count(String text, char target) { int n = 0; for (int i = 0; i < text.length(); i++) if (text.charAt(i) == target) n++; return n; }
    private String redactValue(String value) {
        if (value == null) return MASK;
        String decoded = inspectable(value); String lower = decoded.toLowerCase(Locale.ROOT);
        if (IP.matcher(decoded).find() || HOST_PORT.matcher(decoded).find() || URL.matcher(decoded).find()
                || DOMAIN.matcher(decoded).find() || LOCALHOST.matcher(decoded).find() || MAC.matcher(decoded).find()
                || looksLikeIpv6(decoded) || WINDOWS_ABS.matcher(decoded).find() || UNIX_ABS.matcher(decoded).find()
                || lower.contains("bearer ") || lower.contains("stacktrace") || decoded.contains("\\Users\\")
                || decoded.contains("/home/") || decoded.contains("/root/")) {
            return MASK;
        }
        return value;
    }
    /** Localisation/error keys are metadata, not hostnames; still only a strict rts./gtnhrts. key shape may pass. */
    private String redactMessageKeyValue(String value) {
        if (value.length() <= 128 && value.matches("(?:rts|gtnhrts)\\.[A-Za-z0-9_.-]+")) return value;
        return redactValue(value);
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
        if (value == null || value.isEmpty() || value.length() > 128 || !SAFE_EXCEPTION.matcher(value).matches()) return null;
        return value;
    }

    public String safeStackRef(String value) {
        if (value == null || value.isEmpty() || value.length() > 128 || value.contains("..")
                || value.startsWith("/") || value.contains(":") || value.contains("\\")
                || !SAFE_REF.matcher(value).matches()) return null;
        return value;
    }

    public Map<String, Object> redactConfig(Map<String, Object> values) {
        if (values == null) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (key == null || !CONFIG_KEY.matcher(key).matches()) continue;
            out.put(key, isSensitiveKey(key) ? MASK : sanitizeNested(entry.getValue(), 0));
        }
        return Collections.unmodifiableMap(out);
    }
    private Object sanitizeNested(Object value, int depth) {
        if (depth > 16) return MASK;
        if (value == null) return MASK;
        if (value instanceof String s) return redactValue(s);
        if (value instanceof Number || value instanceof Boolean) return value;
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> nested = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key) || !LOOSE_KEY.matcher(key).matches()) continue;
                nested.put(key, isSensitiveKey(key) || GENERIC_UNSAFE_FIELDS.contains(canonicalKey(key)) ? MASK : sanitizeNested(e.getValue(), depth + 1));
            }
            return Collections.unmodifiableMap(nested);
        }
        if (value instanceof Collection<?> collection) {
            if (collection.size() > 256) return MASK;
            List<Object> copy = new ArrayList<>();
            for (Object item : collection) copy.add(sanitizeNested(item, depth + 1));
            return Collections.unmodifiableList(copy);
        }
        if (value.getClass().isArray() && value instanceof Object[] array) {
            if (array.length > 256) return MASK;
            List<Object> copy = new ArrayList<>();
            for (Object item : array) copy.add(sanitizeNested(item, depth + 1));
            return Collections.unmodifiableList(copy);
        }
        return MASK;
    }

    public ModuleExport redactModule(ModuleExport module) {
        Objects.requireNonNull(module, "module");
        List<String> missing = new ArrayList<>();
        for (String m : module.missing()) missing.add(m == null ? MASK : redactValue(m));
        return new ModuleExport(redactValue(module.moduleId()), redactValue(module.version()),
                module.state(), module.reasonCode() == null ? null : redactValue(module.reasonCode()), missing);
    }
}
