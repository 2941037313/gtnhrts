package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.MmState;
import com.gtnhrts.rts.api.build.ToolCapability;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.architect.mm.guided.MmMapping;
import com.gtnhrts.rts.architect.mm.guided.MmMappingIssue;
import com.gtnhrts.rts.architect.mm.guided.MmPlanMapper;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Native decision tree consuming P100/P101 only. Failure returns a degrade decision + evidence,
 * never a native plan, never starts an RTS task and never simulates confirmation/execution.
 */
public final class MmNativePlanMapper {
    public record Request(MmPlanMapper.Request mappingRequest, Set<MmNativeFeature> requestedFeatures,
            List<MmSmartCopyPolicy.CellFacts> sourceCells, boolean rtsNativeAvailable) {
        public Request {
            Objects.requireNonNull(mappingRequest); requestedFeatures = requestedFeatures == null ? Set.of() : Set.copyOf(requestedFeatures);
            sourceCells = sourceCells == null ? List.of() : List.copyOf(sourceCells);
        }
    }
    public record Result(MmMapping mapping, MmNativePlan plan, MmDegradeDecision degrade, MmManualGuide manualGuide,
            MmSmartCopyPolicy.Verdict smartCopy, MmNativeAdapter.CapabilityReport capability, MmNativeAdapter.Evidence evidence) {
        public Result {
            Objects.requireNonNull(mapping); Objects.requireNonNull(capability); Objects.requireNonNull(evidence);
            if ((plan == null) == (degrade == null)) throw new IllegalArgumentException("exactly one of plan/degrade must be present");
        }
        public boolean nativeAvailable() { return plan != null && degrade == null; }
    }
    private MmNativePlanMapper() { }
    public static Result map(Request request, MmNativeAdapter adapter) { return map(request, adapter, CancelToken.none()); }
    public static Result map(Request request, MmNativeAdapter adapter, CancelToken token) {
        Objects.requireNonNull(request); Objects.requireNonNull(adapter);
        MmPlanMapper.Request mr=request.mappingRequest(); BuildPlan plan=mr.plan(); MmState mm=mr.mmState(); ToolCapability cap=mr.capability();
        CancelToken cancel=token == null ? CancelToken.none() : token; if(cancel.isCancelled())throw new java.util.concurrent.CancellationException("native mapping cancelled");
        long rev=Math.max(0L,mr.worldRevision());
        MmNativeAdapter.CapabilityReport report=adapter.inspect(mm,cap);
        if (!report.valid()) return failed(mr, plan, mm, report, MmDegradeReason.MM_UNAVAILABLE == report.reason() ? report.reason() : report.reason(),
                report.detail(), request, rev);
        MmMapping mapping=MmPlanMapper.map(mr,cancel);
        MmNativeAdapter.Evidence evidence=MmNativeAdapter.Evidence.of(plan,mm,report.confirmed(),rev,report.source(),"native feature observation");
        if (!mapping.executable()) {
            String code=mapping.issues().isEmpty()?"RTS-BLD-032":mapping.issues().get(0).code();
            MmDegradeReason reason=MmDegradePolicy.reasonForIssueCode(code);
            String detail=mapping.issues().isEmpty()?"P101 mapping is not executable":mapping.issues().get(0).detail();
            MmDegradeDecision decision=MmDegradePolicy.decide(reason,request.rtsNativeAvailable(),evidence,detail);
            return new Result(mapping,null,decision,decision.fallback()==MmFallback.MANUAL_GUIDE?MmManualGuide.from(plan,decision):null,null,report,evidence);
        }
        Set<MmNativeFeature> features=request.requestedFeatures().isEmpty()?report.confirmed():request.requestedFeatures();
        for (MmNativeFeature feature:features) if(!report.confirmed().contains(feature)) {
            MmDegradeReason reason=MmDegradeReason.FEATURE_NOT_OBSERVED;
            String detail="requested native feature was not confirmed by read-only observation: "+feature.name();
            MmDegradeDecision decision=MmDegradePolicy.decide(reason,request.rtsNativeAvailable(),evidence,detail);
            return new Result(mapping,null,decision,decision.fallback()==MmFallback.MANUAL_GUIDE?MmManualGuide.from(plan,decision):null,null,report,evidence);
        }
        MmSmartCopyPolicy.Verdict smart=MmSmartCopyPolicy.assess(features,request.sourceCells());
        if(!smart.allowed()) {
            MmDegradeDecision decision=MmDegradePolicy.decide(smart.reasons(),request.rtsNativeAvailable(),evidence,smart.detail());
            return new Result(mapping,null,decision,decision.fallback()==MmFallback.MANUAL_GUIDE?MmManualGuide.from(plan,decision):null,smart,report,evidence);
        }
        if(cancel.isCancelled())throw new java.util.concurrent.CancellationException("native mapping cancelled");
        MmNativePlan nativePlan=new MmNativePlan(mapping.planId(),mapping.planHash(),mapping.placeMode(),Set.copyOf(features),
                mapping.coordA(),mapping.coordB(),mapping.coordC(),mapping.arraySpan(),mapping.transform(),mapping.targetDimension(),
                mapping.worldRevision(),true,mapping.confirmations(),mapping);
        evidence=new MmNativeAdapter.Evidence(evidence.planId(),evidence.planHash(),evidence.modVersion(),evidence.placeMode(),Set.copyOf(features),evidence.worldRevision(),evidence.observedAtTick(),evidence.source(),"native plan prepared; readback required");
        return new Result(mapping,nativePlan,null,null,smart,report,evidence);
    }
    private static Result failed(MmPlanMapper.Request mr,BuildPlan plan,MmState mm,MmNativeAdapter.CapabilityReport report,
            MmDegradeReason reason,String detail,Request request,long rev) {
        MmNativeAdapter.Evidence evidence=MmNativeAdapter.Evidence.of(plan,mm,report.confirmed(),rev,report.source(),detail);
        MmDegradeDecision decision=MmDegradePolicy.decide(reason,request.rtsNativeAvailable(),evidence,detail);
        // Mapping itself is not entered when capability/version is unavailable; a blocked placeholder is intentionally not fabricated.
        MmMapping mapping=MmPlanMapper.map(mr);
        return new Result(mapping,null,decision,decision.fallback()==MmFallback.MANUAL_GUIDE?MmManualGuide.from(plan,decision):null,null,report,evidence);
    }
}
