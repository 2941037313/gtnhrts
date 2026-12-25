package com.gtnhrts.rts.test.archcore.blueprint.diff;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.diff.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DiffBudgetTest {
    static final String SOURCE="sha256:"+"c".repeat(64);
    static Blueprint many(int n){
        BlueprintBuilder b=new BlueprintBuilder().sourceName("budget").sourceHash(SOURCE).size(n,1,1);
        for(int x=0;x<n;x++) b.cell(new BlueprintCell(new GridPos(x,0,0),"gt:stone_block",0,Map.of(),Map.of(),Map.of(),List.of()));
        return b.build();
    }
    static BlueprintDiff run(Blueprint bp,DiffPolicy policy,CancelToken token){
        return BlueprintDiffer.diff(bp,TransformMath.identity(),new GridPos(0,0,0),ArraySpecValidator.single(),BlueprintDiffTest.airSite(),BlueprintDiffTest.ALLOW,OccupancyView.none(),policy,token);
    }
    @Test void budgetExceededIsPartialNeverCompleteAndNeverExecutable(){
        Blueprint bp=many(500); assertTrue(com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel.isValid(bp));
        DiffPolicy small=new DiffPolicy(false,false,true,true,false,5,2);
        BlueprintDiff d=run(bp,small,CancelToken.none());
        assertFalse(d.complete()); assertTrue(d.budget().exceeded()); assertEquals(5,d.budget().limit()); assertEquals(5,d.budget().visited()); assertEquals(3,d.budget().chunks());
        assertEquals(5,d.cells().size()); assertEquals(5,d.summary().total()); assertEquals(5,d.materials().total()); assertTrue(d.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-007") && i.severity()==Severity.BLOCKER));
        assertFalse(d.plan().valid()); assertTrue(d.plan().steps().isEmpty()); assertFalse(d.plan().complete()); assertTrue(d.projection().stale());
        assertTrue(d.projection().cells().values().stream().allMatch(p->p==ProjectionStatus.MISSING_MATERIAL));
        DiffPolicy enough=new DiffPolicy(false,false,true,true,false,1000,128);
        BlueprintDiff full=run(bp,enough,CancelToken.none());
        assertTrue(full.complete()); assertFalse(full.budget().exceeded()); assertEquals(500,full.summary().total()); assertEquals(500,full.materials().total()); assertTrue(full.plan().valid()); assertEquals(500,full.plan().steps().size());
        assertEquals(4,full.budget().chunks());
    }
    @Test void cancellationThrowsAndInvalidTransformReturnsDiagnosticNoSteps(){
        Blueprint bp=many(10); assertThrows(CancellationException.class,()->run(bp,DiffPolicy.standard(),()->true));
        AtomicInteger calls=new AtomicInteger(); assertThrows(CancellationException.class,()->run(bp,DiffPolicy.standard(),()->calls.incrementAndGet()>8)); assertTrue(calls.get()>8);
        Blueprint bad=new BlueprintBuilder().sourceName("bad").sourceHash(SOURCE).size(1,1,1).cell(new BlueprintCell(new GridPos(0,0,0),"x",0,Map.of("unknownProperty","v"),Map.of(),Map.of(),List.of())).build();
        BlueprintDiff d=run(bad,DiffPolicy.standard(),CancelToken.none());
        assertFalse(d.complete()); assertTrue(d.cells().isEmpty()); assertFalse(d.plan().valid()); assertTrue(d.plan().steps().isEmpty()); assertTrue(d.projection().stale()); assertEquals(0,d.budget().visited());
        assertTrue(d.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
    }
    @Test void blockedOrUnknownCellMakesPlanDiagnosticButNeverExecutable(){
        Blueprint bp=many(2);
        BlueprintDiff d=run(bp,DiffPolicy.standard(),null);
        // default air view: both placeable; then make one unknown to assert whole plan blocked
        Map<GridPos,SiteCell> cells=new HashMap<>(); cells.put(new GridPos(1,0,0),SiteCell.of(SiteStatus.UNLOADED));
        BlueprintDiff partial=BlueprintDiffer.diff(bp,TransformMath.identity(),new GridPos(0,0,0),ArraySpecValidator.single(),BlueprintDiffTest.view(0,1,cells,SiteCell.emptyAir()),BlueprintDiffTest.ALLOW,OccupancyView.none(),DiffPolicy.standard());
        assertTrue(partial.complete()); assertEquals(DiffStatus.UNKNOWN,partial.cells().get(new CellKey(0,new GridPos(1,0,0))).status());
        assertFalse(partial.plan().valid()); assertTrue(partial.plan().steps().isEmpty()); assertEquals(List.of(new CellKey(0,new GridPos(1,0,0))),partial.unknown());
        assertEquals(ProjectionStatus.BLOCKED,partial.projection().cells().get(new CellKey(0,new GridPos(1,0,0)))); assertTrue(partial.projection().stale());
        assertTrue(d.plan().valid());
    }
}
