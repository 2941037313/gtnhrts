package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Pure signed-axis permutation T = R o F: mirror first, then the proper rotation (forward, up). */
public final class TransformMath {
    public enum Axis { X, Y, Z }
    private static final List<Transform> ALL_DESCRIPTORS = buildDescriptors();
    private static final List<Transform> UNIQUE_TRANSFORMS = buildUnique();
    private TransformMath() { }
    private static int[] vector(Face f) {
        return switch (f) {
            case DOWN -> new int[]{0,-1,0}; case UP -> new int[]{0,1,0};
            case NORTH -> new int[]{0,0,-1}; case SOUTH -> new int[]{0,0,1};
            case WEST -> new int[]{-1,0,0}; case EAST -> new int[]{1,0,0};
        };
    }
    private static int[] cross(int[] a, int[] b) { return new int[]{a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]}; }
    private static Face faceOf(int[] v) { for (Face f : Face.values()) { int[] x = vector(f); if (x[0]==v[0] && x[1]==v[1] && x[2]==v[2]) return f; } return null; }
    /** null when legal; otherwise RTS-BLD-002. */
    public static String validate(Transform t) {
        if (t == null || t.forward() == null || t.up() == null || (t.mirrorMask() & ~7) != 0) return BlueprintIssues.UNSUPPORTED_STATE;
        int[] f = vector(t.forward()), u = vector(t.up());
        int dot = f[0]*u[0] + f[1]*u[1] + f[2]*u[2];
        if (dot != 0) return BlueprintIssues.UNSUPPORTED_STATE;
        int[] x = cross(u, f); if (x[0] == 0 && x[1] == 0 && x[2] == 0) return BlueprintIssues.UNSUPPORTED_STATE;
        return null;
    }
    public static boolean isValid(Transform t) { return validate(t) == null; }
    public static Transform identity() { return new Transform(Face.SOUTH, Face.UP, 0); }
    /** All 192 legal (24 orientations x 8 masks) descriptors; these are NOT 192 distinct transforms. */
    public static List<Transform> allDescriptors() {
        return ALL_DESCRIPTORS;
    }
    private static boolean sameMatrix(Transform a, Transform b) {
        for (long[] e : new long[][]{{1,0,0},{0,1,0},{0,0,1}}) {
            long[] x = applyLong(a, e[0], e[1], e[2]), y = applyLong(b, e[0], e[1], e[2]);
            if (x[0] != y[0] || x[1] != y[1] || x[2] != y[2]) return false;
        }
        return true;
    }
    /** Canonical descriptor of the actual matrix: mask 0 for proper rotations, mask 1 for improper ones. */
    public static Transform canonical(Transform t) {
        require(t);
        for (int m = 0; m < 8; m++) for (OrientationTable.Orientation o : OrientationTable.all()) {
            Transform candidate = new Transform(o.forward(), o.up(), m);
            if (sameMatrix(candidate, t)) return candidate;
        }
        throw new IllegalStateException("no canonical transform for validated matrix");
    }
    /** The 48 distinct signed-axis permutation matrices, each represented once by its canonical descriptor. */
    public static List<Transform> uniqueTransforms() {
        return UNIQUE_TRANSFORMS;
    }
    private static List<Transform> buildDescriptors() {
        List<Transform> out = new ArrayList<>(192);
        for (OrientationTable.Orientation o : OrientationTable.all()) for (int m = 0; m < 8; m++) out.add(new Transform(o.forward(), o.up(), m));
        return List.copyOf(out);
    }
    private static List<Transform> buildUnique() {
        List<Transform> out = new ArrayList<>(48);
        for (int m = 0; m < 8; m++) for (OrientationTable.Orientation o : OrientationTable.all()) {
            Transform candidate = new Transform(o.forward(), o.up(), m);
            if (candidate.equals(canonical(candidate))) out.add(candidate);
        }
        return List.copyOf(out);
    }
    public static boolean equivalent(Transform a, Transform b) {
        return isValid(a) && isValid(b) && sameMatrix(a, b);
    }
    /** Applies inner first, then outer; the result is the canonical representative of the composition. */
    public static Transform compose(Transform outer, Transform inner) {
        require(outer); require(inner);
        for (Transform candidate : uniqueTransforms()) {
            boolean ok = true;
            for (long[] e : new long[][]{{1,0,0},{0,1,0},{0,0,1}}) {
                long[] mid = applyLong(inner, e[0], e[1], e[2]); long[] expected = applyLong(outer, mid[0], mid[1], mid[2]);
                long[] got = applyLong(candidate, e[0], e[1], e[2]);
                if (expected[0] != got[0] || expected[1] != got[1] || expected[2] != got[2]) { ok = false; break; }
            }
            if (ok) return candidate;
        }
        throw new IllegalStateException("composition is not a signed axis permutation");
    }
    private static void require(Transform t) { if (!isValid(t)) throw new IllegalArgumentException("invalid transform: " + BlueprintIssues.UNSUPPORTED_STATE); }
    /** All intermediates and the result are long; no clamping or wrapping. */
    public static long[] applyLong(Transform t, long x, long y, long z) {
        require(t); int[] f = vector(t.forward()), u = vector(t.up()), rx = cross(u, f);
        long fx = (t.mirrorMask() & 1) != 0 ? -x : x;
        long fy = (t.mirrorMask() & 2) != 0 ? -y : y;
        long fz = (t.mirrorMask() & 4) != 0 ? -z : z;
        return new long[]{fx*rx[0] + fy*u[0] + fz*f[0], fx*rx[1] + fy*u[1] + fz*f[1], fx*rx[2] + fy*u[2] + fz*f[2]};
    }
    public static GridPos apply(Transform t, GridPos p) {
        Objects.requireNonNull(p, "p"); long[] v = applyLong(t, p.x(), p.y(), p.z());
        if (v[0] < Integer.MIN_VALUE || v[0] > Integer.MAX_VALUE || v[1] < Integer.MIN_VALUE || v[1] > Integer.MAX_VALUE || v[2] < Integer.MIN_VALUE || v[2] > Integer.MAX_VALUE)
            throw new ArithmeticException("transformed coordinate exceeds int range");
        return new GridPos((int) v[0], (int) v[1], (int) v[2]);
    }
    public static Face faceAfter(Transform t, Face face) {
        Objects.requireNonNull(face, "face"); require(t); int[] v = vector(face); long[] r = applyLong(t, v[0], v[1], v[2]);
        return faceOf(new int[]{(int) r[0], (int) r[1], (int) r[2]});
    }
    public static Axis axisAfter(Transform t, Axis axis) {
        Objects.requireNonNull(axis, "axis"); long[] v = axis == Axis.X ? new long[]{1,0,0} : axis == Axis.Y ? new long[]{0,1,0} : new long[]{0,0,1};
        long[] r = applyLong(t, v[0], v[1], v[2]);
        if (r[0] != 0) return Axis.X; if (r[1] != 0) return Axis.Y; if (r[2] != 0) return Axis.Z;
        throw new IllegalStateException("axis transform invariant");
    }
    /** Lowercase Minecraft axis property value: x/y/z (input case-insensitive). */
    public static String axisAfter(Transform t, String axis) {
        Objects.requireNonNull(axis, "axis");
        Axis a = switch (axis.toLowerCase(java.util.Locale.ROOT)) { case "x" -> Axis.X; case "y" -> Axis.Y; case "z" -> Axis.Z; default -> throw new IllegalArgumentException("unknown axis: " + axis); };
        return axisAfter(t, a).name().toLowerCase(java.util.Locale.ROOT);
    }
    public static Transform invert(Transform t) {
        require(t);
        for (Transform cand : uniqueTransforms()) {
            long[] xx = applyLong(cand, applyLong(t, 1,0,0)[0], applyLong(t,1,0,0)[1], applyLong(t,1,0,0)[2]);
            long[] yy = applyLong(cand, applyLong(t,0,1,0)[0], applyLong(t,0,1,0)[1], applyLong(t,0,1,0)[2]);
            long[] zz = applyLong(cand, applyLong(t,0,0,1)[0], applyLong(t,0,0,1)[1], applyLong(t,0,0,1)[2]);
            if (xx[0]==1 && xx[1]==0 && xx[2]==0 && yy[0]==0 && yy[1]==1 && yy[2]==0 && zz[0]==0 && zz[1]==0 && zz[2]==1) return cand;
        }
        throw new IllegalStateException("no inverse orientation");
    }
}
