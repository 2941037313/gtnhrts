package com.rtsforeman.legacy.building.topdown.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class RtsPinyinSearch {
    private static final String DICT_PATH = "/assets/rtsbuilding/pinyin/data.txt";
    private static final String[][] PINYIN_BY_CHAR = loadDictionary();

    private RtsPinyinSearch() {
    }

    public static boolean contains(String text, String query) {
        if (text == null || text.trim().isEmpty() || query == null || query.trim().isEmpty()) {
            return false;
        }
        if (!containsCjk(text)) {
            return false;
        }
        String normalizedQuery = query.toLowerCase(Locale.ROOT).trim();
        if (normalizedQuery.isEmpty()) {
            return false;
        }
        if (text.toLowerCase(Locale.ROOT).contains(normalizedQuery)) {
            return true;
        }
        return matchesPinyin(text, normalizedQuery);
    }

    private static boolean containsCjk(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (PINYIN_BY_CHAR[text.charAt(i)] != null) return true;
        }
        return false;
    }

    /** 查询已转为小写。直接查字音表，扫描合成目录时不为每个物品构造拼音串。 */
    public static boolean matchesPinyin(String text, String query) {
        if (text == null || query == null || query.isEmpty()) return false;
        char first = query.charAt(0);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            String[] readings = PINYIN_BY_CHAR[ch];
            if (readings == null && Character.toLowerCase(ch) != first) continue;
            if (matchesFrom(text, i, query, 0, false, false)
                    || matchesFrom(text, i, query, 0, true, false)) return true;
        }
        return false;
    }

    // 全拼和首字母分开匹配。两种都尝试多音字的所有读音，例如铅锭 qian ding / qd。
    private static boolean matchesFrom(String text, int start, String query, int offset,
                                       boolean initials, boolean usedPinyin) {
        for (int i = start; i < text.length(); i++) {
            char ch = text.charAt(i);
            char next = query.charAt(offset);
            if (Character.toLowerCase(ch) == next) {
                if (++offset == query.length()) return usedPinyin;
                continue;
            }
            String[] readings = PINYIN_BY_CHAR[ch];
            if (readings == null) {
                if (!Character.isLetterOrDigit(ch)) continue;
                return false;
            }
            for (String reading : readings) {
                if (reading.charAt(0) != next) continue;
                int len = initials ? 1 : Math.min(reading.length(), query.length() - offset);
                if (!query.regionMatches(offset, reading, 0, len)) continue;
                if (offset + len == query.length()
                        || matchesFrom(text, i + 1, query, offset + len, initials, true)) return true;
            }
            return false;
        }
        return false;
    }

    private static String[][] loadDictionary() {
        String[][] result = new String[Character.MAX_VALUE + 1][];
        try (InputStream in = RtsPinyinSearch.class.getResourceAsStream(DICT_PATH)) {
            if (in == null) {
                return result;
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    parseDictionaryLine(line, result);
                }
            }
        } catch (IOException ignored) {
            return new String[Character.MAX_VALUE + 1][];
        }
        return result;
    }

    private static void parseDictionaryLine(String line, String[][] into) {
        if (line == null || line.length() < 4) {
            return;
        }
        int colon = line.indexOf(':');
        if (colon <= 0 || colon >= line.length() - 1) {
            return;
        }
        char ch = line.charAt(0);
        String[] rawPinyins = line.substring(colon + 1).trim().split("\\s+");
        String[] normalized = new String[rawPinyins.length];
        int count = 0;
        for (String raw : rawPinyins) {
            String clean = normalizePinyin(raw);
            if (clean.isEmpty()) {
                continue;
            }
            boolean duplicate = false;
            for (int i = 0; i < count; i++) {
                if (normalized[i].equals(clean)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                normalized[count++] = clean;
            }
        }
        if (count > 0) {
            String[] pinyins = new String[count];
            System.arraycopy(normalized, 0, pinyins, 0, count);
            into[ch] = pinyins;
        }
    }

    private static String normalizePinyin(String value) {
        if (value == null || value.trim().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = Character.toLowerCase(value.charAt(i));
            if (ch >= 'a' && ch <= 'z') {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
