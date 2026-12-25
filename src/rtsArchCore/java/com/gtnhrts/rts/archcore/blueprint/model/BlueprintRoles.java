package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

/** Canonical structure roles: empty→ANY, dedupe and enum declaration order; ANY/OPTIONAL are exclusive. */
public final class BlueprintRoles {
    private BlueprintRoles() { }
    public static List<StructureRole> normalize(Collection<StructureRole> roles) {
        if (roles == null || roles.isEmpty()) return List.of(StructureRole.ANY);
        EnumSet<StructureRole> set = EnumSet.noneOf(StructureRole.class);
        for (StructureRole r : roles) if (r != null) set.add(r);
        if (set.isEmpty()) return List.of(StructureRole.ANY);
        List<StructureRole> out = new ArrayList<>();
        for (StructureRole r : StructureRole.values()) if (set.contains(r)) out.add(r);
        return List.copyOf(out);
    }
    public static boolean isValid(Collection<StructureRole> roles) {
        List<StructureRole> n = normalize(roles);
        if (n.size() == 1) return true;
        return !n.contains(StructureRole.ANY) && !n.contains(StructureRole.OPTIONAL);
    }
    public static List<BlueprintIssue> validate(Collection<StructureRole> roles, GridPos local) {
        if (isValid(roles)) return List.of();
        return List.of(BlueprintIssues.blocker(BlueprintIssues.BOUNDS_INVALID, local, "roles ANY/OPTIONAL cannot combine with other roles"));
    }
    public static boolean isMultiblock(Blueprint blueprint) {
        return blueprint != null && isMultiblock(blueprint.anchor(), blueprint.cells().values());
    }
    public static boolean isMultiblock(BlueprintAnchor anchor, Collection<BlueprintCell> cells) {
        if (anchor != null && anchor.controllerCell().isPresent()) return true;
        if (cells != null) for (BlueprintCell c : cells) {
            List<StructureRole> n = normalize(c.roles());
            for (StructureRole r : n) if (r == StructureRole.CONTROLLER || r == StructureRole.CASING || r == StructureRole.HATCH || r == StructureRole.COIL) return true;
        }
        return false;
    }
    public static long controllerCount(Collection<BlueprintCell> cells) {
        long count = 0; if (cells != null) for (BlueprintCell c : cells) if (normalize(c.roles()).contains(StructureRole.CONTROLLER)) count++;
        return count;
    }
}
