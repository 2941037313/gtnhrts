package com.gtnhrts.rts.automation.migrate;

import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.migrate.*;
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
                    put(ctx, "queue-" + hit.index() + "-" + total, "legacy-queue-waiting-manual-v1", hit.sha256(), List.of(line));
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
    static void put(ImportContext ctx, String name, String schema, String hash, List<String> lines) {
        ctx.put(new DataKey(ctx.targetScopeId(), DataKey.NO_DIMENSION, "migrate-legacy", safe(name)),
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
