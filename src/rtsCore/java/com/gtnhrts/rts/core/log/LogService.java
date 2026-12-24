package com.gtnhrts.rts.core.log;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.diag.DiagJson;
import com.gtnhrts.rts.core.diag.Redactor;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;

/** Module log factory with level filtering, redaction, bounded rotation and isolated mirror failures. */
public final class LogService {
    private final Path logDir;
    private final Clock clock;
    private final LogFileOps ops;
    private final Redactor redactor;
    private final DiagnosticSink diagnostics;
    private final LogSink mirror;
    private final RotatingLogFile file;
    private volatile LogLevel level = LogLevel.INFO;
    private boolean invalidWarned;
    private boolean closed;
    private long mirrorFailures;

    public LogService(Path logDir, Clock clock, LogFileOps ops, Redactor redactor,
            DiagnosticSink diagnostics, LogSink mirror) {
        this.logDir = Objects.requireNonNull(logDir, "logDir");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ops = Objects.requireNonNull(ops, "ops");
        this.redactor = Objects.requireNonNull(redactor, "redactor");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
        this.mirror = Objects.requireNonNull(mirror, "mirror");
        this.file = new RotatingLogFile(logDir, "rts", clock, ops);
    }

    public RtsLog forModule(String moduleId) {
        if (moduleId == null || moduleId.isBlank() || moduleId.length() > 64
                || !moduleId.matches("[A-Za-z0-9_.-]+")) {
            throw new IllegalArgumentException("invalid moduleId");
        }
        return new ModuleLog(moduleId);
    }

    public synchronized void applyLevel(String raw) {
        LogLevel parsed = LogLevel.parse(raw);
        if (parsed == null) {
            level = LogLevel.INFO;
            if (!invalidWarned) {
                invalidWarned = true;
                diagnostics.emit(new DiagnosticEvent(0L, 0L, "core", "RTS-DIAG-004", Severity.WARN,
                        null, "", Map.of("messageKey", "rts.core.diag.log-level-invalid"), null, null));
            }
        } else {
            level = parsed;
        }
    }

    public LogLevel level() { return level; }
    public synchronized long writeFailures() { return file.writeFailures() + mirrorFailures; }
    public synchronized void close() { closed = true; }

    private void write(String moduleId, LogLevel entryLevel, String eventKey, Map<String, String> fields,
            Throwable failure) {
        if (!entryLevel.permits(level)) {
            return;
        }
        if (eventKey == null || eventKey.isEmpty() || eventKey.length() > 128
                || !eventKey.matches("[A-Za-z0-9_.:-]+")) {
            return;
        }
        try {
            synchronized (this) {
                if (closed) {
                    return;
                }
                long atMs = clock.millis();
                Map<String, String> clean = redactor.redactFields(fields == null ? Map.of() : fields);
                String exception = failure == null ? null : redactor.safeException(failure.getClass().getName());
                LogRecord record = new LogRecord(atMs, moduleId, entryLevel, eventKey, clean, exception, null);
                String line = "{\"atMs\":" + atMs + ",\"moduleId\":" + DiagJson.quote(moduleId)
                        + ",\"level\":" + DiagJson.quote(entryLevel.name()) + ",\"eventKey\":" + DiagJson.quote(eventKey)
                        + ",\"fields\":" + DiagJson.object(clean) + ",\"exceptionClass\":" + DiagJson.quote(exception) + "}";
                file.append(line);
                try {
                    mirror.write(record);
                } catch (Throwable failureMirror) {
                    mirrorFailures++;
                }
            }
        } catch (Throwable failureInRedaction) {
            try {
                synchronized (this) {
                    mirrorFailures++;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private final class ModuleLog implements RtsLog {
        private final String moduleId;
        ModuleLog(String moduleId) { this.moduleId = moduleId; }
        @Override public String moduleId() { return moduleId; }
        @Override public boolean isEnabled(LogLevel entry) { return entry != null && entry.permits(level); }
        @Override public void trace(String eventKey, Map<String, String> fields) { write(moduleId, LogLevel.TRACE, eventKey, fields, null); }
        @Override public void debug(String eventKey, Map<String, String> fields) { write(moduleId, LogLevel.DEBUG, eventKey, fields, null); }
        @Override public void info(String eventKey, Map<String, String> fields) { write(moduleId, LogLevel.INFO, eventKey, fields, null); }
        @Override public void warn(String eventKey, Map<String, String> fields) { write(moduleId, LogLevel.WARN, eventKey, fields, null); }
        @Override public void error(String eventKey, Map<String, String> fields) { write(moduleId, LogLevel.ERROR, eventKey, fields, null); }
        @Override public void error(String eventKey, Map<String, String> fields, Throwable failure) { write(moduleId, LogLevel.ERROR, eventKey, fields, failure); }
    }
}
