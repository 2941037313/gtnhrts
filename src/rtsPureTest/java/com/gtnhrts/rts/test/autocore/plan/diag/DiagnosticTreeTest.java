package com.gtnhrts.rts.test.autocore.plan.diag;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.ShortageCause;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.plan.diag.*;
import com.gtnhrts.rts.test.autocore.plan.ShortageProofTest;
import java.util.*;
import org.junit.jupiter.api.Test;

class DiagnosticTreeTest {
    static final ResourceKey CORE=ShortageProofTest.CORE;
    static final ResourceKey ALT=new ItemKey("gt:alt",0,"");
    static PlanDiagnostic diagnostic(String code,int stage,String node,PlanSeverity severity,String messageKey,Map<String,Object> args){return new PlanDiagnostic(code,severity,messageKey,args,stage,node);}
    static Map<String,Object> args(Object... kv){LinkedHashMap<String,Object> m=new LinkedHashMap<>();for(int i=0;i<kv.length;i+=2)m.put((String)kv[i],kv[i+1]);return m;}
    @Test void collectorDeduplicatesByCodeStageNodeKeepsHighestSeverityAndHasFixedSortOrder(){
        String node="gt:core@1/root";
        DiagnosticCollector c=new DiagnosticCollector();
        c.add(diagnostic("RTS-PLAN-013",0,"stage0",PlanSeverity.WARN,"plan.diag.013",Map.of()));
        c.add(diagnostic("RTS-PLAN-007",2,"node-z",PlanSeverity.ERROR,"rts.automation.plan.core.diag.a",Map.of("resource","a")));
        c.add(diagnostic("RTS-PLAN-007",1,"node-b",PlanSeverity.ERROR,"rts.automation.plan.core.diag.b",Map.of()));
        c.add(diagnostic("RTS-PLAN-010",1,"node-c",PlanSeverity.ERROR,"plan.shortage.batch_quantum",Map.of()));
        c.add(diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.WARN,"rts.automation.plan.core.diag.c",Map.of()));
        c.add(diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.ERROR,"plan.shortage.no_recipe",Map.of()));
        c.add(diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.ERROR,"plan.shortage.cascade",Map.of()));
        c.add(diagnostic("007",1,"node-a",PlanSeverity.WARN,"plan.diag.007",Map.of())); // alias normalizes; lower severity ignored
        c.add(diagnostic("RTS-PLAN-017",-1,"plan",PlanSeverity.INFO,"plan.diag.017",Map.of()));
        assertEquals(6,c.size());
        List<PlanDiagnostic> out=c.diagnostics();
        assertEquals(List.of("007","007","007","010","013","017"),out.stream().map(d->DiagnosticText.suffix(d.code())).toList());
        // ERROR group sorted by code ASC, then stage ASC, nodeKey ASC.
        assertEquals("node-a",out.get(0).nodeKey()); assertEquals(1,out.get(0).stageIndex());
        assertEquals("node-b",out.get(1).nodeKey()); assertEquals(1,out.get(1).stageIndex());
        assertEquals("node-z",out.get(2).nodeKey()); assertEquals(2,out.get(2).stageIndex());
        assertEquals("node-c",out.get(3).nodeKey()); assertEquals("RTS-PLAN-010",out.get(3).code());
        assertTrue(out.stream().allMatch(d->d.code().startsWith("RTS-PLAN-")));
        PlanDiagnostic winner=out.stream().filter(d->d.code().equals("RTS-PLAN-007")&&d.stageIndex()==1&&d.nodeKey().equals("node-a")).findFirst().orElseThrow();
        assertEquals(PlanSeverity.ERROR,winner.severity()); assertEquals("plan.shortage.cascade",winner.messageKey(),"same severity collision resolved by deterministic canonical tie-break");
        DiagnosticCollector reversed=new DiagnosticCollector();
        List<PlanDiagnostic> input=new ArrayList<>(List.of(diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.WARN,"z",Map.of()),diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.ERROR,"b",Map.of()),diagnostic("RTS-PLAN-007",1,"node-a",PlanSeverity.ERROR,"a",Map.of())));
        Collections.reverse(input); reversed.addAll(input); assertEquals(List.of("a"),reversed.diagnostics().stream().map(PlanDiagnostic::messageKey).toList());
    }
    @Test void nodeKeysAndChildrenFollowFrozenResourceStagePathAndDeterministicChildOrder(){
        DiagnosticNode alt=DiagnosticNode.of(ALT,2,"root/depth:1/alt:"+ALT.canonical(),DiagnosticText.MATERIAL_SHORTAGE,PlanSeverity.ERROR,null,args("resource",ALT.canonical(),"cause","NO_RECIPE"),null,List.of());
        DiagnosticNode route=DiagnosticNode.of(CORE,2,"root/depth:1/route:gt:make_wire:MISSING",DiagnosticText.MATERIAL_SHORTAGE,PlanSeverity.ERROR,null,args("resource",CORE.canonical(),"cause","NO_RECIPE"),ShortageProofTest.MAKE_CORE,List.of());
        DiagnosticNode station=DiagnosticNode.of(CORE,2,"root/depth:1/station:tier:station:1",DiagnosticText.MISSING_CAPABILITY,PlanSeverity.ERROR,null,args("resource",CORE.canonical(),"cause","MISSING_CAPABILITY"),null,List.of());
        DiagnosticNode root=DiagnosticNode.of(CORE,2,"root/depth:1",DiagnosticText.MATERIAL_SHORTAGE,PlanSeverity.ERROR,"plan.shortage.no_recipe",
                args("resource",CORE.canonical(),"required",3,"available",1,"cause","NO_RECIPE","routes",List.of("gt:make_core"),"alternatives",List.of(ALT.canonical()),"stepCount",2),null,List.of(alt,route,station));
        assertEquals(CORE.canonical()+"@2/root/depth:1",root.nodeKey());
        assertTrue(root.nodeKey().startsWith(CORE.canonical()+"@2/"));
        List<DiagnosticNode> expected=new ArrayList<>(List.of(alt,route,station)); expected.sort(DiagnosticNode.ORDER);
        assertEquals(expected,root.children()); assertEquals(expected,List.copyOf(root.children()));
        for(int i=1;i<root.children().size();i++)assertTrue(DiagnosticNode.ORDER.compare(root.children().get(i-1),root.children().get(i))<=0);
        assertEquals(DiagnosticText.diagKey(DiagnosticText.MATERIAL_SHORTAGE),route.diagnostic().messageKey());
        assertEquals(ShortageProofTest.MAKE_CORE,route.recipeId()); assertNull(alt.recipeId());
        assertThrows(IllegalArgumentException.class,()->new DiagnosticNode(ALT.canonical()+"@2/wrong",root.diagnostic(),CORE,null,List.of()));
        assertThrows(IllegalArgumentException.class,()->DiagnosticNode.key(CORE,2,""));
        assertThrows(IllegalArgumentException.class,()->DiagnosticNode.key(CORE,2,"/root"));
        assertThrows(IllegalArgumentException.class,()->DiagnosticNode.of(CORE,2,"root", "RTS-BLD-001",PlanSeverity.ERROR,null,Map.of(),null,List.of()));
    }
    @Test void treeRootsAndFlatteningAreSortedAndExplanationsAreDerivedOnlyFromNodes(){
        DiagnosticNode root2=DiagnosticNode.of(CORE,3,"root",DiagnosticText.NO_MACHINE,PlanSeverity.ERROR,null,args("resource",CORE.canonical(),"cause","NO_MACHINE"),null,List.of());
        DiagnosticNode root1=DiagnosticNode.of(CORE,1,"root",DiagnosticText.BATCH_QUANTUM,PlanSeverity.ERROR,null,args("resource",CORE.canonical(),"cause","BATCH_QUANTUM"),null,List.of());
        DiagnosticTree tree=DiagnosticTree.of(root2,root1);
        List<DiagnosticNode> sorted=new ArrayList<>(List.of(root2,root1)); sorted.sort(DiagnosticNode.ORDER); assertEquals(sorted,tree.roots());
        assertEquals(2,tree.size()); assertEquals(sorted,tree.allNodes());
        assertEquals(List.of("plan.diag.004","plan.diag.010"),tree.explanations().stream().map(PlanExplanation::messageKey).toList());
        assertTrue(tree.node(root1.nodeKey()).isPresent()); assertTrue(tree.node("absent").isEmpty());
        DiagnosticNode child=DiagnosticNode.of(CORE,1,"root/alt:"+ALT.canonical(),DiagnosticText.BATCH_QUANTUM,PlanSeverity.ERROR,null,args("resource",ALT.canonical(),"cause","BATCH_QUANTUM"),null,List.of());
        DiagnosticNode withChild=DiagnosticNode.of(CORE,1,"root",DiagnosticText.BATCH_QUANTUM,PlanSeverity.ERROR,null,args("resource",CORE.canonical(),"cause","BATCH_QUANTUM"),null,List.of(child));
        DiagnosticTree merged=DiagnosticTree.of(root1).add(withChild).merge(DiagnosticTree.of(root2));
        assertEquals(4,merged.size()); assertEquals(List.of("plan.diag.004","plan.diag.010","plan.diag.010"),merged.diagnostics().stream().map(PlanDiagnostic::messageKey).toList());
        assertTrue(merged.allNodes().contains(child));
        assertTrue(DiagnosticTree.empty().diagnostics().isEmpty()); assertEquals(0,DiagnosticTree.empty().size());
    }
    @Test void treeDiagnosticsDedupByCodeStageNodeAndPreserveHighestSeverityFromRootOrChild(){
        DiagnosticNode warn=DiagnosticNode.of(CORE,1,"root",DiagnosticText.MATERIAL_SHORTAGE,PlanSeverity.WARN,"plan.diag.007",args("resource",CORE.canonical(),"cause","NO_RECIPE"),null,List.of());
        DiagnosticNode error=DiagnosticNode.of(CORE,1,"root",DiagnosticText.MATERIAL_SHORTAGE,PlanSeverity.ERROR,"plan.diag.007",args("resource",CORE.canonical(),"cause","NO_RECIPE"),null,List.of());
        DiagnosticTree tree=DiagnosticTree.of(error,warn);
        assertEquals(1,tree.diagnostics().size()); assertEquals(PlanSeverity.ERROR,tree.diagnostics().get(0).severity());
        assertEquals(PlanSeverity.ERROR,tree.explanations().get(0).severity()); assertEquals("plan.diag.007",tree.explanations().get(0).messageKey());
    }
}
