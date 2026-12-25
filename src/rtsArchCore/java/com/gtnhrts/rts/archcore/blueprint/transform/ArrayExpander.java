package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/**
 * Deterministic array expansion in (kz,ky,kx) order. Same expected worlds share the lowest copy;
 * conflicting expectations block unless allowOverlap, where the highest copy wins with a warning.
 */
public final class ArrayExpander {
    private static final long IMIN = Integer.MIN_VALUE, IMAX = Integer.MAX_VALUE;
    private ArrayExpander() { }
    private static boolean fits(long x, long y, long z) { return x >= IMIN && x <= IMAX && y >= IMIN && y <= IMAX && z >= IMIN && z <= IMAX; }
    private static void checkpoint(CancelToken token) { if (token.isCancelled()) throw new CancellationException("array expansion cancelled"); }
    private static boolean sameExpected(BlueprintCell a, BlueprintCell b) {
        return a.blockId().equals(b.blockId()) && a.meta() == b.meta() && a.props().equals(b.props())
                && a.config().equals(b.config()) && a.beFields().equals(b.beFields());
    }
    public static ArrayLayout expand(TransformedBlueprint transformed, GridPos anchorCell, ArraySpec array) {
        return expand(transformed, anchorCell, array, CancelToken.none());
    }
    public static ArrayLayout expand(TransformedBlueprint transformed, GridPos anchorCell, ArraySpec array, CancelToken cancel) {
        Objects.requireNonNull(transformed, "transformed"); Objects.requireNonNull(anchorCell, "anchorCell"); Objects.requireNonNull(array, "array");
        CancelToken token = cancel == null ? CancelToken.none() : cancel; checkpoint(token);
        List<BlueprintIssue> issues = new ArrayList<>(transformed.issues());
        if (!transformed.valid()) return invalid(transformed, anchorCell, array, 0, issues);
        ArraySpecValidator.Validation val = ArraySpecValidator.validate(array, transformed.cells().size());
        if (!val.valid()) { issues.addAll(val.issues()); return invalid(transformed, anchorCell, array, val.copies(), issues); }
        PositionResult pos = AnchorFormula.position(transformed, anchorCell);
        if (!pos.valid()) { issues.addAll(pos.issues()); return invalid(transformed, anchorCell, array, val.copies(), issues); }
        int copies = val.copies(); Transform t = transformed.transform();
        long cx = pos.origin().x(), cy = pos.origin().y(), cz = pos.origin().z();
        GridPos srcSize = transformed.source().size(); long[] tEnd = TransformMath.applyLong(t, srcSize.x() - 1L, srcSize.y() - 1L, srcSize.z() - 1L);
        Optional<GridPos> ctrlPrime = transformed.anchor().controllerCell();
        List<ArrayPlacement> placements = new ArrayList<>();
        List<Optional<GridPos>> controllerWorlds = new ArrayList<>(copies);
        List<BlueprintCell> cells = new ArrayList<>(transformed.cells().values());
        cells.sort(Comparator.comparingInt((BlueprintCell c) -> c.local().x()).thenComparingInt(c -> c.local().y()).thenComparingInt(c -> c.local().z()));
        long minX = Long.MAX_VALUE, minY = Long.MAX_VALUE, minZ = Long.MAX_VALUE, maxX = Long.MIN_VALUE, maxY = Long.MIN_VALUE, maxZ = Long.MIN_VALUE;
        boolean overflow = false, reportedOverflow = false;
        for (int kz = 0; kz < array.countZ(); kz++) for (int ky = 0; ky < array.countY(); ky++) for (int kx = 0; kx < array.countX(); kx++) {
            checkpoint(token);
            int copyIndex = kx + array.countX() * (ky + array.countY() * kz);
            long[] td = TransformMath.applyLong(t, (long) kx * array.step().x(), (long) ky * array.step().y(), (long) kz * array.step().z());
            long bx = cx + td[0], by = cy + td[1], bz = cz + td[2];
            long ex = bx + tEnd[0], ey = by + tEnd[1], ez = bz + tEnd[2];
            boolean baseFit = fits(td[0], td[1], td[2]) && fits(bx, by, bz);
            boolean allFit = baseFit && fits(ex, ey, ez);
            if (!allFit) { overflow = true; if (!reportedOverflow) { issues.add(BlueprintIssues.blocker("RTS-BLD-001", null, "array target bounds or translation overflow int")); reportedOverflow = true; } }
            if (allFit) {
                minX = Math.min(minX, Math.min(bx, ex)); minY = Math.min(minY, Math.min(by, ey)); minZ = Math.min(minZ, Math.min(bz, ez));
                maxX = Math.max(maxX, Math.max(bx, ex)); maxY = Math.max(maxY, Math.max(by, ey)); maxZ = Math.max(maxZ, Math.max(bz, ez));
            }
            if (ctrlPrime.isPresent()) {
                GridPos cp = ctrlPrime.get(); long wx = cx + cp.x() + td[0], wy = cy + cp.y() + td[1], wz = cz + cp.z() + td[2];
                if (fits(wx, wy, wz) && fits(td[0], td[1], td[2])) controllerWorlds.add(Optional.of(new GridPos((int) wx, (int) wy, (int) wz)));
                else { controllerWorlds.add(Optional.empty()); overflow = true; if (!reportedOverflow) { issues.add(BlueprintIssues.blocker("RTS-BLD-001", null, "controller world overflow int")); reportedOverflow = true; } }
            } else controllerWorlds.add(Optional.empty());
            if (!baseFit) continue;
            for (BlueprintCell cell : cells) {
                checkpoint(token); GridPos local = cell.local();
                long wx = bx + local.x(), wy = by + local.y(), wz = bz + local.z();
                if (!fits(wx, wy, wz)) { overflow = true; if (!reportedOverflow) { issues.add(BlueprintIssues.blocker("RTS-BLD-001", local, "array world coordinate overflow int")); reportedOverflow = true; } continue; }
                GridPos sourceLocal = transformed.sourceLocals().get(local);
                placements.add(new ArrayPlacement(copyIndex, kx, ky, kz, sourceLocal, local, new GridPos((int) wx, (int) wy, (int) wz)));
            }
        }
        if (overflow) {
            return new ArrayLayout(transformed, anchorCell, pos.origin(), null, null, array, copies, placements,
                    List.of(), List.of(), controllerWorlds, issues, false);
        }
        GridPos targetMin = new GridPos((int) minX, (int) minY, (int) minZ), targetMax = new GridPos((int) maxX, (int) maxY, (int) maxZ);
        LinkedHashMap<GridPos,List<ArrayPlacement>> byWorld = new LinkedHashMap<>();
        for (ArrayPlacement p : placements) byWorld.computeIfAbsent(p.world(), k -> new ArrayList<>()).add(p);
        List<ArrayPlacement> unique = new ArrayList<>(); List<OverlapDecision> overlaps = new ArrayList<>(); boolean valid = true;
        for (Map.Entry<GridPos,List<ArrayPlacement>> e : byWorld.entrySet()) {
            List<ArrayPlacement> group = e.getValue(); ArrayPlacement first = group.get(0);
            if (group.size() == 1) { unique.add(first); continue; }
            BlueprintCell firstCell = transformed.cells().get(first.local()); List<Integer> indices = new ArrayList<>(); boolean mixed = false;
            for (ArrayPlacement p : group) { indices.add(p.copyIndex()); if (!sameExpected(firstCell, transformed.cells().get(p.local()))) mixed = true; }
            if (!mixed) {
                unique.add(first);
                overlaps.add(new OverlapDecision(e.getKey(), indices, true, true, first.copyIndex(), null, Severity.INFO, "same expected state shared by copies"));
            } else if (array.allowOverlap()) {
                ArrayPlacement last = group.get(group.size() - 1); unique.add(last);
                issues.add(BlueprintIssues.warning("RTS-BLD-005", e.getKey(), "different expected states; overlap allowed, later copy wins"));
                overlaps.add(new OverlapDecision(e.getKey(), indices, false, true, last.copyIndex(), "RTS-BLD-005", Severity.WARNING, "different expected states; highest copy overrides"));
            } else {
                valid = false; issues.add(BlueprintIssues.blocker("RTS-BLD-005", e.getKey(), "different expected states overlap"));
                overlaps.add(new OverlapDecision(e.getKey(), indices, false, false, first.copyIndex(), "RTS-BLD-005", Severity.BLOCKER, "different expected states conflict"));
            }
        }
        if (!valid) unique = List.of();
        return new ArrayLayout(transformed, anchorCell, pos.origin(), targetMin, targetMax, array, copies, placements,
                unique, overlaps, controllerWorlds, issues, valid);
    }
    private static ArrayLayout invalid(TransformedBlueprint t, GridPos anchorCell, ArraySpec array, int copies, List<BlueprintIssue> issues) {
        return new ArrayLayout(t, anchorCell, null, null, null, array, copies, List.of(), List.of(), List.of(), List.of(), issues, false);
    }
}
