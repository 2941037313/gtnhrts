package com.gtnhrts.rts.automation.migrate;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.migrate.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.migrate.legacy.LegacyQueueCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Legacy queue importer: old RUNNING entries become WAITING_MANUAL, queue never auto-runs. */
public final class QueueImporter implements Importer {
    @Override public ImportKind kind() { return ImportKind.QUEUE; }
    @Override public String id() { return "legacy.queue"; }
    @Override public List<ImportDiagnostic> dryRun(ImportContext ctx) {
        try {
            List<String> records = map(ctx);
            int rejected = rejects(ctx);
            int accepted = records.size();
            ctx.reportCounts(accepted + rejected, accepted, 0, 0, rejected);
            List<ImportDiagnostic> out = new ArrayList<>();
            if (rejected > 0) out.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.queueTargetUnresolved", "queue", "rejected"));
            if (records.isEmpty()) out.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "queue", "no-legacy-records"));
            return List.copyOf(out);
        } catch (Exception failure) {
            ctx.reportCounts(1, 0, 0, 0, 1);
            return List.of(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "queue", "invalid"));
        }
    }
    @Override public ImportSummary apply(ImportContext ctx, ImportDecision decision) {
        List<ImportDiagnostic> diagnostics = new ArrayList<>();
        int accepted = 0, skipped = 0, rejected = 0, records;
        try {
            List<LegacyImportSupport.Hit> hits = LegacyImportSupport.hits(ctx, "queue");
            int total = 0;
            for (LegacyImportSupport.Hit hit : hits) {
                for (Map<String, String> old : LegacyQueueCodec.parse(hit.text())) {
                    total++;
                    String target = old.getOrDefault("target", old.getOrDefault("targetKey", old.getOrDefault("item", "")));
                    if (target.isBlank() || target.toLowerCase(Locale.ROOT).contains("unknown")) {
                        rejected++;
                        diagnostics.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.queueTargetUnresolved", hit.relative(), target));
                        continue;
                    }
                    String state = old.getOrDefault("state", old.getOrDefault("status", "QUEUED")).toUpperCase(Locale.ROOT);
                    if (!Set.of("QUEUED", "PLANNING", "EXECUTING", "RUNNING").contains(state)) state = "QUEUED";
                    String mapped = "WAITING_MANUAL".equals(state) || "QUEUED".equals(state) ? state : "WAITING_MANUAL";
                    String line = "entryId=" + safe(old.getOrDefault("entryId", old.getOrDefault("id", "legacy-" + total)))
                            + "|target=" + safe(target) + "|title=" + safe(old.getOrDefault("title", old.getOrDefault("displayKey", target)))
                            + "|count=" + integer(old.get("count"), 0) + "|confirmedDone=" + integer(old.get("confirmedDone"), integer(old.get("done"), 0))
                            + "|orderIndex=" + integer(old.get("orderIndex"), total - 1) + "|state=" + mapped
                            + "|manualTree=" + Boolean.parseBoolean(old.getOrDefault("manualTree", "false"))
                            + "|running=false|autoStart=false";
                    ImportContext.WriteResult manifestWrite = put(ctx, "queue-" + hit.index() + "-" + total,
                            "legacy-queue-waiting-manual-v1", hit.sha256(), List.of(line));
                    QueueEntryState stateValue = QueueEntryState.valueOf(mapped);
                    QueueEntry entry = new QueueEntry(old.getOrDefault("entryId", old.getOrDefault("id", "legacy-" + total)),
                            target, old.getOrDefault("title", old.getOrDefault("displayKey", target)),
                            integer(old.get("count"), 0), List.of(), Boolean.parseBoolean(old.getOrDefault("manualTree", "false")),
                            Map.of(), integer(old.get("confirmedDone"), integer(old.get("done"), 0)), stateValue,
                            integer(old.get("orderIndex"), total - 1));
                    ProductionQueue migrated = new ProductionQueue("legacy-queue-" + hit.index() + "-" + total,
                            ctx.targetScopeId(), entry.entryId(), List.of(entry), false, false, total);
                    ImportContext.WriteResult recordWrite = ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy",
                                    "queue-record-" + hit.index() + "-" + total),
                            new ProductionQueueCodec(), migrated);
                    if (!manifestWrite.written() || !recordWrite.written()) { skipped++; continue; }
                    accepted++;
                }
            }
            records = total;
            if (total == 0) diagnostics.add(ImportDiagnostic.warn("RTS-DATA-006", "rts.migrate.legacy.sourceAbsent", "queue", "no-legacy-records"));
        } catch (Exception failure) {
            records = 1; rejected = 1;
            diagnostics.add(ImportDiagnostic.error("RTS-DATA-001", "rts.migrate.legacy.unreadable", "queue", "invalid"));
        }
        ctx.reportCounts(records, accepted, skipped, 0, rejected);
        return new ImportSummary(kind(), records, accepted, skipped, rejected, List.of(), diagnostics);
    }
    private static List<String> map(ImportContext ctx) throws Exception {
        List<String> out = new ArrayList<>();
        for (LegacyImportSupport.Hit hit : LegacyImportSupport.hits(ctx, "queue")) for (Map<String, String> old : LegacyQueueCodec.parse(hit.text())) {
            String target = old.getOrDefault("target", old.getOrDefault("targetKey", old.getOrDefault("item", "")));
            if (!target.isBlank() && !target.toLowerCase(Locale.ROOT).contains("unknown")) out.add(target);
        }
        return out;
    }
    private static int rejects(ImportContext ctx) throws Exception {
        int n = 0;
        for (LegacyImportSupport.Hit hit : LegacyImportSupport.hits(ctx, "queue")) for (Map<String, String> old : LegacyQueueCodec.parse(hit.text())) {
            String target = old.getOrDefault("target", old.getOrDefault("targetKey", old.getOrDefault("item", "")));
            if (target.isBlank() || target.toLowerCase(Locale.ROOT).contains("unknown")) n++;
        }
        return n;
    }
    static ImportContext.WriteResult put(ImportContext ctx, String name, String schema, String hash, List<String> lines) {
        return ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy", safe(name)),
                new LegacyQueueCodec.ManifestCodec(), new LegacyQueueCodec.Manifest(schema, hash, lines));
    }
    static String safe(String value) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\r\\n\\\\]", "_").replace("|", "/").replace("=", ":");
        if (clean.matches("(?i).*(password|secret|token|authorization).*")) return "<redacted>";
        if (clean.matches(".*\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b.*")) return clean.replaceAll("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b", "<address>");
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }
    static int integer(String raw, int fallback) {
        try { return Math.max(0, Integer.parseInt(raw == null ? "" : raw.trim())); }
        catch (RuntimeException invalid) { return fallback; }
    }
}

