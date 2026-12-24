package com.gtnhrts.rts.ui.core.theme;

import com.gtnhrts.rts.api.ui.ThemeTokens;
import java.util.List;
import java.util.Objects;

/** Result of resolving a definition; filledKeys records missing, invalid or ignored keys. */
public record ThemeResolution(
        ThemeTokens tokens,
        boolean accepted,
        String code,
        String messageKey,
        List<String> filledKeys) {

    public ThemeResolution {
        Objects.requireNonNull(tokens, "tokens");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        filledKeys = List.copyOf(Objects.requireNonNull(filledKeys, "filledKeys"));
        if (!accepted && (code.isEmpty() || messageKey.isEmpty())) {
            throw new IllegalArgumentException("Rejected resolution needs code and messageKey");
        }
        if (!code.isEmpty() && messageKey.isEmpty()) {
            throw new IllegalArgumentException("Diagnostic code needs a messageKey");
        }
    }
}
