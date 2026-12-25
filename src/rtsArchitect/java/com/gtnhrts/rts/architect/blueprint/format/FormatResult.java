package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.*;

public record FormatResult(boolean success, Optional<Blueprint> blueprint, byte[] encodedBytes,
        List<FormatDiagnostic> diagnostics) {
    public FormatResult {
        if (blueprint == null) throw new IllegalArgumentException("blueprint optional required");
        encodedBytes = encodedBytes == null ? null : encodedBytes.clone();
        if (diagnostics == null) throw new IllegalArgumentException("diagnostics required");
        List<FormatDiagnostic> copy = new ArrayList<>();
        for (FormatDiagnostic diagnostic : diagnostics) {
            if (diagnostic == null) throw new IllegalArgumentException("null diagnostic");
            copy.add(diagnostic);
        }
        diagnostics = List.copyOf(copy);
    }
    @Override public byte[] encodedBytes() { return encodedBytes == null ? null : encodedBytes.clone(); }
    public static FormatResult readSuccess(Blueprint blueprint, List<FormatDiagnostic> diagnostics) {
        if (blueprint == null) throw new IllegalArgumentException("blueprint required");
        return new FormatResult(true, Optional.of(blueprint), null, diagnostics);
    }
    public static FormatResult writeSuccess(byte[] bytes, List<FormatDiagnostic> diagnostics) {
        if (bytes == null) throw new IllegalArgumentException("bytes required");
        return new FormatResult(true, Optional.empty(), bytes, diagnostics);
    }
    public static FormatResult failure(List<FormatDiagnostic> diagnostics) {
        return new FormatResult(false, Optional.empty(), null, diagnostics);
    }
    public static FormatResult failure(FormatDiagnostic diagnostic) {
        return failure(List.of(Objects.requireNonNull(diagnostic)));
    }
    public boolean hasBlocking() {
        for (FormatDiagnostic d : diagnostics) if (d.severity() == Severity.BLOCKER) return true;
        return false;
    }
}
