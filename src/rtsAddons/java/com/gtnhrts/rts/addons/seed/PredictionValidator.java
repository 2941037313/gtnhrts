package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure read-only comparison of PREDICTED deposits against MEASURED deposits and complete scan
 * coverage. INFERRED records are intentionally not used: only MEASURED proves a HIT.
 * A MISS additionally needs the whole clipped prediction box covered by the union of complete
 * scans. Everything else remains PENDING. No store call, write, log or evidence mutation occurs.
 */
public final class PredictionValidator {

    /** Immutable report for predictions of the requested model/dimension/kinds in the box. */
    public PredictionValidationReport validate(SurveySnapshot snapshot, SeedPredictionRequest request) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(request, "request");
        if (!snapshot.scope().equals(request.scopeKey()) || snapshot.dimension() != request.dimension()) {
            throw new IllegalArgumentException("snapshot scope/dimension does not match the validation request");
        }
        List<Deposit> measured = new ArrayList<>();
        List<Deposit> predicted = new ArrayList<>();
        for (Deposit deposit : snapshot.deposits()) {
            if (!request.kinds().contains(deposit.kind()) || !deposit.bounds().intersects(request.box())) {
                continue;
            }
            if (deposit.grade() == EvidenceGrade.MEASURED) {
                measured.add(deposit);
            } else if (deposit.grade() == EvidenceGrade.PREDICTED
                    && request.modelId().equals(deposit.modelId())
                    && request.modelVersion().equals(deposit.modelVersion())) {
                predicted.add(deposit);
            }
        }
        measured.sort(Comparator.comparing(Deposit::id));
        predicted.sort(Comparator.comparing(Deposit::id));
        List<ScanScope> completeScanBoxes = new ArrayList<>();
        for (ScanResult scan : snapshot.scans()) {
            if (scan.complete()) {
                completeScanBoxes.add(scan.box());
            }
        }

        List<PredictionValidationReport.PredictionResult> results = new ArrayList<>();
        Set<String> matchedMeasuredIds = new HashSet<>();
        for (Deposit prediction : predicted) {
            ScanScope target = prediction.bounds().intersection(request.box()).orElse(null);
            if (target == null) {
                continue;
            }
            boolean hit = false;
            for (Deposit observation : measured) {
                if (matches(prediction, observation, target)) {
                    hit = true;
                    matchedMeasuredIds.add(observation.id());
                }
            }
            PredictionValidationReport.Outcome outcome;
            if (hit) {
                outcome = PredictionValidationReport.Outcome.HIT;
            } else if (coveredByUnion(target, completeScanBoxes)) {
                outcome = PredictionValidationReport.Outcome.MISS;
            } else {
                outcome = PredictionValidationReport.Outcome.PENDING;
            }
            results.add(new PredictionValidationReport.PredictionResult(prediction.id(), outcome));
        }
        List<String> measuredOnly = new ArrayList<>();
        for (Deposit observation : measured) {
            if (!matchedMeasuredIds.contains(observation.id())) {
                measuredOnly.add(observation.id());
            }
        }
        return new PredictionValidationReport(snapshot.scope(), snapshot.dimension(), request.box(),
                request.modelId(), request.modelVersion(), snapshot.latestObservedAtTick(),
                snapshot.latestWorldRevision(), results, measuredOnly, true, null);
    }

    private static boolean matches(Deposit prediction, Deposit observation, ScanScope clippedTarget) {
        return prediction.kind() == observation.kind()
                && prediction.primaryKey().equals(observation.primaryKey())
                && clippedTarget.intersects(observation.bounds());
    }

    /**
     * Exact test whether the target block box is fully covered by the union of complete scan
     * boxes. Coordinates are treated as inclusive integer cells (half-open continuous ranges);
     * the sweep is polynomial in the number of boxes and never enumerates individual blocks.
     */
    static boolean coveredByUnion(ScanScope target, List<ScanScope> covers) {
        long tx0 = target.minX();
        long tx1 = (long) target.maxX() + 1L;
        long ty0 = target.minY();
        long ty1 = (long) target.maxY() + 1L;
        long tz0 = target.minZ();
        long tz1 = (long) target.maxZ() + 1L;
        List<Box> boxes = new ArrayList<>();
        for (ScanScope cover : covers) {
            if (cover == null) {
                continue;
            }
            long x0 = Math.max(tx0, cover.minX());
            long x1 = Math.min(tx1, (long) cover.maxX() + 1L);
            long y0 = Math.max(ty0, cover.minY());
            long y1 = Math.min(ty1, (long) cover.maxY() + 1L);
            long z0 = Math.max(tz0, cover.minZ());
            long z1 = Math.min(tz1, (long) cover.maxZ() + 1L);
            if (x0 < x1 && y0 < y1 && z0 < z1) {
                boxes.add(new Box(x0, x1, y0, y1, z0, z1));
            }
        }
        if (boxes.isEmpty()) {
            return false;
        }
        TreeSet<Long> xs = new TreeSet<>();
        xs.add(tx0);
        xs.add(tx1);
        for (Box box : boxes) {
            xs.add(box.x0);
            xs.add(box.x1);
        }
        List<Long> xLines = new ArrayList<>(xs);
        for (int index = 0; index + 1 < xLines.size(); index++) {
            long xa = xLines.get(index);
            long xb = xLines.get(index + 1);
            List<Box> slab = new ArrayList<>();
            for (Box box : boxes) {
                if (box.x0 <= xa && box.x1 >= xb) {
                    slab.add(box);
                }
            }
            if (slab.isEmpty() || !coversYz(ty0, ty1, tz0, tz1, slab)) {
                return false;
            }
        }
        return true;
    }

    private static boolean coversYz(long ty0, long ty1, long tz0, long tz1, List<Box> boxes) {
        TreeSet<Long> ys = new TreeSet<>();
        ys.add(ty0);
        ys.add(ty1);
        for (Box box : boxes) {
            ys.add(box.y0);
            ys.add(box.y1);
        }
        List<Long> yLines = new ArrayList<>(ys);
        for (int index = 0; index + 1 < yLines.size(); index++) {
            long ya = yLines.get(index);
            long yb = yLines.get(index + 1);
            List<long[]> intervals = new ArrayList<>();
            for (Box box : boxes) {
                if (box.y0 <= ya && box.y1 >= yb) {
                    long start = Math.max(tz0, box.z0);
                    long end = Math.min(tz1, box.z1);
                    if (start < end) {
                        intervals.add(new long[] {start, end});
                    }
                }
            }
            if (intervals.isEmpty()) {
                return false;
            }
            intervals.sort(Comparator.comparingLong(interval -> interval[0]));
            long cursor = tz0;
            for (long[] interval : intervals) {
                if (interval[0] > cursor) {
                    return false;
                }
                cursor = Math.max(cursor, interval[1]);
                if (cursor >= tz1) {
                    break;
                }
            }
            if (cursor < tz1) {
                return false;
            }
        }
        return true;
    }

    private record Box(long x0, long x1, long y0, long y1, long z0, long z1) {
    }
}
