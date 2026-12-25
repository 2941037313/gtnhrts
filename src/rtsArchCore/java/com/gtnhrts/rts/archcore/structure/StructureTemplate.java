package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/**
 * Built-in template in anchor coordinates. For fixed templates {@link #toSpec()} performs the single
 * template->0-based translation; P085/P089 must consume only that result. Tinkers variable rules are
 * represented by a marker template with no fixed spec/pose.
 */
public record StructureTemplate(String templateId, StructureFamily family, String displayName,
        StructureSpec spec, StructurePose pose) {
    public static final Set<String> KNOWN_REQUIRED_MODS = Set.of("gregtech", "railcraft", "tconstruct");
    public static final Comparator<GridPos> GRID_ORDER = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
    public StructureTemplate {
        if (templateId == null || templateId.isBlank()) throw new IllegalArgumentException("templateId required");
        if (family == null) throw new IllegalArgumentException("family required");
        if (displayName == null || displayName.isBlank()) throw new IllegalArgumentException("displayName required");
        if ((spec == null) != (pose == null)) throw new IllegalArgumentException("spec and pose must both be present or both absent");
        if (spec == null && family != StructureFamily.TINKERS)
            throw new IllegalArgumentException("only Tinkers variable template may have no fixed spec/pose");
    }
    public static StructureTemplate fixed(String templateId, StructureFamily family, String displayName,
            StructureSpec spec, StructurePose pose) {
        Objects.requireNonNull(spec, "spec"); Objects.requireNonNull(pose, "pose");
        return new StructureTemplate(templateId, family, displayName, spec, pose);
    }
    public static StructureTemplate variable(String templateId, StructureFamily family, String displayName) {
        return new StructureTemplate(templateId, family, displayName, null, null);
    }
    public boolean variable() { return spec == null; }

    public StructureValidation validate() { return validate(KNOWN_REQUIRED_MODS); }
    public StructureValidation validate(Set<String> supportedMods) {
        Objects.requireNonNull(supportedMods, "supportedMods");
        if (family != StructureFamily.GT && family != StructureFamily.RAILCRAFT && family != StructureFamily.TINKERS)
            return StructureValidation.invalid(StructureCodes.FAMILY_UNSUPPORTED, "unsupported family");
        if (variable()) return family == StructureFamily.TINKERS ? StructureValidation.ok()
                : StructureValidation.invalid(StructureCodes.FAMILY_UNSUPPORTED, "variable template must be TINKERS");
        if (family == StructureFamily.TINKERS)
            return StructureValidation.invalid(StructureCodes.FAMILY_UNSUPPORTED, "Tinkers rules are variable, not fixed");
        if (spec.size().x() <= 0 || spec.size().y() <= 0 || spec.size().z() <= 0)
            return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "size must be positive");
        if (spec.parts().isEmpty()) return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "parts required");
        int controllers = 0;
        GridPos controllerPos = null;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        TreeMap<GridPos, StructurePart> sortedParts = new TreeMap<>(GRID_ORDER);
        sortedParts.putAll(spec.parts());
        for (Map.Entry<GridPos, StructurePart> e : sortedParts.entrySet()) {
            GridPos p = e.getKey(); StructurePart part = e.getValue();
            if (p == null || part == null) return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "null part");
            if (part.acceptedBlockIds().isEmpty())
                return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "required part has empty acceptedBlockIds");
            if (part.role() == StructureRole.OPTIONAL && part.required())
                return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "OPTIONAL role cannot be required");
            if (part.role() == StructureRole.CONTROLLER) {
                controllers++; controllerPos = p;
                if (!part.required()) return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "CONTROLLER must be required");
            }
            minX = Math.min(minX, p.x()); minY = Math.min(minY, p.y()); minZ = Math.min(minZ, p.z());
            maxX = Math.max(maxX, p.x()); maxY = Math.max(maxY, p.y()); maxZ = Math.max(maxZ, p.z());
        }
        if (controllers != 1) return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "exactly one CONTROLLER required");
        if (spec.controllerCell().isEmpty() || !spec.controllerCell().get().equals(controllerPos))
            return StructureValidation.invalid(StructureCodes.TEMPLATE_INVALID, "controllerCell must match the sole CONTROLLER");
        GridPos boundsMin = new GridPos(minX, minY, minZ);
        GridPos boundsSize = new GridPos(maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1);
        if (!boundsMin.equals(pose.boundsMin()) || !boundsSize.equals(pose.boundsSize()) || !pose.boundsSize().equals(spec.size()))
            return StructureValidation.invalid(StructureCodes.POSE_INVALID, "pose bounds/size do not match parts");
        if (!pose.controllerCell().equals(controllerPos) || !pose.pivot().local().equals(controllerPos)
                || !spec.pivot().local().equals(controllerPos))
            return StructureValidation.invalid(StructureCodes.POSE_INVALID, "pose/pivot must equal controller");
        StructureValidation poseCheck = pose.validateBounds();
        if (!poseCheck.valid()) return poseCheck;
        if (pose.mirrorAllowed() != spec.mirrorAllowed()) return StructureValidation.invalid(StructureCodes.POSE_INVALID, "mirror policy mismatch");
        for (String mod : spec.requiredMods())
            if (!supportedMods.contains(mod)) return StructureValidation.invalid(StructureCodes.FAMILY_UNSUPPORTED, "unsupported required mod: " + mod);
        return StructureValidation.ok();
    }
    /** Single template->0-based translation; pure and deterministic. */
    public StructureSpec toSpec() {
        if (variable()) throw new IllegalStateException("variable Tinkers rules have no fixed StructureSpec");
        GridPos b = pose.boundsMin();
        TreeMap<GridPos, StructurePart> shifted = new TreeMap<>(GRID_ORDER);
        for (Map.Entry<GridPos, StructurePart> e : spec.parts().entrySet()) {
            GridPos p = e.getKey(); StructurePart part = e.getValue();
            shifted.put(new GridPos(p.x() - b.x(), p.y() - b.y(), p.z() - b.z()), part);
        }
        GridPos controller = spec.controllerCell().orElseThrow();
        GridPos localController = new GridPos(controller.x() - b.x(), controller.y() - b.y(), controller.z() - b.z());
        LinkedHashMap<GridPos, StructurePart> ordered = new LinkedHashMap<>(shifted);
        return new StructureSpec(spec.structureId(), spec.displayName(), pose.boundsSize(),
                Collections.unmodifiableMap(ordered), Optional.of(localController), new Pivot(localController),
                pose.mirrorAllowed(), spec.requiredMods());
    }
}
