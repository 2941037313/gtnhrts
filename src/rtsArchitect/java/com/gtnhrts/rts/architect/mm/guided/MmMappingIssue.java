package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/** Stable-code issue for mapping/session validation; never carries a substituted lower-priority code. */
public record MmMappingIssue(String code, String messageKey, String detail, GridPos pos) {
    public MmMappingIssue {
        Objects.requireNonNull(code); Objects.requireNonNull(detail); messageKey = messageKey == null ? key(code) : messageKey;
    }
    public static MmMappingIssue of(String code, String detail, GridPos pos) { return new MmMappingIssue(code, key(code), detail, pos); }
    public static String key(String code) {
        String n = code == null ? "" : code.substring(code.lastIndexOf('-') + 1);
        return "rts.architect.mm.guided.code." + n;
    }
}
