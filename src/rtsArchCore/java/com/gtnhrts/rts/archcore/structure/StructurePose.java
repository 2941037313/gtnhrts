package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.*;
import java.util.*;

/** Frozen orientation policy and bounds for a fixed template; only four Y-axis yaws are allowed, mirror is forbidden. */
public record StructurePose(GridPos controllerCell, Pivot pivot, GridPos boundsMin, GridPos boundsSize,
        Face canonicalForward, Face canonicalUp, boolean allowedYawOnly, boolean mirrorAllowed) {
    public StructurePose {
        Objects.requireNonNull(controllerCell, "controllerCell");
        Objects.requireNonNull(pivot, "pivot");
        Objects.requireNonNull(boundsMin, "boundsMin");
        Objects.requireNonNull(boundsSize, "boundsSize");
        Objects.requireNonNull(canonicalForward, "canonicalForward");
        Objects.requireNonNull(canonicalUp, "canonicalUp");
        if (boundsSize.x() <= 0 || boundsSize.y() <= 0 || boundsSize.z() <= 0)
            throw new IllegalArgumentException("boundsSize must be positive");
        if (allowedYawOnly && !isHorizontal(canonicalForward))
            throw new IllegalArgumentException("canonicalForward must be horizontal");
        if (allowedYawOnly && canonicalUp != Face.UP)
            throw new IllegalArgumentException("canonicalUp must be UP for yaw-only poses");
    }
    public static boolean isHorizontal(Face face) {
        return face == Face.NORTH || face == Face.SOUTH || face == Face.EAST || face == Face.WEST;
    }
    public Transform canonicalTransform() { return new Transform(canonicalForward, canonicalUp, 0); }
    public boolean inBounds(GridPos p) {
        Objects.requireNonNull(p, "p");
        return p.x() >= boundsMin.x() && p.x() < boundsMin.x() + boundsSize.x()
                && p.y() >= boundsMin.y() && p.y() < boundsMin.y() + boundsSize.y()
                && p.z() >= boundsMin.z() && p.z() < boundsMin.z() + boundsSize.z();
    }
    /** Validates the frozen orientation policy: yaw-only around UP, no pitch/roll, mirror forbidden when configured. */
    public StructureValidation validateTransform(Transform transform) {
        if (transform == null) return StructureValidation.invalid(StructureCodes.TRANSFORM_UNSUPPORTED, "transform missing");
        if (transform.mirrorMask() != 0) {
            if (!mirrorAllowed) return StructureValidation.invalid(StructureCodes.MIRROR_FORBIDDEN, "mirror is forbidden for this family");
            return StructureValidation.invalid(StructureCodes.MIRROR_FORBIDDEN, "templates only allow non-mirrored yaw poses");
        }
        if (transform.up() != canonicalUp) return StructureValidation.invalid(StructureCodes.TRANSFORM_UNSUPPORTED, "pitch/roll is unsupported");
        if (!isHorizontal(transform.forward())) return StructureValidation.invalid(StructureCodes.TRANSFORM_UNSUPPORTED, "forward must be a horizontal yaw");
        return StructureValidation.ok();
    }
    public StructureValidation validateBounds() {
        if (boundsSize.x() <= 0 || boundsSize.y() <= 0 || boundsSize.z() <= 0)
            return StructureValidation.invalid(StructureCodes.POSE_INVALID, "non-positive pose bounds");
        if (!inBounds(controllerCell)) return StructureValidation.invalid(StructureCodes.POSE_INVALID, "controller outside pose bounds");
        if (!pivot.local().equals(controllerCell)) return StructureValidation.invalid(StructureCodes.POSE_INVALID, "pivot must equal controller");
        if (allowedYawOnly && (!isHorizontal(canonicalForward) || canonicalUp != Face.UP))
            return StructureValidation.invalid(StructureCodes.POSE_INVALID, "pose orientation policy invalid");
        return StructureValidation.ok();
    }
}
