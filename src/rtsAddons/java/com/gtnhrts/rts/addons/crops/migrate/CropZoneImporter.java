package com.gtnhrts.rts.addons.crops.migrate;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
/** Preserves legacy crop configuration/history only. No P121 startup, no runtime seeding or stock use. */
public final class CropZoneImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.CROP; }
    @Override public String id() { return "legacy.crops"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        ImportSummary s = run(ctx, false); ctx.reportCounts(s.records(), s.accepted(), s.skipped(), s.conflicts().size(), s.rejected()); return s.diagnostics();
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) { return run(ctx, true); }
    private ImportSummary run(ImportContext ctx, boolean write) {
        List<ImportDiagnostic> d = new ArrayList<>(); int records = 0, accepted = 0, rejected = 0;
        try {
            Path root = ctx.sourceRoot().toAbsolutePath().normalize();
            if (Files.isDirectory(root)) try (var stream = Files.walk(root)) {
                for (Path p : stream.filter(Files::isRegularFile).sorted().toList()) {
                    if (!p.getFileName().toString().toLowerCase(Locale.ROOT).contains("crop")) continue;
                    if (Files.size(p) > 2L * 1024L * 1024L) { records++; rejected++; continue; }
                    byte[] bytes = Files.readAllBytes(p);
                    String hash = ImportCodec.sha256(bytes);
                    for (Map<String,String> raw : CropCodec.parse(new String(bytes, StandardCharsets.UTF_8))) {
                        records++;
                        CropCodec.Zone z = CropCodec.zone(raw, hash);
                        String line = "fieldId=" + z.fieldId() + "|origin=" + z.origin() + "|size=" + z.size()
                                + "|priority=" + z.priority() + "|modAvailable=" + z.modAvailable()
                                + "|speciesHints=" + String.join(",", z.speciesHints())
                                + "|status=" + (z.modAvailable() ? "CONFIG_HISTORY_ONLY" : "NEEDS_MOD_CROPSNH")
                                + "|autoStart=false|seedBankIsStock=false";
                        if (write) ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy", "crop-zone-" + records),
                                new LegacyQueueCodec.ManifestCodec(), new LegacyQueueCodec.Manifest("legacy-crop-config-history-v1", hash, List.of(line)));
                        accepted++;
                        if (!z.modAvailable()) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.cropModMissingPreserved", p.getFileName().toString(), z.fieldId()));
                    }
                }
            }
        } catch (Exception failure) { rejected++; d.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "crops", "invalid")); }
        if (records == 0 && rejected == 0) d.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "crops", "no-legacy-records"));
        if (write) ctx.reportCounts(records, accepted, 0, 0, rejected);
        return new ImportSummary(kind(), records, accepted, 0, rejected, List.of(), d);
    }
}
