package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ControllerPlacementTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static Blueprint controlled(int sx,int sy,int sz,GridPos pivot,GridPos controller){
        BlueprintBuilder b=BlueprintModelTest.base(sx,sy,sz).anchor(new BlueprintAnchor(new Pivot(pivot),Optional.of(controller)));
        b.cell(BlueprintModelTest.cell(controller,"controller",StructureRole.CONTROLLER));
        if(!controller.equals(ORIGIN))b.cell(BlueprintModelTest.cell(ORIGIN,"stone"));
        return b.build();
    }
    @Test void ebfOriginControllerIsTargetOriginWhileArbitraryPivotNeverPretendsClickIsController() {
        Transform id=TransformMath.identity(); GridPos w=new GridPos(10,20,30);
        Blueprint ebf=controlled(2,2,2,ORIGIN,ORIGIN); assertTrue(BlueprintModel.isValid(ebf),ebf.issues().toString());
        PositionResult pe=AnchorFormula.position(ebf,id,w);
        assertTrue(pe.valid()); assertEquals(w,pe.origin()); assertEquals(Optional.of(w),pe.controllerWorld());
        Blueprint distinct=controlled(2,1,1,ORIGIN,new GridPos(1,0,0)); assertTrue(BlueprintModel.isValid(distinct),distinct.issues().toString());
        PositionResult pd=AnchorFormula.position(distinct,id,w);
        assertTrue(pd.valid()); assertEquals(w,pd.origin()); assertEquals(Optional.of(new GridPos(11,20,30)),pd.controllerWorld());
        assertNotEquals(pd.world(),pd.controllerWorld().orElseThrow(),"clicked anchor W is not automatically the controller");
        assertTrue(AnchorFormula.position(BlueprintModelTest.base(1,1,1).cell(BlueprintModelTest.cell(ORIGIN,"stone")).build(),id,w).controllerWorld().isEmpty());
    }
    @Test void controllerFormulaWithNegativeRailcraftCellAndRotationsMatchesCPlusTc() {
        GridPos rc=new GridPos(0,1,-1), w=new GridPos(10,20,30);
        Transform t=new Transform(Face.WEST,Face.UP,0);
        Blueprint pivotAtOrigin=BlueprintModelBuilder.controlledAtOrigin(rc); // explicit helper below
        PositionResult r=AnchorFormula.position(pivotAtOrigin,t,w);
        assertTrue(r.valid(),r.issues().toString()); assertEquals(w,r.origin()); // pivot is A=(0,0,0)
        long[] tc=TransformMath.applyLong(t,rc.x(),rc.y(),rc.z());
        assertEquals(Optional.of(new GridPos((int)(w.x()+tc[0]),(int)(w.y()+tc[1]),(int)(w.z()+tc[2]))),r.controllerWorld());
        Blueprint pivotAtController=BlueprintModelTest.base(3,3,3).anchor(new BlueprintAnchor(new Pivot(rc),Optional.of(rc)))
                .cell(new BlueprintCell(rc,"railcraft:coke_oven",0,Map.of(),Map.of(),Map.of(),List.of(StructureRole.CONTROLLER))).build();
        PositionResult atC=AnchorFormula.position(pivotAtController,t,w);
        assertTrue(atC.valid(),atC.issues().toString()); assertEquals(Optional.of(w),atC.controllerWorld());
    }
    /** Minimal raw blueprint whose pivot stays A while the controller is the negative Railcraft cell. */
    private static final class BlueprintModelBuilder {
        static Blueprint controlledAtOrigin(GridPos c) {
            return BlueprintModelTest.base(3,3,3).anchor(new BlueprintAnchor(new Pivot(ORIGIN),Optional.of(c)))
                    .cell(new BlueprintCell(c,"railcraft:coke_oven",0,Map.of(),Map.of(),Map.of(),List.of(StructureRole.CONTROLLER))).build();
        }
    }
    @Test void arrayControllerWorldsPerCopyRotatedAndFirstEqualsAnchorWhenPivotIsController() {
        GridPos c=new GridPos(1,1,1); Blueprint bp=controlled(3,3,3,c,c); assertTrue(BlueprintModel.isValid(bp),bp.issues().toString());
        Transform t=new Transform(Face.WEST,Face.UP,0); GridPos w=new GridPos(20,30,40);
        TransformedBlueprint tr=BlueprintTransformer.transform(bp,t); assertTrue(tr.valid(),tr.issues().toString());
        ArraySpec arr=new ArraySpec(3,1,1,new GridPos(2,0,0),false);
        ArrayLayout l=ArrayExpander.expand(tr,w,arr); assertTrue(l.valid(),l.issues().toString());
        assertEquals(3,l.copies()); assertEquals(3,l.controllerWorlds().size());
        assertEquals(Optional.of(w),l.controllerWorlds().get(0));
        PositionResult pos=AnchorFormula.position(tr,w); GridPos C=pos.origin(); long[] tc=TransformMath.applyLong(t,c.x(),c.y(),c.z());
        for(int k=0;k<3;k++){
            long[] td=TransformMath.applyLong(t,(long)k*2,0,0);
            GridPos expected=new GridPos((int)(C.x()+tc[0]+td[0]),(int)(C.y()+tc[1]+td[1]),(int)(C.z()+tc[2]+td[2]));
            assertEquals(Optional.of(expected),l.controllerWorlds().get(k)); assertEquals(Optional.of(expected),AnchorFormula.controllerWorldAt(bp,t,w,arr,k,0,0));
            assertEquals(td[2],l.controllerWorlds().get(k).orElseThrow().z()-w.z());
        }
        // Target bounds include all copies and T(size-1), so the negative rotation axis need not start at C.
        long[] te=TransformMath.applyLong(t,tr.source().size().x()-1L,tr.source().size().y()-1L,tr.source().size().z()-1L);
        long minX=Long.MAX_VALUE,minY=Long.MAX_VALUE,minZ=Long.MAX_VALUE,maxX=Long.MIN_VALUE,maxY=Long.MIN_VALUE,maxZ=Long.MIN_VALUE;
        for(int k=0;k<3;k++){
            long[] td=TransformMath.applyLong(t,(long)k*2,0,0);
            long bx=C.x()+td[0],by=C.y()+td[1],bz=C.z()+td[2];
            for(long[] q:new long[][]{{bx,by,bz},{bx+te[0],by+te[1],bz+te[2]}}){minX=Math.min(minX,q[0]);minY=Math.min(minY,q[1]);minZ=Math.min(minZ,q[2]);maxX=Math.max(maxX,q[0]);maxY=Math.max(maxY,q[1]);maxZ=Math.max(maxZ,q[2]);}
        }
        assertEquals(new GridPos((int)minX,(int)minY,(int)minZ),l.targetMin()); assertEquals(new GridPos((int)maxX,(int)maxY,(int)maxZ),l.targetMax());
        assertTrue(l.targetMin().x()<C.x(),"negative rotated extent is below C");
    }
}
