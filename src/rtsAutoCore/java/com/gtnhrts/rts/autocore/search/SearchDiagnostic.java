package com.gtnhrts.rts.autocore.search;

import java.util.Objects;

/** Stable non-sensitive index diagnostic (no inventory/history/player data). */
public record SearchDiagnostic(String code, String messageKey, String detail) {
    public static final String CODE_BUILDING = "RTS-SEARCH-001";
    public static final String CODE_BUILD_FAILED = "RTS-SEARCH-002";
    public static final String CODE_SOURCE_SKIPPED = "RTS-SEARCH-003";
    public static final String CODE_PINYIN_UNAVAILABLE = "RTS-SEARCH-004";
    public static final String KEY_BUILDING = "rts.automation.search.diag.building";
    public static final String KEY_BUILD_FAILED = "rts.automation.search.diag.buildFailed";
    public static final String KEY_SOURCE_SKIPPED = "rts.automation.search.diag.sourceSkipped";
    public static final String KEY_PINYIN_UNAVAILABLE = "rts.automation.search.diag.pinyinUnavailable";

    public SearchDiagnostic {
        if (code == null || !code.matches("RTS-SEARCH-\\d{3}") || messageKey == null
                || !messageKey.matches("rts\\.automation\\.search\\.[a-z][A-Za-z0-9._-]{0,63}")
                || detail == null || detail.isBlank() || detail.length() > 128) {
            throw new IllegalArgumentException("invalid search diagnostic");
        }
    }
}
