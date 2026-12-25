package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.List;
import java.util.Objects;

/** Structured safety result; conflicts are opaque owner/source references and never secret content. */
public record SafetyVerdict(ProtectionDecision decision, ProtectionSource source, String code,
        String messageKey, String detail, List<String> conflicts, long checkedRevision) {
    public SafetyVerdict {
        Objects.requireNonNull(decision); code = code == null ? "" : code; messageKey = messageKey == null ? "" : messageKey;
        detail = detail == null ? "" : detail; conflicts = List.copyOf(Objects.requireNonNull(conflicts));
        if (checkedRevision < 0) throw new IllegalArgumentException("checkedRevision must be >= 0");
        if (decision == ProtectionDecision.ALLOW && (!code.isEmpty() || !messageKey.isEmpty())) throw new IllegalArgumentException("allow carries no code");
    }
    public boolean allowed() { return decision == ProtectionDecision.ALLOW; }
    public ProtectionVerdict asProtectionVerdict() {
        if (source == null) throw new IllegalStateException("verdict has no protection source");
        return new ProtectionVerdict(decision, source, code.isEmpty() ? detail : code + ":" + detail);
    }
}
