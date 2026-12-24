package com.gtnhrts.rts.core.diag;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.log.LogFileOps;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Fail-closed diagnostic zip exporter with re-redaction and deterministic manifest hashes. */
public final class DiagnosticExporter implements DiagnosticExportService {
    private static final AtomicLong SEQ = new AtomicLong();
    private final DiagnosticService service;
    private final Redactor redactor;
    private final Clock clock;
    private final LogFileOps ops;
    private final Path dataRoot;
    private final Supplier<ExportEnvironment> environment;
    private final Object lock = new Object();

    public DiagnosticExporter(DiagnosticService service, Redactor redactor, Clock clock, LogFileOps ops,
            Path dataRoot, Supplier<ExportEnvironment> environment) {
        this.service = Objects.requireNonNull(service, "service");
        this.redactor = Objects.requireNonNull(redactor, "redactor");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ops = Objects.requireNonNull(ops, "ops");
        this.dataRoot = Objects.requireNonNull(dataRoot, "dataRoot").toAbsolutePath().normalize();
        this.environment = Objects.requireNonNull(environment, "environment");
    }

    private static ExportResult fail(String code, int events, int failures) {
        return new ExportResult(false, code, code.equals("RTS-DIAG-002")
                ? "rts.core.diag.export.redaction-failed" : "rts.core.diag.export.failed", null, 0, events, failures, 0);
    }

    @Override
    public ExportResult export(Path requested) {
        synchronized (lock) {
            Path target;
            try {
                Objects.requireNonNull(requested, "targetZip");
                if (!requested.getFileName().toString().endsWith(".zip")) {
                    return fail("RTS-UI-009", 0, 0);
                }
                target = requested.toAbsolutePath().normalize();
                if (target.startsWith(dataRoot) || ops.exists(target)) {
                    return fail("RTS-UI-009", 0, 0);
                }
            } catch (IOException | RuntimeException failure) {
                return fail("RTS-UI-009", 0, 0);
            }
            ExportEnvironment env;
            List<DiagnosticEvent> events = new ArrayList<>();
            Map<String, Object> config;
            List<ModuleExport> modules = new ArrayList<>();
            try {
                env = Objects.requireNonNull(environment.get(), "environment");
                for (DiagnosticEvent event : service.events()) {
                    DiagnosticEvent clean = redactor.redactEvent(event, event.seq(), event.atMs(), event.sessionId());
                    events.add(clean);
                }
                config = redactor.redactConfig(env.configValues());
                for (ModuleExport module : env.modules()) {
                    modules.add(redactor.redactModule(module));
                }
            } catch (Throwable redactionFailure) {
                return fail("RTS-DIAG-002", 0, 0);
            }
            List<DiagnosticEvent> failures = new ArrayList<>();
            StringBuilder eventLines = new StringBuilder();
            for (DiagnosticEvent event : events) {
                eventLines.append(DiagnosticService.line(event)).append('\n');
                if (event.severity() == Severity.ERROR || event.severity() == Severity.FATAL) {
                    failures.add(event);
                }
            }
            StringBuilder failureLines = new StringBuilder();
            for (DiagnosticEvent event : failures) {
                failureLines.append(DiagnosticService.line(event)).append('\n');
            }
            String generatedAt = Instant.ofEpochMilli(clock.millis()).toString();
            String versionJson = "{\"appVersion\":" + DiagJson.quote(env.appVersion()) + ",\"scopes\":"
                    + DiagJson.array(env.scopes()) + ",\"redactionLevel\":\"STRICT\"}";
            String configJson = "{\"revision\":" + env.configRevision() + ",\"values\":"
                    + jsonValue(config) + "}";
            StringBuilder modulesJson = new StringBuilder("{\"modules\":[");
            for (int i = 0; i < modules.size(); i++) {
                ModuleExport m = modules.get(i);
                if (i > 0) modulesJson.append(',');
                modulesJson.append("{\"moduleId\":").append(DiagJson.quote(m.moduleId()))
                        .append(",\"version\":").append(DiagJson.quote(m.version()))
                        .append(",\"state\":").append(DiagJson.quote(m.state().name()))
                        .append(",\"reasonCode\":").append(DiagJson.quote(m.reasonCode()))
                        .append(",\"missing\":").append(DiagJson.array(m.missing())).append('}');
            }
            modulesJson.append("]}");
            Map<String, byte[]> files = new LinkedHashMap<>();
            files.put("version.json", utf8(versionJson));
            files.put("events.jsonl", utf8(eventLines.toString()));
            files.put("failures.jsonl", utf8(failureLines.toString()));
            files.put("config.json", utf8(configJson));
            files.put("modules.json", utf8(modulesJson.toString()));
            StringBuilder manifest = new StringBuilder();
            manifest.append("{\"formatVersion\":1,\"redactionLevel\":\"STRICT\",\"appVersion\":")
                    .append(DiagJson.quote(env.appVersion())).append(",\"scopes\":").append(DiagJson.array(env.scopes()))
                    .append(",\"generatedAt\":").append(DiagJson.quote(generatedAt))
                    .append(",\"counts\":{\"events\":").append(events.size()).append(",\"failures\":")
                    .append(failures.size()).append(",\"modules\":").append(modules.size()).append("},\"files\":[");
            boolean first = true;
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                if (!first) manifest.append(',');
                first = false;
                manifest.append("{\"name\":").append(DiagJson.quote(entry.getKey()))
                        .append(",\"schema\":").append(DiagJson.quote("rts.diag." + entry.getKey().replace('.', '_')))
                        .append(",\"dataVersion\":1,\"sha256\":").append(DiagJson.quote(sha256(entry.getValue())))
                        .append(",\"bytes\":").append(entry.getValue().length).append('}');
            }
            manifest.append("]}");
            files.put("manifest.json", utf8(manifest.toString()));
            byte[] zip;
            try {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                try (ZipOutputStream zos = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
                    for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                        ZipEntry ze = new ZipEntry(entry.getKey());
                        ze.setTime(0L);
                        zos.putNextEntry(ze);
                        zos.write(entry.getValue());
                        zos.closeEntry();
                    }
                }
                zip = buffer.toByteArray();
            } catch (IOException failure) {
                return fail("RTS-UI-009", events.size(), failures.size());
            }
            Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + ProcessHandle.current().pid()
                    + "-" + SEQ.incrementAndGet());
            try {
                ops.createDirectories(target.getParent());
                ops.append(temp, zip);
                ops.move(temp, target);
                return new ExportResult(true, null, "rts.core.diag.export.ok", sha256(zip), zip.length,
                        events.size(), failures.size(), files.size());
            } catch (IOException | RuntimeException failure) {
                try {
                    if (ops.exists(temp)) ops.delete(temp);
                } catch (IOException | RuntimeException ignored) {
                }
                return fail("RTS-UI-009", events.size(), failures.size());
            }
        }
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String jsonValue(Object value) {
        if (value == null) return "null";
        if (value instanceof String s) return DiagJson.quote(s);
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder("{");
            boolean first = true;
            List<String> keys = new ArrayList<>();
            for (Object k : map.keySet()) keys.add(String.valueOf(k));
            keys.sort(String::compareTo);
            for (String key : keys) {
                if (!first) out.append(',');
                first = false;
                out.append(DiagJson.quote(key)).append(':').append(jsonValue(map.get(key)));
            }
            return out.append('}').toString();
        }
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) out.append(',');
                out.append(jsonValue(list.get(i)));
            }
            return out.append(']').toString();
        }
        return DiagJson.quote(String.valueOf(value));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
