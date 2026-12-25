package com.gtnhrts.rts.architect.blueprint.capture;

import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Per-capture issue accumulator. Issues carry only frozen codes/warning tokens, a local cell and
 * a short stable detail/field name; they never accept container, energy, player or chat values.
 * Ordering is deterministic: local (x,y,z; whole-blueprint issues last), code, severity, detail.
 */
public final class CaptureIssueCollector {

    public static final String CODE_ANCHOR = "RTS-BLD-001";
    public static final String CODE_UNSUPPORTED = "RTS-BLD-002";
    public static final String CODE_BOUNDS = "RTS-BLD-006";
    public static final String CODE_LIMIT = "RTS-BLD-007";
    public static final String CODE_MISSING = "RTS-BLD-011";
    public static final String CODE_UNREADABLE = "RTS-BLD-014";
    public static final String CODE_UNLOADED = "RTS-BLD-016";

    private static final Comparator<BlueprintIssue> ORDER = (left, right) -> {
        int byLocal = compareLocal(left.local(), right.local());
        if (byLocal != 0) {
            return byLocal;
        }
        int byCode = left.code().compareTo(right.code());
        if (byCode != 0) {
            return byCode;
        }
        int bySeverity = left.severity().compareTo(right.severity());
        return bySeverity != 0 ? bySeverity : left.detail().compareTo(right.detail());
    };

    private final List<BlueprintIssue> issues = new ArrayList<>();

    public CaptureIssueCollector issue(String code, GridPos local, Severity severity, String detail) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(detail, "detail");
        if (!code.matches("RTS-BLD-[0-9]{3}|[A-Z][A-Z0-9_]{2,63}")) {
            throw new IllegalArgumentException("invalid issue code");
        }
        String cleaned = detail.trim();
        if (cleaned.isEmpty() || cleaned.length() > 200) {
            throw new IllegalArgumentException("issue detail must be 1..200 characters");
        }
        if (cleaned.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw new IllegalArgumentException("issue detail must not contain control characters");
        }
        issues.add(new BlueprintIssue(code, Optional.ofNullable(local), severity, cleaned));
        return this;
    }

    public CaptureIssueCollector warning(String code, GridPos local, String detail) {
        return issue(code, local, Severity.WARNING, detail);
    }

    public CaptureIssueCollector blocker(String code, GridPos local, String detail) {
        return issue(code, local, Severity.BLOCKER, detail);
    }

    public CaptureIssueCollector addAll(Iterable<BlueprintIssue> values) {
        if (values != null) {
            for (BlueprintIssue value : values) {
                if (value != null) {
                    issues.add(value);
                }
            }
        }
        return this;
    }

    /** Immutable sorted distinct issues. */
    public List<BlueprintIssue> issues() {
        List<BlueprintIssue> copy = new ArrayList<>(issues);
        copy.sort(ORDER);
        return List.copyOf(new LinkedHashSet<>(copy));
    }

    public List<String> codes() {
        TreeSet<String> codes = new TreeSet<>();
        for (BlueprintIssue issue : issues) {
            codes.add(issue.code());
        }
        return List.copyOf(codes);
    }

    public boolean hasCodeAt(String code, GridPos local) {
        for (BlueprintIssue issue : issues) {
            if (issue.code().equals(code)
                    && (local == null ? issue.local().isEmpty()
                    : issue.local().isPresent() && issue.local().get().equals(local))) {
                return true;
            }
        }
        return false;
    }

    public int countCode(String code) {
        int count = 0;
        for (BlueprintIssue issue : issues) {
            if (issue.code().equals(code)) {
                count++;
            }
        }
        return count;
    }

    private static int compareLocal(Optional<GridPos> left, Optional<GridPos> right) {
        if (left.isEmpty() && right.isEmpty()) {
            return 0;
        }
        if (left.isEmpty()) {
            return 1;
        }
        if (right.isEmpty()) {
            return -1;
        }
        GridPos a = left.get();
        GridPos b = right.get();
        int x = Integer.compare(a.x(), b.x());
        if (x != 0) {
            return x;
        }
        int y = Integer.compare(a.y(), b.y());
        return y != 0 ? y : Integer.compare(a.z(), b.z());
    }
}
