package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import java.util.Objects;

/** Result from BuildScopePort; upstream RTS-POL-* codes are carried as opaque diagnostics. */
public record ScopeVerdict(ProtectionDecision decision, String code, String messageKey, String detail) {
    public ScopeVerdict {
        Objects.requireNonNull(decision); code=code==null?"":code; messageKey=messageKey==null?"":messageKey; detail=detail==null?"":detail;
    }
    public static ScopeVerdict allow() { return new ScopeVerdict(ProtectionDecision.ALLOW,"","",""); }
    public static ScopeVerdict deny(String code,String messageKey,String detail) { return new ScopeVerdict(ProtectionDecision.DENY,code,messageKey,detail); }
    public static ScopeVerdict unknown(String code,String messageKey,String detail) { return new ScopeVerdict(ProtectionDecision.UNKNOWN,code,messageKey,detail); }
}
