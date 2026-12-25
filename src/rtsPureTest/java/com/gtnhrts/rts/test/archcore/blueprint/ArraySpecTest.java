package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ArraySpecTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static TransformedBlueprint single(){ return BlueprintTransformer.transform(BlueprintModelTest.base(1,1,1).cell(BlueprintModelTest.cell(ORIGIN,"stone")).build(),TransformMath.identity()); }
    static ArraySpec array(int cx,int cy,int cz,GridPos step,boolean overlap){ return new ArraySpec(cx,cy,cz,step,overlap); }
    @Test void countsCopiesLimitsAndZeroAxisValidationNeverFold() {
        ArraySpec one=ArraySpecValidator.single(); assertTrue(ArraySpecValidator.validate(one,1).valid()); assertEquals(1,ArraySpecValidator.copies(one));
        ArraySpec three=array(3,1,1,new GridPos(2,0,0),false); var v=ArraySpecValidator.validate(three,5); assertTrue(v.valid()); assertEquals(3,v.copies());
        assertTrue(ArraySpecValidator.validate(array(3,1,1,new GridPos(-2,0,0),false),1).valid());
        for(int[] bad:new int[][]{{0,1,1},{1,-2,1},{1,1,0}}){var r=ArraySpecValidator.validate(array(bad[0],bad[1],bad[2],new GridPos(1,1,1),false),1); assertFalse(r.valid()); assertTrue(r.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-004")));}
        var zeroAxis=ArraySpecValidator.validate(array(2,1,1,new GridPos(0,1,1),false),1);
        assertFalse(zeroAxis.valid()); assertTrue(zeroAxis.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-004")));
        assertTrue(ArraySpecValidator.validate(array(257,1,1,new GridPos(1,1,1),false),1).issues().stream().anyMatch(i->i.code().equals("RTS-BLD-007")));
        var tooManyCopies=ArraySpecValidator.validate(array(17,17,17,new GridPos(1,1,1),false),1);
        assertFalse(tooManyCopies.valid()); assertTrue(tooManyCopies.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-007")));
        ArraySpec max=array(16,16,16,new GridPos(1,1,1),false); assertEquals(4096,ArraySpecValidator.copies(max));
        assertTrue(ArraySpecValidator.validate(max,256).valid());
        var tooManyPlacements=ArraySpecValidator.validate(max,257); assertFalse(tooManyPlacements.valid()); assertTrue(tooManyPlacements.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-007")));
        assertTrue(ArraySpecValidator.validate(array(256,1,1,new GridPos(1,1,1),false),1).valid());
    }
    @Test void expandIncludesFirstCopyHandlesNegativeStepsAndReportsBounds() {
        ArrayLayout l=ArrayExpander.expand(single(),ORIGIN,array(3,1,1,new GridPos(2,0,0),false));
        assertTrue(l.valid()); assertEquals(3,l.copies()); assertEquals(3,l.placements().size()); assertEquals(3,l.uniquePlacements().size());
        assertEquals(List.of(0,2,4),l.placements().stream().map(p->p.world().x()).toList());
        assertEquals(new GridPos(0,0,0),l.targetMin()); assertEquals(new GridPos(4,0,0),l.targetMax()); assertEquals(ORIGIN,l.targetOrigin()); assertEquals(ORIGIN,l.anchorCell());
        assertEquals(3,l.controllerWorlds().size()); assertTrue(l.controllerWorlds().stream().allMatch(Optional::isEmpty)); assertEquals(2,l.arraySpanX());
        assertTrue(l.overlaps().isEmpty());
        ArrayLayout neg=ArrayExpander.expand(single(),ORIGIN,array(3,1,1,new GridPos(-1,0,0),false));
        assertTrue(neg.valid()); assertEquals(List.of(0,-1,-2),neg.placements().stream().map(p->p.world().x()).toList());
        assertEquals(new GridPos(-2,0,0),neg.targetMin()); assertEquals(new GridPos(0,0,0),neg.targetMax());
        ArrayLayout one=ArrayExpander.expand(single(),ORIGIN,array(1,1,1,new GridPos(50,0,0),false));
        assertTrue(one.valid()); assertEquals(1,one.copies()); assertEquals(ORIGIN,one.uniquePlacements().get(0).world());
    }
    @Test void sameExpectedOverlapSharesLowestCopyAndDifferentExpectedRejectsOrWarns() {
        Blueprint same=BlueprintModelTest.base(2,1,1).cell(BlueprintModelTest.cell(ORIGIN,"stone")).cell(BlueprintModelTest.cell(new GridPos(1,0,0),"stone")).build();
        ArraySpec arr=array(2,1,1,new GridPos(1,0,0),false);
        ArrayLayout shared=ArrayExpander.expand(BlueprintTransformer.transform(same,TransformMath.identity()),ORIGIN,arr);
        assertTrue(shared.valid(),shared.issues().toString()); assertEquals(4,shared.placements().size()); assertEquals(3,shared.uniquePlacements().size());
        assertEquals(Set.of(0,1,2),new HashSet<>(shared.uniquePlacements().stream().map(p->p.world().x()).toList()));
        assertEquals(1,shared.overlaps().size()); OverlapDecision d=shared.overlaps().get(0);
        assertEquals(new GridPos(1,0,0),d.worldPos()); assertTrue(d.sameExpected()); assertTrue(d.allowed()); assertEquals(0,d.representativeCopyIndex()); assertNull(d.code());
        assertTrue(shared.issues().stream().noneMatch(i->i.code().equals("RTS-BLD-005")));

        Blueprint conflict=BlueprintModelTest.base(2,1,1).cell(BlueprintModelTest.cell(ORIGIN,"stone")).cell(BlueprintModelTest.cell(new GridPos(1,0,0),"dirt")).build();
        TransformedBlueprint tr=BlueprintTransformer.transform(conflict,TransformMath.identity());
        ArrayLayout denied=ArrayExpander.expand(tr,ORIGIN,arr);
        assertFalse(denied.valid()); assertTrue(denied.uniquePlacements().isEmpty()); assertEquals(4,denied.placements().size());
        assertEquals(1,denied.overlaps().size()); assertFalse(denied.overlaps().get(0).sameExpected()); assertFalse(denied.overlaps().get(0).allowed());
        assertTrue(denied.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-005") && i.severity()==Severity.BLOCKER));
        ArrayLayout allowed=ArrayExpander.expand(tr,ORIGIN,array(2,1,1,new GridPos(1,0,0),true));
        assertTrue(allowed.valid(),allowed.issues().toString()); assertEquals(3,allowed.uniquePlacements().size()); assertEquals(4,allowed.placements().size());
        assertTrue(allowed.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-005") && i.severity()==Severity.WARNING));
        OverlapDecision ad=allowed.overlaps().get(0); assertTrue(ad.allowed()); assertEquals(1,ad.representativeCopyIndex()); assertEquals("RTS-BLD-005",ad.code());
        ArrayPlacement rep=allowed.uniquePlacements().stream().filter(p->p.world().equals(new GridPos(1,0,0))).findFirst().orElseThrow();
        assertEquals(1,rep.copyIndex()); assertEquals("stone",tr.cells().get(rep.local()).blockId(),"later/highest copy overwrites");
        assertEquals(conflict,tr.source()); // sources untouched
    }
    @Test void overflowAndCancellationNeverExposeUniquePlacements() {
        ArrayLayout overflow=ArrayExpander.expand(single(),ORIGIN,array(3,1,1,new GridPos(Integer.MAX_VALUE,0,0),false));
        assertFalse(overflow.valid()); assertTrue(overflow.uniquePlacements().isEmpty()); assertTrue(overflow.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-001")));
        AtomicInteger calls=new AtomicInteger(); CancelToken token=()->calls.incrementAndGet()>2;
        assertThrows(CancellationException.class,()->ArrayExpander.expand(single(),ORIGIN,array(3,1,1,new GridPos(1,0,0),false),token));
        assertTrue(calls.get()>=3);
        assertThrows(CancellationException.class,()->ArrayExpander.expand(single(),ORIGIN,array(3,1,1,new GridPos(1,0,0),false),()->true));
        ArrayLayout badSpec=ArrayExpander.expand(single(),ORIGIN,array(2,1,1,new GridPos(0,1,1),false));
        assertFalse(badSpec.valid()); assertTrue(badSpec.placements().isEmpty()); assertTrue(badSpec.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-004")));
    }
}
