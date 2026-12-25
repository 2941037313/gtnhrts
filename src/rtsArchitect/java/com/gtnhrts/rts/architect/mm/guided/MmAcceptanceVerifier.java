package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildSite;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.FormationResult;
import com.gtnhrts.rts.api.build.FormationState;
import com.gtnhrts.rts.api.build.FormationVerifier;
import com.gtnhrts.rts.api.build.MmAcceptance;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.StructureSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Read-back acceptance only: native completion messages, a plan or a projection are never receipts. */
public final class MmAcceptanceVerifier {
    public record Result(MmAcceptance acceptance, MmAcceptanceOutcome outcome, String code, String messageKey,
            MmGuidedEvidence evidence) {
        public Result {
            Objects.requireNonNull(acceptance); Objects.requireNonNull(outcome); Objects.requireNonNull(evidence);
            code = code == null ? "" : code; messageKey = messageKey == null ? "" : messageKey;
        }
        public boolean complete() { return outcome==MmAcceptanceOutcome.COMPLETE; }
    }
    private MmAcceptanceVerifier() { }
    public static Result verify(BuildPlan plan, MmReadback readback, FormationVerifier formation,
            StructureSpec structure, BuildSite site, BuildWorldView view) {
        Objects.requireNonNull(plan); Objects.requireNonNull(readback);
        Comparator<GridPos> order=Comparator.comparingInt(GridPos::x).thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
        LinkedHashMap<GridPos,PlacementCell> expected=new LinkedHashMap<>();
        LinkedHashSet<Integer> copies=new LinkedHashSet<>();
        for (BuildStep step:plan.steps()) for (PlacementCell cell:step.cells()) { expected.put(cell.target(),cell); copies.add(cell.copyIndex()); }
        List<GridPos> expectedOrder=new ArrayList<>(expected.keySet()); expectedOrder.sort(order);
        List<GridPos> matched=new ArrayList<>();
        List<GridPos> remaining=new ArrayList<>();
        boolean unknown=false, stale=false, badStructure=false;
        if (!plan.planId().equals(readback.planId()) || !plan.planHash().equals(readback.planHash())
                || plan.worldRevision()!=readback.worldRevision()) stale=true;
        try { if (view==null || view.revision()!=readback.worldRevision()) stale=true; } catch (RuntimeException failure) { stale=true; }
        if (site!=null && site.worldRevision()!=plan.worldRevision()) stale=true;
        if (site!=null && site.dimension()!=plan.dimension()) badStructure=true;
        Map<GridPos,Integer> multiplicity=new LinkedHashMap<>();
        for (MmReadback.CellReading reading:readback.cells()) multiplicity.merge(reading.pos(),1,Integer::sum);
        for (GridPos pos:expectedOrder) {
            if (!readback.cells().stream().anyMatch(c->c.pos().equals(pos))) { remaining.add(pos); unknown=true; continue; }
        }
        for (MmReadback.CellReading reading:readback.cells()) {
            if (!expected.containsKey(reading.pos()) || multiplicity.getOrDefault(reading.pos(),0)!=1) { unknown=true; continue; }
            if (reading.status()==MmReadback.Status.MATCHED) matched.add(reading.pos()); else remaining.add(reading.pos());
            if (!reading.readable()) unknown=true;
        }
        matched.sort(order); remaining=remaining.stream().distinct().sorted(order).toList();
        FormationState state=FormationState.UNKNOWN;
        List<String> formationEvidence=new ArrayList<>();
        if (!stale && formation!=null && structure!=null && site!=null && view!=null) {
            List<Integer> indices=copies.isEmpty()?List.of(0):new ArrayList<>(copies);
            state=FormationState.FORMED;
            for (int copy:indices) {
                try {
                    FormationResult r=formation.verify(structure,site,copy,view);
                    if (r==null) { state=FormationState.UNKNOWN; break; }
                    formationEvidence.add("copy="+copy+":"+r.state()+":"+r.evidence());
                    if (r.state()==FormationState.UNKNOWN) { state=FormationState.UNKNOWN; break; }
                    if (r.state()==FormationState.INCOMPLETE) state=FormationState.INCOMPLETE;
                } catch (RuntimeException failure) { state=FormationState.UNKNOWN; break; }
            }
        }
        MmAcceptanceOutcome outcome; String code; String detail;
        if (stale) { outcome=MmAcceptanceOutcome.UNVERIFIED; code="RTS-BLD-035"; detail="stale plan/readback/world revision"; }
        else if (badStructure) { outcome=MmAcceptanceOutcome.UNVERIFIED; code="RTS-BLD-015"; detail="dimension mismatch between plan and site"; }
        else if (readback.interrupted()) { outcome=MmAcceptanceOutcome.INTERRUPTED; code="RTS-BLD-030"; detail="native guidance interrupted: "+readback.interruptionDetail(); }
        else if (unknown || matched.isEmpty() && remaining.isEmpty()) { outcome=MmAcceptanceOutcome.UNVERIFIED; code="RTS-BLD-031"; detail="readback incomplete, unreadable or out of range"; }
        else if (matched.isEmpty()) { outcome=MmAcceptanceOutcome.NOT_APPLIED; code=""; detail="no target matched yet"; }
        else if (!remaining.isEmpty()) {
            outcome=MmAcceptanceOutcome.PARTIAL; code="RTS-BLD-012"; detail="readable partial completion";
            if (state==FormationState.UNKNOWN) { outcome=MmAcceptanceOutcome.UNVERIFIED; code="RTS-BLD-031"; detail="formation not confirmed for partial readback"; }
        }
        else if (state!=FormationState.FORMED) { outcome=MmAcceptanceOutcome.UNVERIFIED; code="RTS-BLD-031"; detail="world matches but formation is "+state; }
        else { outcome=MmAcceptanceOutcome.COMPLETE; code=""; detail="all targets matched and formation FORMED"; }
        MmGuidedEvidence evidence=MmGuidedEvidence.from(readback,"outcome="+outcome+";formation="+state+";matched="+matched.size()+";remaining="+remaining.size()+";"+detail);
        String text=evidence.toString()+";formation="+String.join("|",formationEvidence);
        MmAcceptance acceptance=new MmAcceptance(state,List.copyOf(matched),List.copyOf(remaining),text);
        return new Result(acceptance,outcome,code,code.isEmpty()?"":MmMappingIssue.key(code),evidence);
    }
}
