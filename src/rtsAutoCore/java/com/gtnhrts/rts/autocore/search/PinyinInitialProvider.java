package com.gtnhrts.rts.autocore.search;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Optional pinyin-initial data seam. The distribution ships no unverified pinyin table
 * (EMPTY is the default); assembly may inject a licensed map. Unknown characters are skipped.
 */
@FunctionalInterface
public interface PinyinInitialProvider {
    String initials(String text);

    PinyinInitialProvider EMPTY = text -> "";

    /** Builds a provider from an explicit tested/licensed character-to-initial map. */
    static PinyinInitialProvider of(Map<Character, Character> initials) {
        Map<Character, Character> copy = new LinkedHashMap<>(initials);
        return text -> {
            if (text == null || text.isEmpty()) {
                return "";
            }
            StringBuilder out = new StringBuilder();
            text.codePoints().forEach(cp -> {
                Character mapped = copy.get((char) cp);
                if (mapped != null && Character.isLetterOrDigit(mapped)) {
                    out.append(Character.toLowerCase(mapped));
                }
            });
            return out.toString().toLowerCase(Locale.ROOT);
        };
    }
}
