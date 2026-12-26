package com.gtnhrts.rts.test.autocore.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.plan.core.*;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import com.gtnhrts.rts.autocore.plan.diag.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Typed-evidence P063 proofs, driven by the real P057 solver wherever possible. */
public final class ShortageProofTest {
    public static final ResourceKey CORE = new ItemKey("test:core", 0, "");
    public static final RecipeId MAKE_CORE = new RecipeId("gt:make_core");
    private static PlanCoreDraft solve(ItemKey product, Map<ItemKey,Integer> stock, List<Recipe> recipes, List<String> stations) {
        LinkedHashMap<ResourceKey,Integer> amounts = new LinkedHashMap<>(); amounts.putAll(stock);
        return new PlanCoreSolver().solve(PlanFixtures.request(new Goal(product,1), amounts, recipes, stations.stream().map(PlanFixtures::station).toList()));
    }
    private static ShortageProof proofFor(PlanCoreDraft d, ResourceKey target, ResourceKey r) {
        ShortageProofBuilder.Result result = ShortageProofBuilder.build(new ShortageProofBuilder.Input(d,target,null,null));
        assertTrue(result.complete(), () -> "typed draft not complete: " + result.diagnostics());
        return result.shortages().stream().filter(p -> p.resource().equals(r)).findFirst().orElseThrow(() -> new AssertionError("no proof for " + r + " in " + result.shortages()));
    }
    private static void code(ShortageProof p, ResourceKey target, String expected) { assertEquals(expected, CauseClassifier.codeFor(p.cause(), p.resource().equals(target))); }
    @Test void realSolverNoRecipeIsTyped003AndInventNothing(){
        ItemKey iron=PlanFixtures.item("iron"); PlanCoreDraft d=solve(iron,Map.of(),List.of(),List.of());
        assertEquals(SearchOutcome.EXHAUSTED,d.outcome()); assertTrue(d.terminal().failuresAuthoritative());
        ShortageProof p=proofFor(d,iron,iron); assertEquals(ShortageCause.NO_RECIPE,p.cause()); code(p,iron,"RTS-PLAN-003"); assertEquals(1,p.required()); assertEquals(0,p.available());
        assertTrue(p.routesConsidered().isEmpty()); assertTrue(p.alternatives().isEmpty()); assertTrue(p.proofSteps().get(0).startsWith("sum:"));
    }
    @Test void realSolverMissingRawInputIsTyped007WithRouteOutcomeAndSlot(){
        ItemKey product=PlanFixtures.item("typed_product"), ore=PlanFixtures.item("typed_ore");
        Recipe r=PlanFixtures.recipe("r:typed_product",PlanFixtures.goodGroup(),List.of(PlanFixtures.consume(ore,2)),List.of(PlanFixtures.guaranteed(product,1)));
        PlanCoreDraft d=solve(product,Map.of(),List.of(r),List.of("s1")); FailureEvidence ev=d.failures().stream().filter(f->f.resource().equals(ore)).findFirst().orElseThrow();
        assertFalse(ev.terminal().unspecified());
        ShortageProof p=proofFor(d,product,ore); code(p,product,"RTS-PLAN-007"); assertEquals(ShortageCause.NO_RECIPE,p.cause()); assertEquals(2,p.required()); assertEquals(0,p.available());
        ShortageProof parentProof=proofFor(d,product,product);
        assertTrue(parentProof.proofSteps().stream().anyMatch(s->s.startsWith("route:")&&s.endsWith(":MISSING")));
        assertNotNull(ev.rootCause());
    }
    @Test void realSolverQuantumUsesTypedSlotQuantumRootAndOutcome(){
        ItemKey product=PlanFixtures.item("quantum_product"), copper=PlanFixtures.item("quantum_copper");
        Recipe r=PlanFixtures.recipe("r:quantum_product",PlanFixtures.goodGroup(),List.of(PlanFixtures.consumeAny(List.of(copper),4,10_000,4)),List.of(PlanFixtures.guaranteed(product,1)));
        PlanCoreDraft d=solve(product,Map.of(copper,3),List.of(r),List.of("s1"));
        FailureEvidence ev=d.failures().stream().filter(f->f.resource().equals(copper)&&f.quantumBlocked()).findFirst().orElseThrow();
        assertEquals(RouteFailureCause.QUANTUM_BLOCKED,ev.rootCause()); assertTrue(ev.slotEvidence().stream().anyMatch(s->s.quantumBlocked()&&s.quantum()==4));
        ShortageProof p=proofFor(d,product,copper); assertEquals(ShortageCause.BATCH_QUANTUM,p.cause()); code(p,product,"RTS-PLAN-010"); assertEquals(4,p.required()); assertEquals(0,p.available());
        assertTrue(p.proofSteps().stream().anyMatch(s->s.endsWith(":QUANTUM"))); assertTrue(p.proofSteps().stream().anyMatch(s->s.startsWith("slot:0:")));
        assertTrue(p.proofSteps().stream().anyMatch(s->s.startsWith("alloc:"+copper.canonical()+":3")));
    }
    @Test void realSolverStageMissingToolMapsOnlyFromTypedCauseAndCode(){
        ItemKey product=PlanFixtures.item("slot_product"), stocked=PlanFixtures.item("slot_a_stocked"), tool=PlanFixtures.item("slot_z_missing_tool");
        Recipe r=PlanFixtures.recipe("r:slot_stock_product",PlanFixtures.goodGroup(),List.of(PlanFixtures.consume(stocked,1),PlanFixtures.catalyst(tool)),List.of(PlanFixtures.guaranteed(product,1)));
        PlanCoreDraft d=solve(product,Map.of(stocked,1),List.of(r),List.of("s1")); FailureEvidence ev=d.failures().stream().filter(f->f.resource().equals(tool)&&f.slotEvidence().size()==1).findFirst().orElseThrow();
        assertEquals(RouteFailureCause.STAGE_INPUT_MISSING,ev.rootCause()); assertEquals("RTS-PLAN-008",ev.candidateRoutes().get(0).code());
        ShortageProof p=proofFor(d,product,tool); assertEquals(ShortageCause.MISSING_TOOL,p.cause()); code(p,product,"RTS-PLAN-008"); assertEquals(1,p.required()); assertEquals(0,p.available());
        assertFalse(p.routesConsidered().isEmpty());
        assertTrue(p.alternatives().contains(stocked));
        assertTrue(p.proofSteps().stream().anyMatch(s->s.contains("STOCK_HELD")));
    }
    @Test void legacyUntypedFailureAndNonAuthoritativeTerminalNeverProduceProof(){
        ItemKey ore=PlanFixtures.item("legacy_ore"); AltAttempt old=new AltAttempt(ore,2,false,"legacy_reason");
        FailureEvidence legacy=new FailureEvidence(ore,4,1,0,0,List.of(),List.of(old),List.of(),false,1,List.of("slot:0","sum:missing=4"));
        assertEquals(RouteFailureCause.LEGACY_UNSPECIFIED,legacy.rootCause()); assertTrue(legacy.candidateRoutes().isEmpty()); assertTrue(legacy.terminal().unspecified());
        assertFalse(CauseClassifier.classify(legacy,ore).complete());
        PlanCoreDraft d=new PlanCoreDraft(SearchOutcome.EXHAUSTED,List.of(),List.of(),Map.of(),List.of(legacy),List.of(),12,34);
        ShortageProofBuilder.Result r=ShortageProofBuilder.build(new ShortageProofBuilder.Input(d,ore,null,null)); assertFalse(r.complete()); assertFalse(r.hasShortages()); assertTrue(r.tree().roots().isEmpty());
    }
    @Test void budgetTruncatedCancelledAndStaleNeverProduceShortageProof(){
        ItemKey ore=PlanFixtures.item("ore"); PlanCoreDraft budget=new PlanCoreDraft(SearchOutcome.BUDGET,List.of(),List.of(),Map.of(),List.of(),List.of(),5,7);
        var rb=ShortageProofBuilder.build(new ShortageProofBuilder.Input(budget,ore,null,null)); assertFalse(rb.complete()); assertFalse(rb.hasShortages()); assertTrue(rb.diagnostics().stream().anyMatch(x->x.code().equals("RTS-PLAN-016")));
        PlanCoreDraft cancelled=new PlanCoreDraft(SearchOutcome.CANCELLED,List.of(),List.of(),Map.of(),List.of(),List.of(),0,1);
        assertTrue(ShortageProofBuilder.build(new ShortageProofBuilder.Input(cancelled,ore,null,null)).diagnostics().stream().anyMatch(x->x.code().equals("RTS-PLAN-017")));
        PlanCoreDraft stale=new PlanCoreDraft(SearchOutcome.EXHAUSTED,List.of(),List.of(),Map.of(),List.of(),List.of(),0,1);
        var rs=ShortageProofBuilder.build(new ShortageProofBuilder.Input(stale,ore,null,null,true,false,true,64)); assertFalse(rs.hasShortages());
        PlanCoreDraft truncated=new PlanCoreDraft(SearchOutcome.TRUNCATED,List.of(),List.of(),Map.of(),List.of(),List.of(),10,20);
        var rt=ShortageProofBuilder.build(new ShortageProofBuilder.Input(truncated,ore,null,null)); assertFalse(rt.complete()); assertFalse(rt.hasShortages()); assertTrue(rt.diagnostics().stream().anyMatch(x->x.code().equals("RTS-PLAN-016"))); assertTrue(rt.truncatedSteps());
    }
    @Test void typedRootRecyclePinCycleAndStationCapabilityAreMappedWithoutLegacyStrings(){
        ItemKey r=PlanFixtures.item("res"); StationId sid=new StationId("station:1");
        for (var c : List.of(Map.entry(RouteFailureCause.RECYCLE_RESTRICTED,ShortageCause.ONLY_RECYCLE),Map.entry(RouteFailureCause.PIN_RESTRICTED,ShortageCause.DISABLED_BY_PIN),Map.entry(RouteFailureCause.CYCLE,ShortageCause.CYCLE))) {
            var route=new CandidateRouteEvidence(0,MAKE_CORE,null,false,false,RouteAttemptOutcome.DISABLED,c.getKey(),"",null,RouteRejectionReason.SELF_LOOP);
            var ev=new FailureEvidence(r,1,0,0,1,List.of(),List.of(),List.of(),false,1,List.of(),c.getKey(),List.of(route),List.of(),List.of(),SearchTerminationEvidence.exhausted(1,1));
            var cls=CauseClassifier.classify(ev,r); assertTrue(cls.complete()); assertEquals(c.getValue(),cls.cause());
        }
        var noMachine=new FailureEvidence(r,1,0,0,1,List.of(),List.of(),List.of(new StationReject("machine_group",sid)),false,1,List.of(),RouteFailureCause.NO_ELIGIBLE_STATION,List.of(new CandidateRouteEvidence(0,MAKE_CORE,null,false,false,RouteAttemptOutcome.NO_STATION,RouteFailureCause.NO_ELIGIBLE_STATION,"",null,null)),List.of(),List.of(),SearchTerminationEvidence.exhausted(1,1));
        assertEquals(ShortageCause.NO_MACHINE,CauseClassifier.classify(noMachine,r).cause());
        var cap=new FailureEvidence(r,1,0,0,1,List.of(),List.of(),List.of(new StationReject("heat",sid)),false,1,List.of(),RouteFailureCause.NO_ELIGIBLE_STATION,List.of(new CandidateRouteEvidence(0,MAKE_CORE,null,false,false,RouteAttemptOutcome.NO_STATION,RouteFailureCause.NO_ELIGIBLE_STATION,"",null,null)),List.of(),List.of(),SearchTerminationEvidence.exhausted(1,1));
        assertEquals(ShortageCause.MISSING_CAPABILITY,CauseClassifier.classify(cap,r).cause());
    }
    @Test void repeatedTypedBuildIsDeterministicAndMalformedTruncatedEvidenceFailsClosed(){
        ItemKey product=PlanFixtures.item("typed_product"), ore=PlanFixtures.item("typed_ore");
        Recipe r=PlanFixtures.recipe("r:typed_product",PlanFixtures.goodGroup(),List.of(PlanFixtures.consume(ore,2)),List.of(PlanFixtures.guaranteed(product,1)));
        PlanCoreDraft d=solve(product,Map.of(),List.of(r),List.of("s1"));
        var a=ShortageProofBuilder.build(new ShortageProofBuilder.Input(d,product,null,null)); var b=ShortageProofBuilder.build(new ShortageProofBuilder.Input(d,product,null,null));
        assertEquals(a,b); assertFalse(a.shortages().isEmpty()); assertTrue(a.diagnostics().stream().allMatch(x->!x.code().startsWith("RTS-UI-")));
        var badInput=new ShortageProofBuilder.Input(d,product,null,null,false,true,true,64); assertFalse(ShortageProofBuilder.build(badInput).complete());
    }
}
