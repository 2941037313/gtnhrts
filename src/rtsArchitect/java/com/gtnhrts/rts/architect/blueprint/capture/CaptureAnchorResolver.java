package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.archcore.blueprint.model.AnchorResolver;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintCaptureSpec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintRoles;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the blueprint-local anchor from real structural role observations. A unique CONTROLLER
 * cell yields pivot=controllerCell=that cell; when no structural/controller role is expected the
 * P079 default P=local origin (world A) is used. A required controller that is unreadable,
 * ambiguous or absent from the selection fails with RTS-BLD-014 (never guessed); an out-of-bounds
 * controller/pivot fails with RTS-BLD-001. Roles are never inferred from a click or display name.
 */
public final class CaptureAnchorResolver {

    public record RoleProbe(boolean readable, Set<StructureRole> roles) {

        public RoleProbe {
            Objects.requireNonNull(roles, "roles");
            EnumSet<StructureRole> copy = EnumSet.noneOf(StructureRole.class);
            for (StructureRole role : roles) {
                copy.add(Objects.requireNonNull(role, "role"));
            }
            List<StructureRole> normalized = BlueprintRoles.normalize(copy);
            if (!BlueprintRoles.isValid(normalized)) {
                throw new IllegalArgumentException("invalid role combination (ANY/OPTIONAL must be exclusive)");
            }
            if (!readable && !copy.isEmpty()) {
                throw new IllegalArgumentException("unreadable role probe cannot carry roles");
            }
            roles = Collections.unmodifiableSet(new LinkedHashSet<>(normalized));
        }

        public static RoleProbe none() {
            return new RoleProbe(true, Set.of());
        }

        public static RoleProbe unreadable() {
            return new RoleProbe(false, Set.of());
        }

        public static RoleProbe of(StructureRole... roles) {
            Objects.requireNonNull(roles, "roles");
            Set<StructureRole> set = EnumSet.noneOf(StructureRole.class);
            for (StructureRole role : roles) {
                set.add(Objects.requireNonNull(role, "role"));
            }
            return new RoleProbe(true, set);
        }

        public boolean isController() {
            return readable && roles.contains(StructureRole.CONTROLLER);
        }

        public boolean hasStructuralRole() {
            return readable && (roles.contains(StructureRole.CONTROLLER) || roles.contains(StructureRole.CASING)
                    || roles.contains(StructureRole.HATCH) || roles.contains(StructureRole.COIL));
        }
    }

    public record Outcome(Optional<BlueprintAnchor> anchor, boolean multiblock, String failureCode) {

        public Outcome {
            Objects.requireNonNull(anchor, "anchor");
            Objects.requireNonNull(failureCode, "failureCode");
            if (failureCode.isEmpty() && anchor.isEmpty()) {
                throw new IllegalArgumentException("successful anchor resolution requires an anchor");
            }
            if (!failureCode.isEmpty() && anchor.isPresent()) {
                throw new IllegalArgumentException("failed anchor resolution must not carry an anchor");
            }
        }

        public boolean success() {
            return failureCode.isEmpty();
        }
    }

    private CaptureAnchorResolver() {
    }

    public static Outcome resolve(GridPos size, Map<GridPos, RoleProbe> roleProbes,
            boolean catalogRequiresStructure, BlueprintCaptureSpec spec, CaptureIssueCollector collector) {
        Objects.requireNonNull(size, "size");
        Objects.requireNonNull(roleProbes, "roleProbes");
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(collector, "collector");
        if (size.x() <= 0 || size.y() <= 0 || size.z() <= 0) {
            collector.blocker(BlueprintIssues.BOUNDS_INVALID, null, "size must be positive");
            return new Outcome(Optional.empty(), true, BlueprintIssues.BOUNDS_INVALID);
        }
        List<GridPos> controllers = new ArrayList<>();
        boolean anyUnreadable = false;
        boolean anyStructural = false;
        for (Map.Entry<GridPos, RoleProbe> entry : roleProbes.entrySet()) {
            GridPos local = entry.getKey();
            RoleProbe probe = entry.getValue() == null ? RoleProbe.none() : entry.getValue();
            if (!probe.readable()) {
                anyUnreadable = true;
                continue;
            }
            if (probe.isController()) {
                controllers.add(local);
            }
            if (probe.hasStructuralRole()) {
                anyStructural = true;
            }
        }
        controllers.sort(CaptureAnchorResolver::comparePos);
        boolean multiblock = catalogRequiresStructure || anyStructural || !controllers.isEmpty();
        if (anyUnreadable && multiblock) {
            for (Map.Entry<GridPos, RoleProbe> entry : roleProbes.entrySet()) {
                RoleProbe probe = entry.getValue();
                if (probe != null && !probe.readable()) {
                    collector.warning(CaptureIssueCollector.CODE_UNREADABLE, entry.getKey(), "role unreadable");
                }
            }
            collector.warning(CaptureIssueCollector.CODE_UNREADABLE, null, "controller unreadable");
            return new Outcome(Optional.empty(), true, CaptureIssueCollector.CODE_UNREADABLE);
        }
        if (controllers.size() > 1) {
            collector.warning(CaptureIssueCollector.CODE_UNREADABLE, null, "controller ambiguous");
            return new Outcome(Optional.empty(), true, CaptureIssueCollector.CODE_UNREADABLE);
        }
        AnchorResolver.DefaultResult result;
        if (controllers.size() == 1) {
            GridPos controller = controllers.get(0);
            if (!AnchorResolver.inBounds(size, controller)) {
                collector.blocker(CaptureIssueCollector.CODE_ANCHOR, controller, "controller out of bounds");
                return new Outcome(Optional.empty(), true, CaptureIssueCollector.CODE_ANCHOR);
            }
            result = AnchorResolver.defaultAnchor(size, com.gtnhrts.rts.archcore.blueprint.model.PivotRule.CONTROLLER,
                    Optional.of(controller));
        } else if (multiblock) {
            collector.warning(CaptureIssueCollector.CODE_UNREADABLE, null, "controller unavailable in selection");
            return new Outcome(Optional.empty(), true, CaptureIssueCollector.CODE_UNREADABLE);
        } else {
            result = AnchorResolver.defaultAnchor(size, spec.ruleFor(false), Optional.empty());
        }
        List<BlueprintIssue> blocking = BlueprintIssues.onlyBlocking(result.issues());
        if (!blocking.isEmpty()) {
            String code = blocking.get(0).code();
            for (BlueprintIssue issue : result.issues()) {
                collector.addAll(List.of(issue));
            }
            if (!(CaptureIssueCollector.CODE_ANCHOR.equals(code)
                    || CaptureIssueCollector.CODE_BOUNDS.equals(code))) {
                code = CaptureIssueCollector.CODE_BOUNDS;
            }
            return new Outcome(Optional.empty(), multiblock, code);
        }
        return new Outcome(Optional.of(result.anchor()), multiblock, "");
    }

    private static int comparePos(GridPos a, GridPos b) {
        int x = Integer.compare(a.x(), b.x());
        if (x != 0) {
            return x;
        }
        int y = Integer.compare(a.y(), b.y());
        return y != 0 ? y : Integer.compare(a.z(), b.z());
    }
}
