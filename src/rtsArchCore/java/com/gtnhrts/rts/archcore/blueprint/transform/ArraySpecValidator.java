package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.ArraySpec;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Array count/zero-axis/copy/placement limit validation; never folds a zero-length axis. */
public final class ArraySpecValidator {
    public record Validation(int copies, List<BlueprintIssue> issues) {
        public Validation { issues = List.copyOf(issues); }
        public boolean valid() { return issues.stream().noneMatch(BlueprintIssues::isBlocking); }
    }
    private ArraySpecValidator() { }
    public static Validation validate(ArraySpec spec, int sourceCellCount) {
        Objects.requireNonNull(spec, "spec"); List<BlueprintIssue> out = new ArrayList<>();
        int[] c = {spec.countX(), spec.countY(), spec.countZ()}; int[] s = {spec.step().x(), spec.step().y(), spec.step().z()};
        for (int i = 0; i < 3; i++) {
            if (c[i] < 1) out.add(BlueprintIssues.blocker("RTS-BLD-004", null, "array count below 1 on axis " + i));
            else if (c[i] > ArraySpec.MAX_ARRAY_AXIS) out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "array count exceeds MAX_ARRAY_AXIS on axis " + i));
        }
        for (int i = 0; i < 3; i++) if (c[i] > 1 && s[i] == 0) out.add(BlueprintIssues.blocker("RTS-BLD-004", null, "zero-length array axis " + i + " with count > 1"));
        long copies = (long) c[0] * (long) c[1] * (long) c[2];
        if (copies > ArraySpec.MAX_ARRAY_COPIES) out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "copies exceed MAX_ARRAY_COPIES"));
        long cells = Math.max(0, sourceCellCount);
        long placements = copies * cells;
        if (placements > ArraySpec.MAX_ARRAY_PLACEMENTS) out.add(BlueprintIssues.blocker(BlueprintIssues.LIMIT_EXCEEDED, null, "copy x cells exceeds MAX_ARRAY_PLACEMENTS"));
        int reported = copies > 0 && copies <= Integer.MAX_VALUE ? (int) copies : 0;
        return new Validation(reported, out);
    }
    public static int copies(ArraySpec spec) {
        Objects.requireNonNull(spec, "spec"); long c = (long) spec.countX() * spec.countY() * spec.countZ();
        return c > 0 && c <= Integer.MAX_VALUE ? (int) c : 0;
    }
    public static ArraySpec single() { return new ArraySpec(1, 1, 1, new GridPos(0,0,0), false); }
}
