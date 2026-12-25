package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.api.build.OccupancyKind;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only demolition risk assessment; never takes contents, stops machines or rolls back. */
public final class DemolitionRiskAssessor {
    private final ProtectionPolicy protection;
    private final OccupancyLedger ledger;
    private final WorkInProgressGuard wip;
    private final ContainerFactsSource containers;
    public DemolitionRiskAssessor(ProtectionPolicy protection, OccupancyLedger ledger, WorkInProgressGuard wip, ContainerFactsSource containers) {
        this.protection=Objects.requireNonNull(protection,"protection"); this.ledger=ledger; this.wip=wip; this.containers=containers;
    }
    private static final Comparator<GridPos> POS_ORDER=Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
    private static List<GridPos> sorted(Set<GridPos> values) { if(values==null)return List.of(); List<GridPos> out=new ArrayList<>(values); out.sort(POS_ORDER); return List.copyOf(out); }
    public DemolitionImpact assess(DemolitionOrder order, Map<GridPos,ToolFacts> toolFacts, Set<GridPos> attachments,
            Set<GridPos> dependents, long revision, boolean irreversibleAlreadyHappened) {
        Objects.requireNonNull(order,"order"); if(revision<0)throw new IllegalArgumentException("revision must be >= 0");
        List<DemolitionTarget> all=order.targets(); boolean truncated=all.size()>DemolitionOrder.MAX_CHAIN_REMOVE;
        List<DemolitionTarget> targets=truncated?all.subList(0,DemolitionOrder.MAX_CHAIN_REMOVE):all;
        List<GridPos> truncatedTargets=new ArrayList<>(); if(truncated)for(int i=DemolitionOrder.MAX_CHAIN_REMOVE;i<all.size();i++)truncatedTargets.add(all.get(i).pos());
        LinkedHashSet<DemolitionRisk> risks=new LinkedHashSet<>(); List<SafetyVerdict> blockers=new ArrayList<>();
        LinkedHashSet<GridPos> containerPos=new LinkedHashSet<>(), usagePos=new LinkedHashSet<>(); LinkedHashSet<String> sourceLines=new LinkedHashSet<>();
        List<ProtectionVerdict> protectionFindings=new ArrayList<>(); boolean stale=false, incomplete=false;
        if(!order.confirmed()) { risks.add(DemolitionRisk.UNCONFIRMED); blockers.add(SafetyCodes.deny(SafetyCodes.DEMOLITION_UNCONFIRMED,null,"demolition order is not confirmed",List.of(),revision)); }
        if(truncated) {
            risks.add(DemolitionRisk.CHAIN_TRUNCATED);
            SafetyVerdict limit=SafetyCodes.unknown(SafetyCodes.LIMIT_EXCEEDED,null,"chain exceeds 512 targets; explicit target list and confirmation required",revision);
            blockers.add(limit); incomplete=true;
        }
        List<GridPos> attachmentsSorted=sorted(attachments), dependentsSorted=sorted(dependents);
        for(DemolitionTarget target:targets) {
            GridPos pos=target.pos();
            ProtectionVerdict pv=protection.check(pos,"DEMOLISH",revision);
            protectionFindings.add(pv);
            if(pv.decision()==ProtectionDecision.DENY) { risks.add(DemolitionRisk.PROTECTED); blockers.add(SafetyCodes.deny(SafetyCodes.PROTECTION_DENIED,pv.source(),pv.reason(),List.of(pv.source().name()),revision)); }
            else if(pv.decision()==ProtectionDecision.UNKNOWN) { risks.add(DemolitionRisk.PROTECTION_UNKNOWN); blockers.add(SafetyCodes.unknown(SafetyCodes.PROTECTION_UNKNOWN,pv.source(),pv.reason(),revision)); incomplete=true; }
            if(ledger!=null) {
                List<OccupancyConflict> conflicts=ledger.conflicts(pos,"demolition:"+order.orderId(),OccupancyKind.DEMOLITION,revision);
                if(!conflicts.isEmpty()) { risks.add(DemolitionRisk.OCCUPIED); List<String> refs=new ArrayList<>(); for(OccupancyConflict c:conflicts)refs.add(c.kind()+":"+c.code()); blockers.add(SafetyCodes.deny(SafetyCodes.BUILD_BLOCKED,null,"explicit occupancy prevents demolition",refs,revision)); }
            }
            if(wip!=null) {
                ProtectionVerdict wv=wip.check(pos,SafetyAction.DEMOLISH,revision);
                if(wv.decision()==ProtectionDecision.DENY) { risks.add(DemolitionRisk.WORK_IN_PROGRESS); blockers.add(SafetyCodes.deny(SafetyCodes.PROTECTION_DENIED,ProtectionSource.IN_PROGRESS,wv.reason(),List.of("IN_PROGRESS"),revision)); Optional<WorkFacts> wf=wip.observe(pos,revision); if(wf.isPresent())sourceLines.add(wf.get().source()); }
                else if(wv.decision()==ProtectionDecision.UNKNOWN) { risks.add(DemolitionRisk.WORK_UNKNOWN); blockers.add(SafetyCodes.unknown(SafetyCodes.PROTECTION_UNKNOWN,ProtectionSource.IN_PROGRESS,wv.reason(),revision)); incomplete=true; }
            }
            if(containers==null) { risks.add(DemolitionRisk.CONTAINER_UNKNOWN); blockers.add(SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,"container facts source unavailable",revision)); incomplete=true; }
            else {
                ContainerFacts cf;
                try { Optional<ContainerFacts> o=containers.read(pos,revision); cf=o==null?null:o.orElse(null); } catch(RuntimeException failure) { cf=null; }
                if(cf!=null && cf.present()) {
                    containerPos.add(pos);
                    if(!cf.contentsKnown() || !cf.freshTrusted(revision)) { risks.add(DemolitionRisk.CONTAINER_UNKNOWN); blockers.add(SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,"container contents or confidence unknown",revision)); incomplete=true; }
                    else {
                        if(cf.inUse()) { usagePos.add(pos); risks.add(DemolitionRisk.IN_USE); blockers.add(SafetyCodes.deny(SafetyCodes.PROTECTION_DENIED,ProtectionSource.IN_PROGRESS,"container in use",List.of("IN_USE"),revision)); }
                        if(cf.activeProcess()) { usagePos.add(pos); risks.add(DemolitionRisk.ACTIVE_PROCESS); blockers.add(SafetyCodes.deny(SafetyCodes.PROTECTION_DENIED,ProtectionSource.IN_PROGRESS,"container active process",List.of("ACTIVE_PROCESS"),revision)); }
                        if(!cf.empty()) risks.add(DemolitionRisk.CONTAINER_CONTENTS_PRESENT);
                    }
                }
            }
            ToolFacts tf=toolFacts==null?null:toolFacts.get(pos);
            if(tf==null || !tf.target().pos().equals(pos)) { risks.add(DemolitionRisk.TOOL_UNSAFE); blockers.add(SafetyCodes.unknown(SafetyCodes.BUILD_BLOCKED,null,"tool facts unavailable for target",revision)); incomplete=true; }
            else {
                SafetyVerdict tv=ToolGuard.check(tf);
                if(!tv.allowed()) {
                    if(SafetyCodes.TARGET_STALE.equals(tv.code())) { risks.add(DemolitionRisk.TARGET_STALE); stale=true; }
                    else risks.add(DemolitionRisk.TOOL_UNSAFE);
                    blockers.add(tv); if(tv.decision()==ProtectionDecision.UNKNOWN)incomplete=true;
                }
            }
        }
        if(!attachmentsSorted.isEmpty() || !dependentsSorted.isEmpty()) {
            risks.add(DemolitionRisk.DEPENDENCIES_UNRESOLVED);
            blockers.add(SafetyCodes.deny(SafetyCodes.BUILD_BLOCKED,null,"attachments or dependents must be removed first",List.of("dependencies"),revision));
        }
        boolean repairRequired=irreversibleAlreadyHappened; boolean irreversible=irreversibleAlreadyHappened;
        if(irreversibleAlreadyHappened) risks.add(DemolitionRisk.IRREVERSIBLE_REPAIR_REQUIRED);
        return new DemolitionImpact(order.orderId(),order.dimension(),List.copyOf(targets),attachmentsSorted,sorted(containerPos),
                sorted(usagePos),List.copyOf(sourceLines),List.copyOf(protectionFindings),dependentsSorted,List.copyOf(risks),
                repairRequired,irreversible,stale,List.copyOf(blockers),!incomplete,truncated,List.copyOf(truncatedTargets));
    }
}
