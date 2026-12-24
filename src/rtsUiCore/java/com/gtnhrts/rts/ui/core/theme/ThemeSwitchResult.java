package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.Objects;

/** Result of a controller switch; rejected switches return fallback tokens and never an invalid active theme. */
public record ThemeSwitchResult(
        boolean accepted,
        String code,
        String messageKey,
        ThemeTokens tokens,
        long revision) {

    public ThemeSwitchResult {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(tokens, "tokens");
        if (revision < 1L) {
            throw new IllegalArgumentException("revision must be >= 1");
        }
        if (!accepted && (code.isEmpty() || messageKey.isEmpty())) {
            throw new IllegalArgumentException("Rejected switch needs code and messageKey");
        }
        if (!code.isEmpty() && messageKey.isEmpty()) {
            throw new IllegalArgumentException("Diagnostic code needs a messageKey");
        }
    }
}