/** Encodes the real P065 ProductionQueue/QueueEntry records; result never enables running. */
final class ProductionQueueCodec implements Codec<ProductionQueue> {
    @Override public int dataVersion() { return 1; }
    @Override public Json encode(EncodeContext ctx, ProductionQueue value) {
        LinkedHashMap<String, Json> root = new LinkedHashMap<>();
        root.put("queueId", new Json.Str(value.queueId()));
        root.put("scope", new Json.Str(ScopeKey.of(value.scope()).value()));
        root.put("selectedEntryId", value.selectedEntryId() == null ? new Json.Nil() : new Json.Str(value.selectedEntryId()));
        root.put("running", new Json.Bool(value.running()));
        root.put("paused", new Json.Bool(value.paused()));
        root.put("revision", new Json.Num(java.math.BigDecimal.valueOf(value.revision())));
        List<Json> rows = new ArrayList<>();
        for (QueueEntry e : value.entries()) {
            LinkedHashMap<String, Json> row = new LinkedHashMap<>();
            row.put("entryId", new Json.Str(e.entryId())); row.put("targetKey", new Json.Str(e.targetKey()));
            row.put("displayKey", new Json.Str(e.displayKey()));
            row.put("count", new Json.Num(java.math.BigDecimal.valueOf(e.count())));
            row.put("confirmedDone", new Json.Num(java.math.BigDecimal.valueOf(e.confirmedDone())));
            row.put("state", new Json.Str(e.state().name())); row.put("manualTree", new Json.Bool(e.manualTree()));
            row.put("orderIndex", new Json.Num(java.math.BigDecimal.valueOf(e.orderIndex())));
            rows.add(new Json.Obj(row));
        }
        root.put("entries", new Json.Arr(rows));
        return new Json.Obj(root);
    }
    @Override public ProductionQueue decode(DecodeContext ctx, Json json) {
        throw new DataCodecException("$", "migration archive is write-only on this host adapter");
    }
}

/** Package-private shared read-only scan/write support (no framework, no direct DataStore access). */
final class LegacyImportSupport {
    record Hit(int index, Path path, String relative, String text, String sha256) { }
    private LegacyImportSupport() { }
    static List<Hit> hits(ImportContext ctx, String... needles) throws Exception {
        Path root = ctx.sourceRoot().toAbsolutePath().normalize();
        List<Hit> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.filter(Files::isRegularFile).sorted().toList()) {
                String rel = root.relativize(p).toString().replace('\\', '/');
                String low = rel.toLowerCase(Locale.ROOT);
                boolean match = false;
                for (String needle : needles) if (low.contains(needle.toLowerCase(Locale.ROOT))) match = true;
                if (!match || Files.size(p) > 2L * 1024L * 1024L) continue;
                byte[] bytes = Files.readAllBytes(p);
                out.add(new Hit(out.size(), p, rel, new String(bytes, StandardCharsets.UTF_8), ImportCodec.sha256(bytes)));
            }
        }
        return List.copyOf(out);
    }
}
