package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.build.ProjectionStatus;
import java.util.*;

/** Stable projection counts; total is the sum of the six status counts. */
public record ProjectionSummary(int total, int placeable, int alreadyMatched, int missingMaterial,
        int blocked, int configMismatch, int outOfRange, boolean stale, boolean materialKnown) {
    public ProjectionSummary {
        int[] counts = {placeable, alreadyMatched, missingMaterial, blocked, configMismatch, outOfRange};
        long sum = 0;
        for (int count : counts) {
            if (count < 0) throw new IllegalArgumentException("negative summary count");
            sum += count;
        }
        if (total < 0 || total != sum) throw new IllegalArgumentException("summary total must equal status counts");
    }
    public static ProjectionSummary of(Collection<ProjectionCell> cells, boolean stale, boolean materialKnown) {
        int placeable = 0, matched = 0, material = 0, blocked = 0, config = 0, range = 0;
        for (ProjectionCell cell : cells) {
            switch (cell.status()) {
                case PLACEABLE -> placeable++;
                case ALREADY_MATCHED -> matched++;
                case MISSING_MATERIAL -> material++;
                case BLOCKED -> blocked++;
                case CONFIG_MISMATCH -> config++;
                case OUT_OF_RANGE -> range++;
            }
        }
        return new ProjectionSummary(cells.size(), placeable, matched, material, blocked, config, range, stale, materialKnown);
    }
    public int count(ProjectionStatus status) {
        return switch (Objects.requireNonNull(status, "status")) {
            case PLACEABLE -> placeable;
            case ALREADY_MATCHED -> alreadyMatched;
            case MISSING_MATERIAL -> missingMaterial;
            case BLOCKED -> blocked;
            case CONFIG_MISMATCH -> configMismatch;
            case OUT_OF_RANGE -> outOfRange;
        };
    }
}
