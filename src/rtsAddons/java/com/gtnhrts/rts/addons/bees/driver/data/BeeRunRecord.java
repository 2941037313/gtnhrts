package com.gtnhrts.rts.addons.bees.driver.data;

import com.gtnhrts.rts.addons.bees.driver.BeeDriverDiagnostics;
import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskKinds;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Versioned informational run/check summary; never an executable world intent or reservation. */
public record BeeRunRecord(int schemaVersion, String runKey, BeeTaskKinds.Mode mode, int rounds, int replans,
        int collected, String phase, String lastCode, long updatedAtTick, List<Check> checks) {
    public static final int CURRENT_SCHEMA = 1;
    private static final Pattern RUN_KEY = Pattern.compile("[A-Za-z0-9_.:-]{1,128}");
    private static final Pattern HIVE_ID = Pattern.compile("[A-Za-z0-9_.-]{1,32}");
    private static final Pattern PHASE = Pattern.compile("[A-Za-z0-9_.:-]{1,32}");

    public record Check(String hiveId, int dimension, int x, int y, int z, boolean loaded, BeeHiveKind kind,
            BeeHiveState state, BeeHiveInspector.Conclusion conclusion, List<BeeHiveInspector.Issue> issues,
            int units, int observedProducts, long observedAtTick) implements Comparable<Check> {
        public Check {
            Objects.requireNonNull(hiveId, "hiveId");
            if (!HIVE_ID.matcher(hiveId).matches() || dimension < 0 || y < 0 || y > 4095
                    || units < 0 || observedProducts < 0 || observedAtTick < 0)
                throw new IllegalArgumentException("invalid check summary");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(conclusion, "conclusion");
            EnumSet<BeeHiveInspector.Issue> set = EnumSet.noneOf(BeeHiveInspector.Issue.class);
            set.addAll(Objects.requireNonNull(issues, "issues"));
            issues = List.copyOf(set);
        }

        public static Check from(BeeHiveInspector.HiveInspection inspection) {
            Objects.requireNonNull(inspection, "inspection");
            return new Check(inspection.hiveId(), inspection.dim(), inspection.pos().pos().x(),
                    inspection.pos().pos().y(), inspection.pos().pos().z(), inspection.loaded(), inspection.kind(),
                    inspection.state(), inspection.conclusion(), new ArrayList<>(inspection.issues()),
                    inspection.unitTotal(), inspection.products().size(), inspection.observedAtTick());
        }

        @Override public int compareTo(Check other) {
            int cmp = Integer.compare(dimension, other.dimension);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(x, other.x);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(y, other.y);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(z, other.z);
            return cmp != 0 ? cmp : hiveId.compareTo(other.hiveId);
        }
    }

    public BeeRunRecord {
        if (schemaVersion != CURRENT_SCHEMA) throw new IllegalArgumentException("unsupported run record schema");
        Objects.requireNonNull(runKey, "runKey");
        if (!RUN_KEY.matcher(runKey).matches()) throw new IllegalArgumentException("invalid runKey");
        Objects.requireNonNull(mode, "mode");
        if (rounds < 0 || replans < 0 || collected < 0 || updatedAtTick < 0)
            throw new IllegalArgumentException("negative run counter");
        Objects.requireNonNull(phase, "phase");
        if (!PHASE.matcher(phase).matches()) throw new IllegalArgumentException("invalid phase token");
        lastCode = lastCode == null ? "" : lastCode;
        if (!lastCode.isEmpty() && !BeeDriverDiagnostics.isKnown(lastCode))
            throw new IllegalArgumentException("unknown diagnostic code");
        List<Check> copy = new ArrayList<>(Objects.requireNonNull(checks, "checks"));
        for (Check check : copy) Objects.requireNonNull(check, "check");
        Collections.sort(copy);
        if (copy.size() > 32) throw new IllegalArgumentException("too many checks");
        checks = List.copyOf(copy);
    }
}
