package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AnchorFormulaTest {
    static final GridPos ORIGIN=new GridPos(0,0,0);
    static Blueprint anchored(int sx,int sy,int sz,GridPos pivot,GridPos controller){
        BlueprintBuilder b=BlueprintModelTest.base(sx,sy,sz).anchor(new BlueprintAnchor(new Pivot(pivot),Optional.ofNullable(controller)));
        if(controller==null)b.cell(BlueprintModelTest.cell(ORIGIN,"stone"));
        else { if(!controller.equals(ORIGIN)) b.cell(BlueprintModelTest.cell(ORIGIN,"stone")); b.cell(BlueprintModelTest.cell(controller,"controller",StructureRole.CONTROLLER)); }
        return b.build();
    }
    @Test void firstCornerNormalizationKeepsFirstDropsNoLowestLayerAndMatchesForwardReverse() {
        GridPos p=new GridPos(5,8,3),q=new GridPos(1,2,9);
        FirstCorner reverse=new FirstCorner(p,q),forward=new FirstCorner(q,p);
        Bounds br=FirstCornerMath.normalize(reverse),bf=FirstCornerMath.normalize(forward);
        assertEquals(new GridPos(1,2,3),br.min()); assertEquals(new GridPos(5,7,7),br.size()); assertEquals(br,bf);
        assertTrue(FirstCornerMath.isReverse(reverse));
        assertFalse(FirstCornerMath.isReverse(new FirstCorner(new GridPos(1,2,3),new GridPos(5,8,9))));
        assertEquals(p,reverse.first()); assertEquals(new GridPos(1,2,3),FirstCornerMath.origin(reverse));
        assertEquals(new GridPos(2,2,2),FirstCornerMath.toLocal(new GridPos(3,4,5),br.min())); assertEquals(new GridPos(3,4,5),FirstCornerMath.toWorld(new GridPos(2,2,2),br.min()));
        assertThrows(ArithmeticException.class,()->FirstCornerMath.toLocal(new GridPos(Integer.MAX_VALUE,0,0),new GridPos(Integer.MIN_VALUE,0,0)));
        assertThrows(IllegalArgumentException.class,()->new FirstCorner(new GridPos(Integer.MIN_VALUE,0,0),new GridPos(Integer.MAX_VALUE,0,0)).normalize());
        Bounds tiny=new FirstCorner(new GridPos(4,4,4),new GridPos(4,4,4)).normalize(); assertEquals(new GridPos(1,1,1),tiny.size());
        assertTrue(FirstCornerMath.isReverse(new FirstCorner(new GridPos(4,5,4),new GridPos(4,4,4))));
    }
    @Test void rotationAnchorFormulaMatchesCequalsWminusTPAndPerAxisTargetBounds() {
        GridPos P=new GridPos(1,2,0),W=new GridPos(10,20,30); Blueprint src=anchored(2,3,2,P,null);
        Transform t=new Transform(Face.WEST,Face.UP,0);
        PositionResult r=AnchorFormula.position(src,t,W);
        assertTrue(r.valid(),r.issues().toString()); assertTrue(r.controllerWorld().isEmpty()); assertEquals(W,r.world());
        long[] tp=TransformMath.applyLong(t,P.x(),P.y(),P.z());
        long cx=(long)W.x()-tp[0],cy=(long)W.y()-tp[1],cz=(long)W.z()-tp[2];
        GridPos C=r.origin(); assertEquals(new GridPos((int)cx,(int)cy,(int)cz),C);
        long[] te=TransformMath.applyLong(t,src.size().x()-1L,src.size().y()-1L,src.size().z()-1L);
        long ex=cx+te[0],ey=cy+te[1],ez=cz+te[2];
        long mnx=Math.min(cx,ex),mny=Math.min(cy,ey),mnz=Math.min(cz,ez),mxx=Math.max(cx,ex),mxy=Math.max(cy,ey),mxz=Math.max(cz,ez);
        assertEquals(new GridPos((int)mnx,(int)mny,(int)mnz),r.targetMin()); assertEquals(new GridPos((int)mxx,(int)mxy,(int)mxz),r.targetMax());
        assertEquals(new GridPos((int)(mxx-mnx+1),(int)(mxy-mny+1),(int)(mxz-mnz+1)),r.targetBounds().size());
        assertTrue(r.targetMin().x()<r.origin().x(),"negative rotation axis means C is not target min");
        assertEquals(C.x(),r.targetMax().x());
        PositionResult identity=AnchorFormula.position(BlueprintModelTest.base(2,3,4).cell(BlueprintModelTest.cell(ORIGIN,"a")).build(),TransformMath.identity(),W);
        assertTrue(identity.valid()); assertEquals(W,identity.origin()); assertEquals(W,identity.targetMin()); assertEquals(new GridPos(W.x()+1,W.y()+2,W.z()+3),identity.targetMax());
    }
    @Test void overflowOrInvalidTransformReturns001Or002WithoutClamping() {
        Blueprint src=anchored(2,3,2,new GridPos(1,1,0),null); Transform id=TransformMath.identity();
        PositionResult cOverflow=AnchorFormula.position(src,id,new GridPos(Integer.MIN_VALUE,0,0));
        assertFalse(cOverflow.valid()); assertTrue(cOverflow.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-001"))); assertNull(cOverflow.origin()); assertNull(cOverflow.targetBounds());
        Blueprint small=anchored(2,1,1,ORIGIN,null);
        PositionResult boundsOverflow=AnchorFormula.position(small,id,new GridPos(Integer.MAX_VALUE,0,0));
        assertFalse(boundsOverflow.valid()); assertTrue(boundsOverflow.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-001"))); assertNull(boundsOverflow.origin());
        PositionResult bad=AnchorFormula.position(src,new Transform(Face.UP,Face.UP,0),new GridPos(2,2,2));
        assertFalse(bad.valid()); assertTrue(bad.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-002")));
        PositionResult zero=AnchorFormula.position(BlueprintModelTest.base(0,1,1).build(),id,new GridPos(2,2,2));
        assertFalse(zero.valid()); assertTrue(zero.issues().stream().anyMatch(i->i.code().equals("RTS-BLD-006")));
    }
}
