package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintDigest;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import java.util.*;

final class FormatSupport {
    private FormatSupport() { }

    static FormatResult readBlueprint(String fileName, com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat, int formatVersion,
            byte[] originalBytes, GridPos size, Collection<BlueprintCell> cells,
            List<BlueprintIssue> extraIssues, List<FormatDiagnostic> diagnostics, FormatOptions options) {
        String sourceName = ZipSafety.sanitizeFileName(fileName);
        String hash = BlueprintDigest.sha256(originalBytes == null ? new byte[0] : originalBytes);
        BlueprintBuilder builder = new BlueprintBuilder(options.limits())
                .format(apiFormat).formatVersion(formatVersion).sourceName(sourceName)
                .sourceHash(hash).size(size).pivot(new GridPos(0, 0, 0));
        if (cells != null) for (BlueprintCell cell : cells) builder.cell(cell);
        if (extraIssues != null) for (BlueprintIssue issue : extraIssues) builder.issue(issue);
        Blueprint built = builder.build();
        List<FormatDiagnostic> out = new ArrayList<>(diagnostics);
        // Preserve every validator blocker as a diagnostic (with a stable generic reason).
        Set<String> knownIssueDetails = new LinkedHashSet<>();
        for (FormatDiagnostic d : diagnostics) knownIssueDetails.add(d.code() + "|" + d.detail());
        for (BlueprintIssue issue : built.issues()) {
            if (issue.severity() != Severity.BLOCKER) continue;
            String key = issue.code() + "|" + issue.detail();
            if (knownIssueDetails.contains(key)) continue;
            knownIssueDetails.add(key);
            out.add(FormatDiagnostic.of(issue.code(), Severity.BLOCKER, "blueprint_invalid", issue.detail()));
        }
        return FormatResult.readSuccess(built, out);
    }
    static FormatResult fail(String code, String reason, String detail) {
        return FormatResult.failure(FormatDiagnostic.blocker(code, reason, detail));
    }
    static FormatResult fail(FormatDiagnostic diagnostic) { return FormatResult.failure(diagnostic); }
    static FormatResult failureList(List<FormatDiagnostic> diagnostics) { return FormatResult.failure(diagnostics); }
    static GridPos checkedSize(int width, int height, int length, FormatOptions options, String reason) {
        if (width <= 0 || height <= 0 || length <= 0) return null;
        BlueprintLimits limits = options.limits();
        if (width > limits.maxDimension() || height > limits.maxDimension() || length > limits.maxDimension()) return null;
        long volume = (long) width * height * length;
        if (volume > limits.maxCells()) return null;
        return new GridPos(width, height, length);
    }
    static boolean withinLimits(GridPos size, int cells, FormatOptions options) {
        if (size == null || cells < 0 || options == null) return false;
        BlueprintLimits limits = options.limits();
        if (size.x() <= 0 || size.y() <= 0 || size.z() <= 0) return false;
        if (size.x() > limits.maxDimension() || size.y() > limits.maxDimension() || size.z() > limits.maxDimension()) return false;
        if (cells > limits.maxCells()) return false;
        return (long) size.x() * size.y() * size.z() <= limits.maxCells();
    }
    static FormatDiagnostic limitDiagnostic(String detail) {
        return FormatDiagnostic.blocker(BlueprintIssues.LIMIT_EXCEEDED, "limit_exceeded", detail);
    }
    static FormatDiagnostic corruptDiagnostic(String detail) {
        return FormatDiagnostic.blocker(BlueprintIssues.MODEL_CORRUPT, "corrupt", detail);
    }
    static FormatDiagnostic unsupportedDiagnostic(String detail) {
        return FormatDiagnostic.blocker(BlueprintIssues.FORMAT_UNSUPPORTED, "unsupported_format", detail);
    }
    static FormatDiagnostic tooNewDiagnostic(String detail) {
        return FormatDiagnostic.blocker(BlueprintIssues.FORMAT_TOO_NEW, "too_new", detail);
    }
    static void capDiagnostics(List<FormatDiagnostic> diagnostics, FormatOptions options, int max) {
        if (diagnostics.size() <= max) return;
        List<FormatDiagnostic> kept = new ArrayList<>(diagnostics.subList(0, max));
        kept.add(FormatDiagnostic.warning(BlueprintIssues.LIMIT_EXCEEDED, "diagnostics_truncated",
                "diagnostic count capped at " + max));
        diagnostics.clear();
        diagnostics.addAll(kept);
    }
    static int showInt(NbtTag tag, int fallback) {
        if (tag == null) return fallback;
        try { return tag.numericInt(); } catch (RuntimeException bad) { return fallback; }
    }
    static NbtTag tag(NbtCodec.Root root, String name) { return root.get(name); }
}
