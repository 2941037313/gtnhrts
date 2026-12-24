package com.gtnhrts.rts.core.module.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** UTF-8, BOM-free INI-like cfg codec with global/scope/preserved sections and backslash escapes. */
public final class ConfigFileFormat {

    public static final String HEADER = "# gtnhrts-r2.cfg v1";

    private ConfigFileFormat() {}

    public static final class Document {
        final Map<String, String> global = new LinkedHashMap<>();
        final Map<String, Map<String, String>> scopes = new TreeMap<>();
        final Map<String, String> preserved = new LinkedHashMap<>();
    }

    public static Document parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("cfg text must not be null");
        }
        Document document = new Document();
        Map<String, String> current = null;
        String[] lines = text.split("\\r?\\n", -1);
        for (int index = 0; index < lines.length; index++) {
            String raw = lines[index];
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                String section = trimmed.substring(1, trimmed.length() - 1);
                if ("global".equals(section)) {
                    current = document.global;
                } else if ("preserved".equals(section)) {
                    current = document.preserved;
                } else if (section.startsWith("scope:") && section.length() > 6) {
                    current = document.scopes.computeIfAbsent(section.substring(6), ignored -> new LinkedHashMap<>());
                } else {
                    throw new IllegalArgumentException("invalid cfg section at line " + (index + 1));
                }
                continue;
            }
            int equals = raw.indexOf('=');
            if (equals <= 0 || current == null) {
                throw new IllegalArgumentException("invalid cfg entry at line " + (index + 1));
            }
            String key = raw.substring(0, equals).trim();
            String value = unescape(raw.substring(equals + 1).trim());
            current.put(key, value);
        }
        return document;
    }

    public static String serialize(Document document) {
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        appendSection(out, "global", document.global);
        List<String> scopeKeys = new ArrayList<>(document.scopes.keySet());
        Collections.sort(scopeKeys);
        for (String scope : scopeKeys) {
            appendSection(out, "scope:" + scope, document.scopes.get(scope));
        }
        appendSection(out, "preserved", document.preserved);
        return out.toString();
    }

    private static void appendSection(StringBuilder out, String name, Map<String, String> values) {
        if (values.isEmpty() && !"global".equals(name)) {
            return;
        }
        out.append('[').append(name).append("]\n");
        List<String> keys = new ArrayList<>(values.keySet());
        Collections.sort(keys);
        for (String key : keys) {
            out.append(key).append('=').append(escape(values.get(key))).append('\n');
        }
    }

    public static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\n", "\\n");
    }

    public static String unescape(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' && i + 1 < value.length()) {
                char next = value.charAt(i + 1);
                if (next == '\\') {
                    out.append('\\');
                    i++;
                    continue;
                }
                if (next == 'n') {
                    out.append('\n');
                    i++;
                    continue;
                }
            }
            out.append(c);
        }
        return out.toString();
    }
}
