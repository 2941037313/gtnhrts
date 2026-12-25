package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/** Pure template-cell matcher: required/optional roles, missing/mismatch/unknown and orientation. */
public final class StructureMatcher {
    public record Match(int matched, int optionalMissing, int missing, int mismatched, int unknown,
            List<FormationIssue> issues) {
        public Match {
            issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
            if (matched < 0 || optionalMissing < 0 || missing < 0 || mismatched < 0 || unknown < 0)
                throw new IllegalArgumentException("negative match count");
        }
    }
    private StructureMatcher() { }
    public static Match match(StructureSpec spec, FormationEvidence evidence) {
        Objects.requireNonNull(spec, "spec"); Objects.requireNonNull(evidence, "evidence");
        int matched = 0, optionalMissing = 0, missing = 0, mismatched = 0, unknown = 0;
        List<FormationIssue> issues = new ArrayList<>();
        if (!evidence.chunksLoaded()) {
            int total = spec.parts().size();
            return new Match(0, 0, 0, 0, total, List.of(new FormationIssue(StructureCodes.UNLOADED,
                    evidence.controllerWorld(), "chunks_not_loaded")));
        }
        GridPos expectedController = spec.controllerCell().orElse(null);
        for (Map.Entry<GridPos, StructurePart> entry : sortedParts(spec).entrySet()) {
            GridPos local = entry.getKey();
            StructurePart part = entry.getValue();
            FormationEvidence.ObservedCell observed = evidence.cells().get(local);
            GridPos worldPos = observed == null ? deriveWorld(local, expectedController, evidence.controllerWorld()) : observed.worldPos();
            if (observed == null) {
                unknown++;
                issues.add(new FormationIssue(StructureCodes.UNLOADED, worldPos, "cell_not_observed:" + coords(local)));
                continue;
            }
            switch (observed.observation()) {
                case MATCH -> matched++;
                case UNKNOWN -> {
                    unknown++;
                    issues.add(new FormationIssue(StructureCodes.UNLOADED, worldPos, "cell_unknown:" + coords(local)));
                }
                case MISMATCH -> {
                    mismatched++;
                    issues.add(new FormationIssue(StructureCodes.MISMATCH, worldPos,
                            (part.required() ? "required_mismatch:" : "optional_mismatch:") + coords(local)));
                }
                case MISSING -> {
                    if (part.required()) {
                        missing++;
                        issues.add(new FormationIssue(StructureCodes.MISSING, worldPos, "required_missing:" + coords(local)));
                    } else optionalMissing++;
                }
            }
        }
        if (!evidence.orientationValid()) {
            mismatched++;
            issues.add(new FormationIssue(StructureCodes.MISMATCH, evidence.controllerWorld(), "orientation_mismatch"));
        }
        issues.sort(Comparator.comparing((FormationIssue i) -> i.code())
                .thenComparingInt(i -> i.worldPos().x()).thenComparingInt(i -> i.worldPos().y()).thenComparingInt(i -> i.worldPos().z())
                .thenComparing(FormationIssue::detail));
        return new Match(matched, optionalMissing, missing, mismatched, unknown, issues);
    }
    public static TreeMap<GridPos, StructurePart> sortedParts(StructureSpec spec) {
        TreeMap<GridPos, StructurePart> sorted = new TreeMap<>(Comparator.comparingInt(GridPos::x)
                .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z));
        sorted.putAll(spec.parts());
        return sorted;
    }
    private static GridPos deriveWorld(GridPos local, GridPos controllerLocal, GridPos controllerWorld) {
        if (controllerLocal == null) return controllerWorld;
        return new GridPos(controllerWorld.x() + local.x() - controllerLocal.x(),
                controllerWorld.y() + local.y() - controllerLocal.y(),
                controllerWorld.z() + local.z() - controllerLocal.z());
    }
    private static String coords(GridPos p) { return p.x() + "," + p.y() + "," + p.z(); }
}
