package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintDigest;
import java.util.*;

/** Facade and API BlueprintCodec implementation over FormatRegistry; reads/writes byte arrays only. */
public final class BlueprintCodec implements com.gtnhrts.rts.api.blueprint.BlueprintCodec {
    private final FormatRegistry registry;
    public BlueprintCodec() { this(new FormatRegistry()); }
    public BlueprintCodec(FormatRegistry registry) {
        if (registry == null) throw new IllegalArgumentException("registry required");
        this.registry = registry;
    }
    public FormatRegistry registry() { return registry; }
    public FormatResult read(byte[] bytes, String fileName, FormatOptions options) {
        return registry.read(bytes, fileName, options);
    }
    public FormatResult write(Blueprint blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat target, FormatOptions options) {
        return registry.write(blueprint, target, options);
    }
    @Override
    public Blueprint decode(byte[] bytes, String fileName, BlueprintLimits limits) {
        if (limits == null) throw new IllegalArgumentException("limits required");
        FormatOptions options = FormatOptions.standard().withLimits(limits);
        FormatResult result = read(bytes, fileName, options);
        if (result.success() && result.blueprint().isPresent()) return result.blueprint().get();
        List<BlueprintIssue> issues = new ArrayList<>();
        for (FormatDiagnostic diagnostic : result.diagnostics()) {
            issues.add(new BlueprintIssue(diagnostic.code(), Optional.empty(), diagnostic.severity(), diagnostic.detail()));
        }
        if (issues.isEmpty()) issues.add(new BlueprintIssue("RTS-BLD-009", Optional.empty(), Severity.BLOCKER, "blueprint decode failed"));
        String safeName = ZipSafety.sanitizeFileName(fileName);
        String hash = BlueprintDigest.sha256(bytes == null ? new byte[0] : bytes);
        BlueprintMeta meta = new BlueprintMeta(safeName, com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON,
                1, hash, 0, 0, List.of());
        return new Blueprint("rejected", safeName, meta, new GridPos(1, 1, 1), Map.of(),
                new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty()), issues);
    }
    @Override
    public byte[] encode(Blueprint blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat target) {
        FormatResult result = write(blueprint, target, FormatOptions.standard());
        if (!result.success() || result.encodedBytes() == null) {
            throw new IllegalArgumentException("blueprint encode failed: " + result.diagnostics());
        }
        return result.encodedBytes();
    }
}
