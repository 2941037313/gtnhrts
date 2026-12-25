package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.OccupancyKind;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.core.perm.Capabilities;
import com.gtnhrts.rts.core.perm.PermissionDecision;
import com.gtnhrts.rts.core.perm.PermissionService;
import com.gtnhrts.rts.core.perm.PlayerCheck;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Stateless composition of injected protection sources, WorkInProgressGuard and OccupancyLedger
 * protection declarations. P047 passive policy must be injected as a PASSIVE/PASSIVE_LINE provider;
 * if no passive source answers, the gate is conservatively UNKNOWN rather than fail-open.
 */
public final class SafetyPolicy implements ProtectionPolicy {
    private final PermissionService permissions;
    private final List<ProtectionSourceProvider> providers;
    private final WorkInProgressGuard wip;
    private final OccupancyLedger ledger;
    public SafetyPolicy(PermissionService permissions, List<? extends ProtectionSourceProvider> providers, WorkInProgressGuard wip, OccupancyLedger ledger) {
        this.permissions=Objects.requireNonNull(permissions,"permissions");
        this.providers=List.copyOf(Objects.requireNonNull(providers,"providers"));
        this.wip=wip; this.ledger=ledger;
    }
    public SafetyPolicy(PermissionService permissions, List<? extends ProtectionSourceProvider> providers, WorkInProgressGuard wip) {
        this(permissions,providers,wip,null);
    }
    public SafetyVerdict evaluate(SafetyRequest request) {
        Objects.requireNonNull(request,"request"); long rev=request.worldRevision();
        PermissionDecision pd;
        try { pd=permissions.checkPlayer(new PlayerCheck(request.actor(),request.scope(),Capabilities.BUILD_MODIFY,request.origin())); }
        catch (RuntimeException failure) { pd=null; }
        if (pd==null) return SafetyCodes.unknown(SafetyCodes.PERMISSION_DENIED,null,"permission check unavailable",rev);
        if (!pd.allowed())
            return new SafetyVerdict(ProtectionDecision.DENY,null,SafetyCodes.PERMISSION_DENIED,pd.messageKey(),pd.reasonCode(),List.of(pd.reasonCode()),rev);
        if (request.action()==SafetyAction.CANCEL) return SafetyCodes.allow(null,rev);
        SafetyVerdict protection=compose(request.target(),request.action(),rev);
        if (!protection.allowed()) return protection;
        if (ledger!=null) {
            String owner=request.actor().toString();
            OccupancyKind kind=switch(request.action()) { case REMOVE,DEMOLISH -> OccupancyKind.DEMOLITION; default -> OccupancyKind.BUILD_JOB; };
            List<OccupancyConflict> conflicts=ledger.conflicts(request.target(),owner,kind,rev);
            if (!conflicts.isEmpty()) {
                List<String> refs=new ArrayList<>(); for(OccupancyConflict c:conflicts) refs.add(c.kind()+":"+c.code()+(c.stale()?":stale":":occupied"));
                return SafetyCodes.deny(SafetyCodes.BUILD_BLOCKED,null,"explicit occupancy conflict",refs,rev);
            }
        }
        return SafetyCodes.allow(null,rev);
    }
    private SafetyVerdict compose(GridPos pos,SafetyAction action,long rev) {
        List<ProtectionVerdict> findings=new ArrayList<>();
        List<String> conflicts=new ArrayList<>();
        boolean passiveAnswered=false;
        for (ProtectionSourceProvider p:providers) {
            ProtectionVerdict v;
            try { v=p.check(pos,action,rev); } catch (RuntimeException failure) { v=new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,"protection provider failure"); }
            if (v==null) v=new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,"protection provider returned no verdict");
            findings.add(v);
            if (v.source()==ProtectionSource.PASSIVE || v.source()==ProtectionSource.PASSIVE_LINE) passiveAnswered=true;
            if (v.decision()!=ProtectionDecision.ALLOW) conflicts.add(v.source().name()+":"+v.reason());
        }
        if (wip!=null) {
            ProtectionVerdict v=wip.check(pos,action,rev); findings.add(v);
            if (v.decision()!=ProtectionDecision.ALLOW) conflicts.add(v.source().name()+":"+v.reason());
        }
        if (ledger!=null) {
            ProtectionVerdict v=ledger.check(pos,action,rev); findings.add(v);
            if (v.decision()!=ProtectionDecision.ALLOW) conflicts.add(v.source().name()+":"+v.reason());
        }
        if (!passiveAnswered) {
            findings.add(new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,"no passive protection source answered"));
            conflicts.add("PASSIVE:no passive protection source answered");
        }
        ProtectionVerdict deny=null, unknown=null;
        for (ProtectionVerdict v:findings) {
            if (v.decision()==ProtectionDecision.DENY && deny==null) deny=v;
            if (v.decision()==ProtectionDecision.UNKNOWN && unknown==null) unknown=v;
        }
        if (deny!=null) return new SafetyVerdict(ProtectionDecision.DENY,deny.source(),SafetyCodes.PROTECTION_DENIED,SafetyCodes.messageKey(SafetyCodes.PROTECTION_DENIED),deny.reason(),conflicts,rev);
        if (unknown!=null) return new SafetyVerdict(ProtectionDecision.UNKNOWN,unknown.source(),SafetyCodes.PROTECTION_UNKNOWN,SafetyCodes.messageKey(SafetyCodes.PROTECTION_UNKNOWN),unknown.reason(),conflicts,rev);
        return SafetyCodes.allow(null,rev);
    }
    @Override public ProtectionVerdict check(GridPos pos, String action, long revision) {
        Objects.requireNonNull(pos,"pos"); if (revision<0) throw new IllegalArgumentException("revision must be >= 0");
        SafetyAction parsed;
        try { parsed=SafetyAction.valueOf(Objects.requireNonNull(action,"action").trim().toUpperCase(Locale.ROOT)); }
        catch (RuntimeException invalid) { return new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE,"RTS-BLD-018 unknown action"); }
        if (parsed==SafetyAction.CANCEL) return new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.IN_PROGRESS,"cancel does not modify world");
        SafetyVerdict v=compose(pos,parsed,revision);
        return new ProtectionVerdict(v.decision(),v.source()==null?ProtectionSource.PASSIVE:v.source(),
                v.code().isEmpty()?"allowed":v.code()+":"+v.detail());
    }
}
