package com.gtnhrts.rts.autocore.search;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Bounded deterministic text normalization for Chinese/English/registry/pinyin text. */
public final class SearchTokenizer {
    private SearchTokenizer() {
    }

    /** Trims and collapses ASCII whitespace; preserves case and visible characters. */
    public static String display(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        boolean pendingSpace = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x20) {
                if (out.length() > 0) {
                    pendingSpace = true;
                }
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        return out.toString();
    }

    public static String normalize(String text) {
        return display(text).toLowerCase(Locale.ROOT);
    }

    /** Lowercase letter/digit tokens; separators such as : _ - . / and whitespace split tokens. */
    public static List<String> tokens(String text) {
        String normalized = normalize(text);
        LinkedHashSet<String> result = new LinkedHashSet<>();
        StringBuilder current = new StringBuilder();
        normalized.codePoints().forEach(cp -> {
            if (Character.isLetterOrDigit(cp)) {
                current.appendCodePoint(cp);
            } else if (current.length() > 0) {
                result.add(current.toString());
                current.setLength(0);
            }
        });
        if (current.length() > 0) {
            result.add(current.toString());
        }
        return new ArrayList<>(result);
    }

    /** Search forms: normalized text, separator-free compact form and all tokens. */
    public static List<String> forms(String text) {
        String normalized = normalize(text);
        LinkedHashSet<String> forms = new LinkedHashSet<>();
        if (!normalized.isEmpty()) {
            forms.add(normalized);
            StringBuilder compact = new StringBuilder();
            normalized.codePoints().filter(Character::isLetterOrDigit).forEach(compact::appendCodePoint);
            if (compact.length() > 0) {
                forms.add(compact.toString());
            }
            forms.addAll(tokens(normalized));
        }
        return List.copyOf(forms);
    }
}
