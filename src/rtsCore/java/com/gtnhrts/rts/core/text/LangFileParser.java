package com.gtnhrts.rts.core.text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Package-internal parser for one {@code .lang} fragment. */
final class LangFileParser {

    /** Accepts lower-case module/area and camelCase or lower-case later segments (e.g. contrastLow). */
    private static final String KEY_PATTERN =
            "^rts\\.[a-z][a-z0-9-]*\\.[a-z][a-z0-9_]*(?:\\.[A-Za-z0-9_]+)+$";

    record Issue(String reason, String key, int line) {
    }

    record ParseResult(Map<String, String> entries, List<Issue> issues, boolean fatal) {
    }

    private LangFileParser() {
    }

    static ParseResult parse(String content) {
        if (content == null) {
            return new ParseResult(Collections.emptyMap(),
                    List.of(new Issue("invalid-content", "", 0)), true);
        }
        if (content.startsWith("\uFEFF")) {
            return new ParseResult(Collections.emptyMap(), List.of(new Issue("bom", "", 1)), true);
        }
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        ArrayList<Issue> issues = new ArrayList<>();
        String[] lines = content.split("\\r\\n|\\n|\\r", -1);
        for (int index = 0; index < lines.length; index++) {
            int lineNumber = index + 1;
            String line = lines[index].strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 0) {
                issues.add(new Issue("invalid-line", "", lineNumber));
                continue;
            }
            String key = line.substring(0, equals).strip();
            String rawValue = line.substring(equals + 1).strip();
            if (key.isEmpty()) {
                issues.add(new Issue("bad-key", "", lineNumber));
                continue;
            }
            if (!key.matches(KEY_PATTERN)) {
                issues.add(new Issue("bad-key", key, lineNumber));
                continue;
            }
            if (rawValue.isEmpty()) {
                issues.add(new Issue("empty-value", key, lineNumber));
                continue;
            }
            String value = unescape(rawValue);
            if (value.isEmpty()) {
                issues.add(new Issue("empty-value", key, lineNumber));
                continue;
            }
            if (entries.containsKey(key)) {
                issues.add(new Issue("duplicate-key", key, lineNumber));
                continue;
            }
            entries.put(key, value);
        }
        return new ParseResult(Collections.unmodifiableMap(entries),
                List.copyOf(issues), false);
    }

    private static String unescape(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(i + 1);
                if (next == 'n') {
                    out.append('\n');
                    i++;
                    continue;
                }
                if (next == '\\') {
                    out.append('\\');
                    i++;
                    continue;
                }
            }
            out.append(ch);
        }
        return out.toString();
    }
}
