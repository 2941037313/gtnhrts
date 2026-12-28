package com.gtnhrts.rts.core.migrate.legacy;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Neutral read-only recovery archive codec AND P143 importer (no RecoveryImporter exists in P144 §3). */
public final class LegacyRecoveryCodec implements Importer {
    /** Neutral archive DTO: reference fields/hash only, no executable commands and no RUNNING state. */
    public record Archive(String schema, String sourceHash, Map<String,String> referenceFields, String mode) {
        public Archive {
            Objects.requireNonNull(schema, "schema"); Objects.requireNonNull(sourceHash, "sourceHash");
            referenceFields = Collections.unmodifiableMap(new LinkedHashMap<>(referenceFields));
            mode = "REFERENCE_ONLY";
        }
    }
    @Override public ImportKind kind() { return ImportKind.RECOVERY; }
    @Override public String id() { return "legacy.recovery"; }
    public LegacyRecoveryCodec() { }
    public static List<Map<String,String>> parse(String text) {
        Map<String,String> props = LegacyQueueCodec.keyValues(text, "=");
        return props.isEmpty() ? List.of() : List.of(Collections.unmodifiableMap(props));
    }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false);
        ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected());
        return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        try {
            Path root = ctx.sourceRoot().toAbsolutePath().normalize();
            if (Files.isDirectory(root)) try (var stream = Files.walk(root)) {
                for (Path p : stream.filter(Files::isRegularFile).sorted().toList()) {
                    if (!p.getFileName().toString().toLowerCase(Locale.ROOT).contains("recovery")) continue;
                    records++;
                    if (Files.size(p) > 1024L * 1024L) { rejected++; continue; }
                    byte[] bytes = Files.readAllBytes(p);
                    String hash = ImportCodec.sha256(bytes);
                    for (Map<String,String> raw : parse(new String(bytes, StandardCharsets.UTF_8))) {
                        LinkedHashMap<String,String> fields = new LinkedHashMap<>();
                        for (Map.Entry<String,String> e : raw.entrySet()) {
                            String key = e.getKey().replaceAll("[^A-Za-z0-9_.-]", "_");
                            String value = e.getValue().replaceAll("(?i)(password|secret|token)=.*", "$1=<redacted>");
                            if (value.length() > 120) value = value.substring(0, 120);
                            fields.put(key, value.replace('|', '/'));
                        }
                        Archive archive = new Archive("legacy-recovery-reference-v1", hash, fields, "REFERENCE_ONLY");
                        String line = "mode=REFERENCE_ONLY|resume=false|replay=false|inFlightReplay=false|fields=" + fields.size();
                        if (write) ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy", "recovery-" + records),
                                new LegacyQueueCodec.ManifestCodec(), new LegacyQueueCodec.Manifest(archive.schema(), hash, List.of(line)));
                        accepted++;
                        d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.recoveryReferenceOnly", p.getFileName().toString(), "REFERENCE_ONLY"));
                    }
                }
            }
        } catch (Exception failure) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "recovery", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "recovery", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
}
