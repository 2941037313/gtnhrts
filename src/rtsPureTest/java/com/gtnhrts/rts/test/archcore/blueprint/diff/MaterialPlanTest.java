package com.gtnhrts.rts.test.archcore.blueprint.diff;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.blueprint.diff.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MaterialPlanTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static final String SOURCE="sha256:"+"b".repeat(64);
    static BlueprintCell cell(int x,int y,int z,String block,StructureRole...roles){return new BlueprintCell(new GridPos(x,y,z),block,0,Map.of(),Map.of(),Map.of(),List.of(roles));}
    static Blueprint planBlueprint(){
        GridPos ctrl=new GridPos(1,2,0);
        return new BlueprintBuilder().sourceName("plan").sourceHash(SOURCE).size(3,3,1).anchor(new BlueprintAnchor(new Pivot(ORIGIN),Optional.of(ctrl)))
                .cell(cell(0,0,0,"gt:base")).cell(cell(0,1,0,"gt:casing",StructureRole.CASING)).cell(cell(0,2,0,"gt:hatch",StructureRole.HATCH))
                .cell(cell(1,1,0,"gt:pipe")).cell(cell(1,2,0,"gt:controller",StructureRole.CONTROLLER)).cell(cell(2,2,0,"gt:attachment",StructureRole.OPTIONAL)).build();
    }
    @Test void planOrdersFoundationStructureChamberFunctionalControllerAttachmentWithSupportDependencies(){
        Blueprint bp=planBlueprint(); assertTrue(com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel.isValid(bp),bp.issues().toString());
        BlueprintDiff d=BlueprintDiffer.diff(bp,TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertTrue(d.complete()); assertTrue(d.plan().valid()); assertEquals(6,d.plan().steps().size());
        assertEquals(List.of("gt:base","gt:casing","gt:hatch","gt:pipe","gt:controller","gt:attachment"),d.plan().steps().stream().map(PlanStep::blockId).toList());
        for(int i=0;i<d.plan().steps().size();i++)assertEquals(i+1,d.plan().steps().get(i).order());
        Map<String,PlanStep> byBlock=new HashMap<>(); for(PlanStep s:d.plan().steps())byBlock.put(s.blockId(),s);
        assertEquals(List.of(byBlock.get("gt:base").key()),byBlock.get("gt:casing").dependencies());
        assertEquals(List.of(byBlock.get("gt:casing").key()),byBlock.get("gt:hatch").dependencies());
        assertEquals(List.of(byBlock.get("gt:pipe").key()),byBlock.get("gt:controller").dependencies());
        assertEquals(List.of(0,1,2,3,4,5),d.plan().steps().stream().map(PlanStep::phase).toList());
        assertTrue(byBlock.get("gt:controller").phase()>byBlock.get("gt:pipe").phase()); assertTrue(byBlock.get("gt:attachment").phase()>byBlock.get("gt:controller").phase());
    }
    @Test void materialsUseUniquePlacementsOnlyNeverCopiesAndNeverCountMatchedOrDemolitionProducts(){
        BlueprintCell a=cell(0,0,0,"gt:stone_block"), b=cell(1,0,0,"gt:stone_block");
        Blueprint repeated=new BlueprintBuilder().sourceName("repeat").sourceHash(SOURCE).size(2,1,1).cell(a).cell(b).build(); assertTrue(com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel.isValid(repeated));
        Transform id=TransformMath.identity(); ArraySpec arr=new ArraySpec(2,1,1,new GridPos(1,0,0),false);
        BlueprintDiff allNew=BlueprintDiffer.diff(repeated,id,ORIGIN,arr,BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertTrue(allNew.complete()); assertEquals(4,allNew.plan().layout().placements().size()); assertEquals(3,allNew.plan().layout().uniquePlacements().size());
        assertEquals(3,allNew.cells().size()); assertEquals(3,allNew.materials().total()); assertTrue(allNew.materials().items().values().stream().allMatch(v->v==3));
        assertEquals(3,allNew.plan().steps().size()); // one step per unique world, not per copy
        SiteCell existing=SiteCell.present("gt:stone_block",0,Map.of(),Map.of(),false,false);
        WorldSiteView partly=BlueprintDiffTest.view(0,1,Map.of(ORIGIN,existing),SiteCell.emptyAir());
        BlueprintDiff withExisting=BlueprintDiffer.diff(repeated,id,ORIGIN,arr,partly,BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertEquals(1,withExisting.summary().count(DiffStatus.MATCH)); assertEquals(2,withExisting.summary().count(DiffStatus.PLACE)); assertEquals(2,withExisting.materials().total()); assertEquals(2,withExisting.plan().steps().size());
        BlueprintDiff replacement=BlueprintDiffTest.run(BlueprintDiffTest.stone(),BlueprintDiffTest.view(0,1,Map.of(ORIGIN,SiteCell.present("minecraft:dirt",0,Map.of(),Map.of(),false,false)),SiteCell.emptyAir()),DiffPolicy.permissive());
        assertEquals(1,replacement.materials().items().size()); assertEquals("gt:stone_block",replacement.materials().items().keySet().iterator().next().itemId());
        assertTrue(replacement.materials().items().keySet().stream().noneMatch(k->k.itemId().equals("minecraft:dirt")));
    }
    @Test void rotatedMirroredArrayCellsAndCanonicalPlanIdentityMatchP080(){
        Blueprint two=new BlueprintBuilder().sourceName("rot").sourceHash(SOURCE).size(2,1,1).cell(cell(0,0,0,"a:one")).cell(cell(1,0,0,"a:two")).build();
        Transform flip=new Transform(Face.SOUTH,Face.UP,1); ArraySpec arr=new ArraySpec(2,1,1,new GridPos(2,0,0),false);
        BlueprintDiff d=BlueprintDiffer.diff(two,flip,ORIGIN,arr,BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        ArrayLayout layout=d.plan().layout(); assertTrue(layout.valid()); assertTrue(d.complete());
        Set<CellKey> expected=new HashSet<>(); for(ArrayPlacement p:layout.uniquePlacements())expected.add(new CellKey(0,p.world()));
        assertEquals(expected,d.cells().keySet()); assertEquals(4,d.cells().size()); assertEquals(4,d.materials().total()); assertTrue(d.plan().valid()); assertEquals(4,d.plan().steps().size());
        assertEquals(1,d.materials().items().entrySet().stream().filter(e->e.getKey().itemId().equals("a:two")&&e.getValue()==2).count());
        // Same actual matrix through different descriptors must yield same canonical plan id/content.
        Transform mirrorXY=new Transform(Face.SOUTH,Face.UP,3), rotZ180=new Transform(Face.SOUTH,Face.DOWN,0);
        assertTrue(TransformMath.equivalent(mirrorXY,rotZ180));
        BlueprintDiff a=BlueprintDiffer.diff(BlueprintDiffTest.stone(),mirrorXY,ORIGIN,ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        BlueprintDiff b=BlueprintDiffer.diff(BlueprintDiffTest.stone(),rotZ180,ORIGIN,ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertEquals(a.projection().planId(),b.projection().planId()); assertEquals(a.cells().keySet(),b.cells().keySet()); assertEquals(a.materials(),b.materials()); assertEquals(a.plan().steps(),b.plan().steps());
    }
    @Test void identicalInputsAreDeterministicAndBuildProjectionBridgesApiType(){
        Blueprint bp=planBlueprint(); ArraySpecValidator.single();
        BlueprintDiff a=BlueprintDiffer.diff(bp,TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        BlueprintDiff b=BlueprintDiffer.diff(bp,TransformMath.identity(),ORIGIN,ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertEquals(a,b); assertEquals(a.projection().planId(),b.projection().planId()); ProjectionState ps=a.projection().toApiProjection();
        assertEquals(a.projection().planId(),ps.planId()); assertEquals(6,a.materials().items().values().stream().mapToInt(Integer::intValue).sum()); assertEquals(a.materials().items(),a.projection().required()); assertEquals(a.materials().items(),a.projection().missing()); assertTrue(a.projection().toApiProjection().available().isEmpty()); assertFalse(ps.stale());
    }
}
