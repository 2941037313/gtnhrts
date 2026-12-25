package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintRoles;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/** Blueprint-level T=R o F transform; mirror policy, cancellable checkpoints, no partial result. */
public final class BlueprintTransformer {
    private BlueprintTransformer() { }
    public static TransformedBlueprint transform(Blueprint blueprint, Transform transform) { return transform(blueprint, transform, TransformOptions.defaults(), CancelToken.none()); }
    public static TransformedBlueprint transform(Blueprint blueprint, Transform transform, TransformOptions options) { return transform(blueprint, transform, options, CancelToken.none()); }
    public static TransformedBlueprint transform(Blueprint blueprint, Transform transform, TransformOptions options, CancelToken cancel) {
        Objects.requireNonNull(blueprint, "blueprint"); Objects.requireNonNull(options, "options");
        CancelToken token = cancel == null ? CancelToken.none() : cancel; checkpoint(token);
        List<BlueprintIssue> issues = new ArrayList<>(); String bad = TransformMath.validate(transform);
        if (bad != null) { issues.add(BlueprintIssues.blocker(bad, null, "invalid transform")); return invalid(blueprint, transform, blueprint.size(), blueprint.anchor(), issues); }
        if (transform.mirrorMask() != 0 && BlueprintRoles.isMultiblock(blueprint) && !options.mirrorAllowed()) {
            issues.add(BlueprintIssues.blocker("RTS-BLD-003", null, "mirror forbidden for multiblock by default")); return invalid(blueprint, transform, blueprint.size(), blueprint.anchor(), issues);
        }
        GridPos srcSize = blueprint.size();
        if (srcSize.x() <= 0 || srcSize.y() <= 0 || srcSize.z() <= 0) { issues.add(BlueprintIssues.blocker("RTS-BLD-006", null, "size must be positive")); return invalid(blueprint, transform, srcSize, blueprint.anchor(), issues); }
        long[] te = TransformMath.applyLong(transform, srcSize.x()-1L, srcSize.y()-1L, srcSize.z()-1L);
        long sx = Math.abs(te[0]) + 1L, sy = Math.abs(te[1]) + 1L, sz = Math.abs(te[2]) + 1L;
        if (sx > Integer.MAX_VALUE || sy > Integer.MAX_VALUE || sz > Integer.MAX_VALUE) { issues.add(BlueprintIssues.blocker("RTS-BLD-001", null, "transformed size overflow")); return invalid(blueprint, transform, srcSize, blueprint.anchor(), issues); }
        GridPos outSize = new GridPos((int) sx, (int) sy, (int) sz);
        BlueprintAnchor outAnchor; try {
            GridPos sp = blueprint.anchor().pivot().local(); long[] tp = TransformMath.applyLong(transform, sp.x(), sp.y(), sp.z());
            GridPos np = toGrid(tp); Optional<GridPos> nc = Optional.empty();
            if (blueprint.anchor().controllerCell().isPresent()) { GridPos c = blueprint.anchor().controllerCell().get(); nc = Optional.of(toGrid(TransformMath.applyLong(transform, c.x(), c.y(), c.z()))); }
            outAnchor = new BlueprintAnchor(new Pivot(np), nc);
        } catch (ArithmeticException overflow) {
            issues.add(BlueprintIssues.blocker("RTS-BLD-001", null, "transformed anchor overflow")); return invalid(blueprint, transform, outSize, blueprint.anchor(), issues);
        }
        List<BlueprintCell> source = new ArrayList<>(blueprint.cells().values());
        source.sort(Comparator.comparingInt((BlueprintCell c) -> c.local().x()).thenComparingInt(c -> c.local().y()).thenComparingInt(c -> c.local().z()));
        Map<GridPos,BlueprintCell> out = new LinkedHashMap<>(); Map<GridPos,GridPos> locals = new LinkedHashMap<>();
        for (BlueprintCell cell : source) {
            checkpoint(token); StateTransform.Result state = StateTransform.transform(cell, transform);
            if (!state.valid()) { issues.addAll(state.issues()); continue; }
            GridPos nl; try { nl = toGrid(TransformMath.applyLong(transform, cell.local().x(), cell.local().y(), cell.local().z())); }
            catch (ArithmeticException overflow) { issues.add(BlueprintIssues.blocker("RTS-BLD-001", cell.local(), "transformed local overflow")); continue; }
            BlueprintCell tr = state.cell();
            out.put(nl, new BlueprintCell(nl, tr.blockId(), tr.meta(), tr.props(), tr.config(), tr.beFields(), tr.roles()));
            locals.put(nl, cell.local());
        }
        if (issues.stream().anyMatch(BlueprintIssues::isBlocking)) return invalid(blueprint, transform, outSize, outAnchor, issues);
        return new TransformedBlueprint(blueprint, transform, outSize, out, locals, outAnchor, true, issues);
    }
    private static void checkpoint(CancelToken token) { if (token.isCancelled()) throw new CancellationException("blueprint transform cancelled"); }
    private static GridPos toGrid(long[] v) { for (long x : v) if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE) throw new ArithmeticException("transformed coordinate exceeds int"); return new GridPos((int)v[0],(int)v[1],(int)v[2]); }
    private static TransformedBlueprint invalid(Blueprint source, Transform transform, GridPos size, BlueprintAnchor anchor, List<BlueprintIssue> issues) {
        return new TransformedBlueprint(source, transform, size, Map.of(), Map.of(), anchor, false, issues);
    }
}
