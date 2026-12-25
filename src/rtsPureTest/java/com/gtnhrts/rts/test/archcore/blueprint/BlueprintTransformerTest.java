package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BlueprintTransformerTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static Blueprint twoCells(){
        return BlueprintModelTest.base(2,3,2)
                .cell(new BlueprintCell(ORIGIN,"stone",2,Map.of("facing","north"),Map.of("machineId","m"),Map.of("signal","{\"int\":1}"),List.of(StructureRole.CASING)))
                .cell(new BlueprintCell(new GridPos(1,2,1),"gt:machine",0,Map.of(),Map.of(),Map.of(),List.of()))
                .build();
    }
    @Test void identityAndRotationTransformSizeLocalsAnchorAndSourcesDeterministically() {
        Blueprint src=twoCells(); assertTrue(BlueprintModel.isValid(src),src.issues().toString()); BlueprintMeta originalMeta=src.meta(); Map<GridPos,BlueprintCell> originalCells=new HashMap<>(src.cells());
        TransformedBlueprint id=BlueprintTransformer.transform(src,TransformMath.identity());
        assertTrue(id.valid()); assertEquals(src.size(),id.size()); assertEquals(src.anchor(),id.anchor()); assertEquals(originalCells,id.cells());
        for(GridPos p:src.cells().keySet()) assertEquals(p,id.sourceLocals().get(p));
        Transform t=new Transform(Face.WEST,Face.UP,0);
        TransformedBlueprint r=BlueprintTransformer.transform(src,t);
        assertTrue(r.valid(),r.issues().toString()); assertEquals(src,r.source()); assertEquals(t,r.transform());
        long[] te=TransformMath.applyLong(t,src.size().x()-1L,src.size().y()-1L,src.size().z()-1L);
        assertEquals(new GridPos((int)(Math.abs(te[0])+1),(int)(Math.abs(te[1])+1),(int)(Math.abs(te[2])+1)),r.size());
        assertEquals(src.cells().size(),r.cells().size()); assertEquals(src.cells().size(),r.sourceLocals().size());
        for(BlueprintCell source:src.cells().values()){
            GridPos nl=TransformMath.apply(t,source.local()); BlueprintCell got=r.cells().get(nl);
            assertNotNull(got,nl.toString()); assertEquals(source.blockId(),got.blockId()); assertEquals(source.meta(),got.meta()); assertEquals(source.roles(),got.roles());
            assertEquals(source.local(),r.sourceLocals().get(nl)); assertEquals(Optional.of(nl),r.transformedLocalOf(source.local())); assertEquals(Optional.of(source.local()),r.sourceLocalOf(nl));
            if(source.props().containsKey("facing")) assertEquals(TransformMath.faceAfter(t,Face.NORTH).name(),got.props().get("facing"));
        }
        assertEquals(new GridPos(0,0,0),r.anchor().pivot().local());
        assertEquals(originalMeta,src.meta()); assertEquals(originalCells,src.cells()); // source never mutated
    }
    @Test void ordinaryBlueprintMirrorsFirstButMultiblockMirrorRequiresExplicitOption() {
        Blueprint normal=BlueprintModelTest.base(2,1,1)
                .cell(new BlueprintCell(ORIGIN,"stone",0,Map.of("facing","east"),Map.of(),Map.of(),List.of())).build();
        Blueprint mirrored=BlueprintModelTest.base(2,1,1)
                .cell(new BlueprintCell(ORIGIN,"stone",0,Map.of("facing","east"),Map.of(),Map.of(),List.of()))
                .cell(new BlueprintCell(new GridPos(1,0,0),"glass",0,Map.of(),Map.of(),Map.of(),List.of())).build();
        Transform flip=new Transform(Face.SOUTH,Face.UP,1);
        TransformedBlueprint n=BlueprintTransformer.transform(normal,flip); // size1 still; choose size2 source below to see negative local
        assertTrue(n.valid());
        TransformedBlueprint m=BlueprintTransformer.transform(mirrored,flip);
        assertTrue(m.valid(),m.issues().toString()); assertEquals(new GridPos(-1,0,0),m.cells().get(new GridPos(-1,0,0)).local());
        assertEquals("WEST",m.cells().get(ORIGIN).props().get("facing")); assertEquals(2,m.size().x());
        assertEquals(Optional.of(new GridPos(1,0,0)),m.transformedLocalOf(new GridPos(1,0,0)).map(v->new GridPos(-v.x(),v.y(),v.z())));
        GridPos c=ORIGIN; BlueprintAnchor anchor=new BlueprintAnchor(new Pivot(c),Optional.of(c));
        Blueprint multi=BlueprintModelTest.base(1,1,1).anchor(anchor).cell(BlueprintModelTest.cell(c,"controller",StructureRole.CONTROLLER)).build();
        assertTrue(BlueprintRoles.isMultiblock(multi));
        TransformedBlueprint denied=BlueprintTransformer.transform(multi,flip);
        assertFalse(denied.valid()); assertTrue(denied.cells().isEmpty()); assertTrue(denied.sourceLocals().isEmpty()); assertTrue(denied.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-003")));
        TransformedBlueprint allowed=BlueprintTransformer.transform(multi,flip,TransformOptions.allowMirror());
        assertTrue(allowed.valid(),allowed.issues().toString()); assertEquals(1,allowed.cells().size());
        assertEquals(new GridPos(0,0,0),allowed.anchor().controllerCell().orElseThrow()); assertEquals(multi.meta(),multi.meta());
    }
    @Test void blockedStateOrAnchorProducesNoCellsAndCancellationThrowsNoPartialResult() {
        Blueprint badProps=BlueprintModelTest.base(1,1,1).cell(new BlueprintCell(ORIGIN,"x",0,Map.of("mystery","v"),Map.of(),Map.of(),List.of())).build();
        TransformedBlueprint b1=BlueprintTransformer.transform(badProps,TransformMath.identity());
        assertFalse(b1.valid()); assertTrue(b1.cells().isEmpty()); assertTrue(b1.sourceLocals().isEmpty()); assertTrue(b1.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        Blueprint half=BlueprintModelTest.base(1,1,1).cell(new BlueprintCell(ORIGIN,"x",0,Map.of("half","UP"),Map.of(),Map.of(),List.of())).build();
        TransformedBlueprint b2=BlueprintTransformer.transform(half,new Transform(Face.EAST,Face.NORTH,0));
        assertFalse(b2.valid()); assertTrue(b2.cells().isEmpty()); assertTrue(b2.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        TransformedBlueprint badT=BlueprintTransformer.transform(twoCells(),new Transform(Face.UP,Face.UP,0));
        assertFalse(badT.valid()); assertTrue(badT.cells().isEmpty()); assertTrue(badT.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        Blueprint overflowAnchor=new BlueprintBuilder().from(twoCells()).anchor(new BlueprintAnchor(new Pivot(new GridPos(Integer.MIN_VALUE,0,0)),Optional.empty())).build();
        TransformedBlueprint overflow=BlueprintTransformer.transform(overflowAnchor,new Transform(Face.SOUTH,Face.UP,1),TransformOptions.allowMirror());
        assertFalse(overflow.valid()); assertTrue(overflow.cells().isEmpty()); assertTrue(overflow.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-001")));
        AtomicInteger calls=new AtomicInteger(); CancelToken token=()->calls.incrementAndGet()>1;
        assertThrows(CancellationException.class,()->BlueprintTransformer.transform(twoCells(),TransformMath.identity(),TransformOptions.defaults(),token));
        assertTrue(calls.get()>=2);
        assertThrows(CancellationException.class,()->BlueprintTransformer.transform(twoCells(),TransformMath.identity(),TransformOptions.defaults(),()->true));
    }
}
