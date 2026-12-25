package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.architect.mm.guided.MmConfirmation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** Manual step-by-step guidance derived from BuildPlan; it never clicks, moves the player or charges items. */
public record MmManualGuide(String planId, String planHash, MmDegradeReason reason, String code,
        List<String> steps, List<MmConfirmation> confirmations, String evidence) {
    public MmManualGuide {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(reason); Objects.requireNonNull(code);
        steps = List.copyOf(Objects.requireNonNull(steps)); confirmations = List.copyOf(Objects.requireNonNull(confirmations));
        evidence = evidence == null ? "" : evidence;
        if (steps.isEmpty() || confirmations.isEmpty()) throw new IllegalArgumentException("manual guide needs steps and confirmations");
    }
    public static MmManualGuide from(BuildPlan plan, MmDegradeDecision decision) {
        Objects.requireNonNull(plan); Objects.requireNonNull(decision);
        if (decision.fallback()!=MmFallback.MANUAL_GUIDE) throw new IllegalArgumentException("manual guide requires a MANUAL_GUIDE decision");
        List<String> steps = new ArrayList<>();
        steps.add("MANUAL fallback only: RTS has not started a task, placed, removed or claimed any receipt. Player performs each step and explicitly confirms.");
        steps.add("Reason " + decision.reason().name() + " " + decision.code() + ": " + decision.detail());
        TreeMap<ItemKey,Integer> mats = new TreeMap<>(Comparator.comparing(ItemKey::canonical)); mats.putAll(plan.materialCost());
        StringBuilder m=new StringBuilder("Prepare materials yourself: ");
        if(mats.isEmpty())m.append("none"); else { boolean first=true; for(var e:mats.entrySet()){if(!first)m.append(", ");first=false;m.append(e.getKey().canonical()).append(" x").append(e.getValue());}}
        steps.add(m.toString());
        for (BuildStep s:plan.steps()) {
            StringBuilder sb=new StringBuilder("Step "+s.index()+" "+s.kind()+" dependsOn="+s.dependsOn()+" atomic="+s.atomic()+": ");
            if(s.cells().isEmpty())sb.append("no world cells; verify the expected state manually");
            else { boolean first=true; for(PlacementCell c:s.cells()){if(!first)sb.append("; ");first=false;sb.append("at=").append(c.target()).append(" expected=").append(c.expectedBlockId()).append("@").append(c.expectedMeta()).append(" config=").append(c.expectedConfig()).append(" action=").append(c.action());}}
            steps.add(sb.toString());
        }
        steps.add("After each manual operation reread the actual world; no MM native completion, plan status or link is accepted as an RTS receipt.");
        List<MmConfirmation> confirmations = List.of(MmConfirmation.values());
        String evidence = "manual plan="+plan.planId()+";planHash="+plan.planHash()+";reason="+decision.reason()+";code="+decision.code()+";revision="+plan.worldRevision()+";detail="+decision.detail();
        return new MmManualGuide(plan.planId(),plan.planHash(),decision.reason(),decision.code(),steps,confirmations,evidence);
    }
}
