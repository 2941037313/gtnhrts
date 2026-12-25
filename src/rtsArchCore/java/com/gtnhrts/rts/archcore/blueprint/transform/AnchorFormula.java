package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** C06 section 3 anchor formulas: C=W-T(P), world=C+T(p), controller=C+T(c), all long intermediates. */
public final class AnchorFormula {
    private static final long IMIN = Integer.MIN_VALUE, IMAX = Integer.MAX_VALUE;
    private AnchorFormula() { }
    private static boolean fits(long v) { return v >= IMIN && v <= IMAX; }
    private static PositionResult fail(GridPos anchorCell, List<BlueprintIssue> issues) {
        return new PositionResult(null, anchorCell, Optional.empty(), null, issues);
    }
    public static PositionResult position(Blueprint blueprint, Transform transform, GridPos anchorCell) {
        Objects.requireNonNull(blueprint, "blueprint"); Objects.requireNonNull(anchorCell, "anchorCell");
        List<BlueprintIssue> issues = new ArrayList<>();
        String bad = TransformMath.validate(transform);
        if (bad != null) { issues.add(BlueprintIssues.blocker(bad, null, "invalid transform")); return fail(anchorCell, issues); }
        GridPos size = blueprint.size();
        if (size.x() <= 0 || size.y() <= 0 || size.z() <= 0) { issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size must be positive")); return fail(anchorCell, issues); }
        BlueprintAnchor anchor = blueprint.anchor(); GridPos p = anchor.pivot().local();
        long[] tp = TransformMath.applyLong(transform, p.x(), p.y(), p.z());
        if (!fits(tp[0]) || !fits(tp[1]) || !fits(tp[2])) { issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, p, "transformed pivot outside int")); return fail(anchorCell, issues); }
        long cx = (long) anchorCell.x() - tp[0], cy = (long) anchorCell.y() - tp[1], cz = (long) anchorCell.z() - tp[2];
        if (!fits(cx) || !fits(cy) || !fits(cz)) { issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, anchorCell, "target origin exceeds int")); return fail(anchorCell, issues); }
        GridPos c = new GridPos((int) cx, (int) cy, (int) cz);
        long[] tEnd = TransformMath.applyLong(transform, size.x() - 1L, size.y() - 1L, size.z() - 1L);
        long[] end = {cx + tEnd[0], cy + tEnd[1], cz + tEnd[2]};
        if (!fits(end[0]) || !fits(end[1]) || !fits(end[2])) { issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, anchorCell, "target bounds exceed int")); return fail(anchorCell, issues); }
        long minX = Math.min(cx, end[0]), minY = Math.min(cy, end[1]), minZ = Math.min(cz, end[2]);
        long maxX = Math.max(cx, end[0]), maxY = Math.max(cy, end[1]), maxZ = Math.max(cz, end[2]);
        long sx = maxX - minX + 1L, sy = maxY - minY + 1L, sz = maxZ - minZ + 1L;
        if (!fits(sx) || !fits(sy) || !fits(sz)) { issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, anchorCell, "target bounds size exceeds int")); return fail(anchorCell, issues); }
        Optional<GridPos> controllerWorld = Optional.empty();
        if (anchor.controllerCell().isPresent()) {
            GridPos cc = anchor.controllerCell().get(); long[] tc = TransformMath.applyLong(transform, cc.x(), cc.y(), cc.z());
            long wx = cx + tc[0], wy = cy + tc[1], wz = cz + tc[2];
            if (!fits(wx) || !fits(wy) || !fits(wz)) { issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, cc, "controller world exceeds int")); return fail(anchorCell, issues); }
            controllerWorld = Optional.of(new GridPos((int) wx, (int) wy, (int) wz));
        }
        Bounds bounds = new Bounds(new GridPos((int) minX, (int) minY, (int) minZ), new GridPos((int) sx, (int) sy, (int) sz));
        return new PositionResult(c, anchorCell, controllerWorld, bounds, issues);
    }
    public static PositionResult position(TransformedBlueprint transformed, GridPos anchorCell) {
        Objects.requireNonNull(transformed, "transformed");
        if (!transformed.valid()) return fail(anchorCell, transformed.issues());
        return position(transformed.source(), transformed.transform(), anchorCell);
    }
    public static Optional<GridPos> controllerWorld(Blueprint blueprint, Transform transform, GridPos anchorCell) {
        PositionResult p = position(blueprint, transform, anchorCell); return p.valid() ? p.controllerWorld() : Optional.empty();
    }
    public static Optional<GridPos> controllerWorldAt(Blueprint blueprint, Transform transform, GridPos anchorCell, ArraySpec array, int kx, int ky, int kz) {
        Objects.requireNonNull(array, "array");
        if (array.countX() < 1 || array.countY() < 1 || array.countZ() < 1 || kx < 0 || ky < 0 || kz < 0 || kx >= array.countX() || ky >= array.countY() || kz >= array.countZ()) return Optional.empty();
        PositionResult p = position(blueprint, transform, anchorCell);
        if (!p.valid() || p.controllerWorld().isEmpty()) return Optional.empty();
        long dx = (long) kx * array.step().x(), dy = (long) ky * array.step().y(), dz = (long) kz * array.step().z();
        long[] td = TransformMath.applyLong(transform, dx, dy, dz);
        GridPos base = p.controllerWorld().get();
        long x = (long) base.x() + td[0], y = (long) base.y() + td[1], z = (long) base.z() + td[2];
        if (!fits(x) || !fits(y) || !fits(z)) return Optional.empty();
        return Optional.of(new GridPos((int) x, (int) y, (int) z));
    }
    public static boolean fitsInt(long v) { return fits(v); }
}
