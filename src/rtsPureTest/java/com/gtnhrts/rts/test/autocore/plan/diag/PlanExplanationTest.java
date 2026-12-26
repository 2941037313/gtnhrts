package com.gtnhrts.rts.test.autocore.plan.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.autocore.plan.diag.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class PlanExplanationTest {
    @Test void messageKeysAndSeveritiesAreFrozenWithoutLocalizedCopy(){
        for(ShortageCause cause:ShortageCause.values()) assertEquals("plan.shortage."+cause.name().toLowerCase(Locale.ROOT),DiagnosticText.causeKey(cause));
        for(int n=1;n<=18;n++){
            String code=DiagnosticText.code(n); assertEquals(String.format(Locale.ROOT,"RTS-PLAN-%03d",n),code);
            assertEquals(String.format(Locale.ROOT,"plan.diag.%03d",n),DiagnosticText.diagKey(code)); assertEquals(code,DiagnosticText.normalizeCode(String.format("%03d",n)));
            PlanSeverity expected=n==17?PlanSeverity.INFO:(n==13||n==14?PlanSeverity.WARN:PlanSeverity.ERROR);
            assertEquals(expected,DiagnosticText.severity(code),"severity of "+code); assertTrue(DiagnosticText.isKnown(code));
        }
        assertThrows(IllegalArgumentException.class,()->DiagnosticText.code(0)); assertThrows(IllegalArgumentException.class,()->DiagnosticText.code(19));
        assertThrows(IllegalArgumentException.class,()->DiagnosticText.diagKey("RTS-PLAN-099")); assertFalse(DiagnosticText.isKnown("RTS-PLAN-000"));
        assertThrows(NullPointerException.class,()->DiagnosticText.causeKey(null));
    }
    @Test void explanationContainsOnlyFrozenFieldsAndCopiesAllowedArgTypes(){
        LinkedHashMap<String,Object> args=new LinkedHashMap<>();
        args.put("resource","gt:wire");args.put("required",4);args.put("available",0);args.put("cause","BATCH_QUANTUM");args.put("routes",List.of("gt:make_wire"));
        args.put("alternatives",List.of("gt:wire_a","gt:wire_b"));args.put("stepCount",4);args.put("budgetField","maxNodes");args.put("nodesVisited",42L);
        args.put("elapsedMillis",77L);args.put("truncatedSteps",true);
        PlanDiagnostic source=new PlanDiagnostic("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.batch_quantum",args,2,"gt:wire@2/root");
        PlanExplanation e=PlanExplanation.of(source);
        assertEquals("RTS-PLAN-007",e.code()); assertEquals(PlanSeverity.ERROR,e.severity()); assertEquals("plan.shortage.batch_quantum",e.messageKey()); assertEquals(2,e.stageIndex()); assertEquals("gt:wire@2/root",e.nodeKey());
        assertEquals(args,e.args()); assertEquals(source,e.toDiagnostic());
        assertEquals(PlanExplanation.ARG_KEYS.stream().filter(args::containsKey).toList(),new ArrayList<>(e.args().keySet()));
        assertThrows(UnsupportedOperationException.class,()->e.args().put("x","y")); assertThrows(UnsupportedOperationException.class,()->{ @SuppressWarnings("unchecked") List<Object> routes=(List<Object>)(List<?>)e.args().get("routes"); routes.add("x"); });
        PlanExplanation changed=e.withArg("stepCount",5); assertEquals(5,changed.args().get("stepCount")); assertEquals(4,e.args().get("stepCount"));
        assertEquals(PlanExplanation.ARG_KEYS.stream().filter(k->k.equals("resource")||k.equals("budgetField")||k.equals("elapsedMillis")||k.equals("truncatedSteps")).toList(),
                List.of("resource","budgetField","elapsedMillis","truncatedSteps").stream().filter(PlanExplanation.ARG_KEYS::contains).toList());
    }
    @Test void unknownArgsWrongTypesOrBadStageAreRejected(){ 
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of("portEvidence","x"),0,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of("routes","gt:make"),0,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of("routes",List.of(7)),0,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of("resource",new Object()),0,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of(),-2,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"",Map.of(),0,"n"));
        assertThrows(IllegalArgumentException.class,()->new PlanExplanation("RTS-PLAN-999",PlanSeverity.ERROR,"plan.diag.999",Map.of(),0,"n"));
    }
    @Test void argsCanonicalIsStableAcrossMapInsertionOrderAndListsRetainOrder(){
        LinkedHashMap<String,Object> a=new LinkedHashMap<>();a.put("resource","gt:core");a.put("required",2);a.put("available",0);a.put("routes",List.of("gt:a","gt:b"));
        LinkedHashMap<String,Object> b=new LinkedHashMap<>();b.put("routes",List.of("gt:a","gt:b"));b.put("available",0);b.put("required",2);b.put("resource","gt:core");
        PlanExplanation ea=new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",a,1,"n"); PlanExplanation eb=new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",b,1,"n");
        assertEquals(ea,eb); assertEquals(PlanExplanation.argsCanonical(ea.args()),PlanExplanation.argsCanonical(eb.args()));
        assertEquals(List.of("resource","required","available","routes"),new ArrayList<>(ea.args().keySet()));
        Map<String,Object> reversed=new LinkedHashMap<>(a);reversed.put("routes",List.of("gt:b","gt:a"));assertNotEquals(PlanExplanation.argsCanonical(ea.args()),PlanExplanation.argsCanonical(new PlanExplanation("RTS-PLAN-007",PlanSeverity.ERROR,"plan.shortage.no_recipe",reversed,1,"n").args()));
    }
    @Test void budgetExplanationRetainsTheExplicitUsageEvidenceKeys(){
        PlanDiagnostic budget=new PlanDiagnostic("RTS-PLAN-016",PlanSeverity.ERROR,"plan.diag.016",Map.of("budgetField","maxMillis","nodesVisited",42L,"elapsedMillis",77L),-1,"plan");
        PlanExplanation e=PlanExplanation.of(budget); assertEquals("maxMillis",e.args().get("budgetField")); assertEquals(42L,e.args().get("nodesVisited")); assertEquals(77L,e.args().get("elapsedMillis")); assertEquals(budget,e.toDiagnostic());
        assertTrue(PlanExplanation.ARG_KEYS.containsAll(List.of("resource","required","available","cause","routes","alternatives","stepCount","budgetField","nodesVisited","elapsedMillis","truncatedSteps")));
    }
}
