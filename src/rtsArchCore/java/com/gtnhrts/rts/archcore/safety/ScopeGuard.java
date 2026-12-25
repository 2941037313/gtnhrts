package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionService;
import com.gtnhrts.rts.core.perm.PlayerCheck;
import java.util.List;
import java.util.Objects;

/** Scope verdicts use BUILD_BLOCKED(032) only; they can never grant protection or bypass it. */
public final class ScopeGuard {
    private final BuildScopePort port; private final PermissionService permissions;
    public ScopeGuard(BuildScopePort port, PermissionService permissions) { this.port=Objects.requireNonNull(port,"port"); this.permissions=Objects.requireNonNull(permissions,"permissions"); }
    public SafetyVerdict check(ScopeRequest request) {
        Objects.requireNonNull(request,"request");
        PermissionDecision d;
        try { d=permissions.checkPlayer(new PlayerCheck(request.actor(),request.scope(),Capabilities.BUILD_MODIFY,request.origin())); }
        catch (RuntimeException failure) { d=null; }
        if (d==null) return SafetyCodes.unknown(SafetyCodes.PERMISSION_DENIED,null,"permission check unavailable",request.worldRevision());
        if (!d.allowed()) return new SafetyVerdict(ProtectionDecision.DENY,null,SafetyCodes.PERMISSION_DENIED,d.messageKey(),d.reasonCode(),List.of(d.reasonCode()),request.worldRevision());
        ScopeVerdict v;
        try { v=port.check(request); } catch (RuntimeException failure) { return SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,"scope port failure",request.worldRevision()); }
        if (v==null) return SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,"scope port returned no verdict",request.worldRevision());
        if (v.decision()==ProtectionDecision.ALLOW) return SafetyCodes.allow(null,request.worldRevision());
        String detail=v.code()+":"+v.detail();
        if (v.decision()==ProtectionDecision.DENY) return new SafetyVerdict(ProtectionDecision.DENY,null,SafetyCodes.BUILD_BLOCKED,SafetyCodes.messageKey(SafetyCodes.BUILD_BLOCKED),detail,List.of(v.code()),request.worldRevision());
        return SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,detail,request.worldRevision());
    }
}
