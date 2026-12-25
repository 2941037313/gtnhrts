package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.transform.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class TransformExhaustiveTest {
    static int[] vec(Face f) {
        return switch (f) { case DOWN -> new int[]{0,-1,0}; case UP -> new int[]{0,1,0}; case NORTH -> new int[]{0,0,-1}; case SOUTH -> new int[]{0,0,1}; case WEST -> new int[]{-1,0,0}; case EAST -> new int[]{1,0,0}; };
    }
    static Face cross(int[] a,int[] b) {
        int[] v={a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]};
        for(Face f:Face.values()){int[] q=vec(f);if(q[0]==v[0]&&q[1]==v[1]&&q[2]==v[2])return f;} throw new AssertionError("not face");
    }
    @Test void allTwentyFourOrientationsTimesEightMirrorsAreUniqueInvertibleSignedAxisPermutations() {
        assertEquals(24, OrientationTable.size()); assertEquals(OrientationTable.all().size(),new HashSet<>(OrientationTable.all()).size());
        assertEquals(new OrientationTable.Orientation(Face.SOUTH,Face.UP),OrientationTable.identity());
        assertTrue(OrientationTable.indexOf(Face.SOUTH,Face.UP)>=0);
        Set<String> signatures=new HashSet<>(); Set<String> descriptors=new HashSet<>();
        for (OrientationTable.Orientation o:OrientationTable.all()) for(int m=0;m<8;m++){
            Transform t=new Transform(o.forward(),o.up(),m); assertNull(TransformMath.validate(t));
            assertTrue(TransformMath.isValid(t));
            long[] x=TransformMath.applyLong(t,1,0,0), y=TransformMath.applyLong(t,0,1,0), z=TransformMath.applyLong(t,0,0,1);
            Face east=(m&1)!=0?opposite(cross(vec(o.up()),vec(o.forward()))):cross(vec(o.up()),vec(o.forward()));
            Face up=(m&2)!=0?opposite(o.up()):o.up(); Face forward=(m&4)!=0?opposite(o.forward()):o.forward();
            assertEquals(east,face(x)); assertEquals(up,face(y)); assertEquals(forward,face(z));
            assertEquals(forward,TransformMath.faceAfter(t,Face.SOUTH)); assertEquals(up,TransformMath.faceAfter(t,Face.UP));
            assertEquals(east,TransformMath.faceAfter(t,Face.EAST)); assertEquals(up,TransformMath.faceAfter(t,Face.UP)); assertEquals(forward,TransformMath.faceAfter(t,Face.SOUTH));
            TransformMath.Axis expectedAxis = switch (o.forward()) { case NORTH,SOUTH -> TransformMath.Axis.Z; case WEST,EAST -> TransformMath.Axis.X; case UP,DOWN -> TransformMath.Axis.Y; };
            assertEquals(expectedAxis,TransformMath.axisAfter(t,TransformMath.Axis.Z));
            descriptors.add(o.forward()+":"+o.up()+":"+m);
            signatures.add(Arrays.toString(x)+Arrays.toString(y)+Arrays.toString(z));
            Transform inv=TransformMath.invert(t); assertNull(TransformMath.validate(inv));
            for(long[] p:new long[][]{{-3,7,11},{123456,-654321,77},{0,0,0}}){
                long[] q=TransformMath.applyLong(t,p[0],p[1],p[2]); long[] back=TransformMath.applyLong(inv,q[0],q[1],q[2]);
                assertArrayEquals(p,back); assertArrayEquals(p,TransformMath.applyLong(inv,TransformMath.applyLong(t,p[0],p[1],p[2])[0],TransformMath.applyLong(t,p[0],p[1],p[2])[1],TransformMath.applyLong(t,p[0],p[1],p[2])[2]));
            }
        }
        // 192 distinct valid Transform descriptors, but even-parity mirrors coincide with proper rotations.
        // The group of signed axis permutation matrices has only 48 elements, so distinct T maps are 48.
        assertEquals(192,descriptors.size()); assertEquals(48,signatures.size());
        Transform mirrorXY=new Transform(Face.SOUTH,Face.UP,3);
        Transform rotationZ=new Transform(Face.SOUTH,Face.DOWN,0);
        assertArrayEquals(TransformMath.applyLong(rotationZ,2,-3,5),TransformMath.applyLong(mirrorXY,2,-3,5));
        assertNotEquals(mirrorXY,rotationZ);
    }
    private static Face face(long[] v){for(Face f:Face.values()){int[] q=vec(f);if(q[0]==v[0]&&q[1]==v[1]&&q[2]==v[2])return f;}return null;}
    private static Face opposite(Face f){return switch(f){case DOWN->Face.UP;case UP->Face.DOWN;case NORTH->Face.SOUTH;case SOUTH->Face.NORTH;case WEST->Face.EAST;case EAST->Face.WEST;};}
    @Test void rotationExampleAndMirrorBeforeRotationOrderAreExact() {
        Transform identity=TransformMath.identity(); assertEquals(Face.SOUTH,identity.forward()); assertEquals(Face.UP,identity.up()); assertEquals(0,identity.mirrorMask());
        assertEquals(new GridPos(3,4,5),TransformMath.apply(identity,new GridPos(3,4,5)));
        Transform rot=new Transform(Face.WEST,Face.UP,0); // right-handed quarter turn: +Z->WEST, +X->SOUTH
        assertEquals(Face.WEST,TransformMath.faceAfter(rot,Face.SOUTH)); assertEquals(Face.SOUTH,TransformMath.faceAfter(rot,Face.EAST));
        assertArrayEquals(new long[]{0,0,1},TransformMath.applyLong(rot,1,0,0)); assertArrayEquals(new long[]{-1,0,0},TransformMath.applyLong(rot,0,0,1));
        Transform mirrorThenRotate=new Transform(Face.WEST,Face.UP,1);
        assertArrayEquals(new long[]{0,0,-1},TransformMath.applyLong(mirrorThenRotate,1,0,0));
        assertEquals(Face.NORTH,TransformMath.faceAfter(mirrorThenRotate,Face.EAST)); // rotate-then-mirror would yield SOUTH
        assertArrayEquals(new long[]{1,-3,-4},TransformMath.applyLong(new Transform(Face.SOUTH,Face.UP,6),1,3,4));
        assertEquals("x",TransformMath.axisAfter(identity,"x")); assertEquals("z",TransformMath.axisAfter(rot,"x"));
    }
    @Test void illegalOrientationsAndMaskBitsReturn002AndCannotBeApplied() {
        for(Transform bad:new Transform[]{new Transform(Face.UP,Face.UP,0),new Transform(Face.NORTH,Face.SOUTH,0),new Transform(Face.SOUTH,Face.UP,8),new Transform(Face.SOUTH,Face.UP,-1),new Transform(Face.UP,Face.DOWN,2),null}){
            assertEquals(BlueprintIssues.UNSUPPORTED_STATE,TransformMath.validate(bad)); assertFalse(TransformMath.isValid(bad));
        }
        assertThrows(IllegalArgumentException.class,()->TransformMath.apply(new Transform(Face.UP,Face.UP,0),new GridPos(1,1,1)));
        assertThrows(IllegalArgumentException.class,()->TransformMath.faceAfter(new Transform(Face.NORTH,Face.SOUTH,0),Face.UP));
        assertThrows(IllegalArgumentException.class,()->TransformMath.invert(new Transform(Face.SOUTH,Face.UP,8)));
    }
    @Test void canonicalRepresentativesDeduplicateTo48AndAreClosedUnderInverseAndComposition() {
        List<Transform> descriptors=TransformMath.allDescriptors(); List<Transform> unique=TransformMath.uniqueTransforms();
        assertEquals(192,descriptors.size()); assertEquals(192,new HashSet<>(descriptors).size());
        assertEquals(48,unique.size()); assertEquals(48,new HashSet<>(unique).size());
        Map<Transform,Integer> classes=new HashMap<>();
        for(Transform t:descriptors){
            assertNull(TransformMath.validate(t)); Transform c=TransformMath.canonical(t);
            assertEquals(c,TransformMath.canonical(c)); assertTrue(TransformMath.equivalent(t,c)); assertTrue(unique.contains(c));
            classes.merge(c,1,Integer::sum);
        }
        assertEquals(48,classes.size()); assertTrue(classes.values().stream().allMatch(n->n==4));
        Set<Transform> set=new HashSet<>(unique);
        for(Transform u:unique){
            assertTrue(u.mirrorMask()==0||u.mirrorMask()==1,"canonical mask is a proper or single-mirror representative");
            Transform inv=TransformMath.invert(u); assertTrue(set.contains(inv)); assertEquals(TransformMath.identity(),TransformMath.compose(u,inv));
            for(Transform v:unique){Transform composed=TransformMath.compose(u,v); assertTrue(set.contains(composed));}
        }
        assertThrows(IllegalArgumentException.class,()->TransformMath.canonical(new Transform(Face.UP,Face.UP,0)));
        assertFalse(TransformMath.equivalent(new Transform(Face.UP,Face.UP,0),TransformMath.identity()));
    }
}
