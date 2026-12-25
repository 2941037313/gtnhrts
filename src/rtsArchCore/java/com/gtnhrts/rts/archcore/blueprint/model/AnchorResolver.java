package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Blueprint-local anchor defaults and legality only; world formula C=W-T(P) belongs to P080. */
public final class AnchorResolver {
    public record DefaultResult(BlueprintAnchor anchor, List<BlueprintIssue> issues) {
        public DefaultResult { issues = List.copyOf(issues); }
        public boolean valid() { return issues.stream().noneMatch(BlueprintIssues::isBlocking); }
    }
    private AnchorResolver() { }
    public static boolean inBounds(GridPos size, GridPos p) {
        return size != null && p != null && size.x() > 0 && size.y() > 0 && size.z() > 0
                && p.x() >= 0 && p.y() >= 0 && p.z() >= 0 && p.x() < size.x() && p.y() < size.y() && p.z() < size.z();
    }
    public static DefaultResult defaultAnchor(GridPos size, PivotRule rule, Optional<GridPos> controllerCell) {
        Objects.requireNonNull(size, "size"); Objects.requireNonNull(rule, "rule");
        List<BlueprintIssue> issues = new ArrayList<>();
        if (size.x() <= 0 || size.y() <= 0 || size.z() <= 0) issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size must be positive"));
        if (rule == PivotRule.ORIGIN) return new DefaultResult(new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty()), issues);
        if (controllerCell == null || controllerCell.isEmpty()) {
            issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "CONTROLLER default requires controllerCell"));
            return new DefaultResult(new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty()), issues);
        }
        GridPos c = controllerCell.get();
        if (!inBounds(size, c)) issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, c, "controllerCell out of bounds"));
        return new DefaultResult(new BlueprintAnchor(new Pivot(c), Optional.of(c)), issues);
    }
    public static List<BlueprintIssue> validate(GridPos size, BlueprintAnchor anchor, Collection<BlueprintCell> cells) {
        Objects.requireNonNull(anchor, "anchor");
        List<BlueprintIssue> issues = new ArrayList<>();
        if (size == null || size.x() <= 0 || size.y() <= 0 || size.z() <= 0) {
            issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size must be positive"));
            return List.copyOf(issues);
        }
        GridPos pivot = anchor.pivot().local();
        if (!inBounds(size, pivot)) issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, pivot, "pivot out of bounds"));
        Optional<GridPos> controller = anchor.controllerCell();
        if (controller.isPresent() && !inBounds(size, controller.get())) issues.add(BlueprintIssues.blocker(BlueprintIssues.ANCHOR_OUT_OF_BOUNDS, controller.get(), "controllerCell out of bounds"));
        long controllers = 0; boolean atController = false;
        if (cells != null) for (BlueprintCell cell : cells) {
            if (cell == null) continue; boolean is = BlueprintRoles.normalize(cell.roles()).contains(StructureRole.CONTROLLER);
            if (is) { controllers++; if (controller.isPresent() && controller.get().equals(cell.local())) atController = true; }
        }
        if (controller.isPresent()) {
            if (controllers != 1 || !atController) issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, controller.get(), "controllerCell must match the unique CONTROLLER role cell"));
        } else if (controllers > 0) issues.add(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, pivot, "CONTROLLER role requires controllerCell"));
        return List.copyOf(issues);
    }
    public static List<BlueprintIssue> validate(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint");
        return validate(blueprint.size(), blueprint.anchor(), blueprint.cells().values());
    }
}
