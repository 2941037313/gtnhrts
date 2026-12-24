package com.gtnhrts.rts.core.diag;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.log.LogFileOps;
import com.gtnhrts.rts.core.log.RotatingLogFile;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Thread-safe bounded diagnostic ring, sequence/time filler, redaction boundary and JSONL stream. */
public final class DiagnosticService implements DiagnosticSink {
    public static final int DEFAULT_CAPACITY = 1024;
    private final Clock clock;
    private final Redactor redactor;
    private final String sessionId;
    private final int capacity;
    private final RotatingLogFile file;
    private final ArrayDeque<DiagnosticEvent> ring = new ArrayDeque<>();
    private long seq;
    private long dropped;
    private long rejected;
    private boolean closed;

    public DiagnosticService(Path logDir, Clock clock, Redactor redactor, LogFileOps ops,
            String sessionId, int queueCapacity) {
        Objects.requireNonNull(logDir, "logDir");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redactor = Objects.requireNonNull(redactor, "redactor");
        Objects.requireNonNull(ops, "ops");
        this.sessionId = sessionId == null ? "" : sessionId;
        this.capacity = Math.max(1, queueCapacity);
        this.file = new RotatingLogFile(logDir, "diag", clock, ops);
    }

    public DiagnosticService(Path logDir, Clock clock, Redactor redactor, LogFileOps ops, String sessionId) {
        this(logDir, clock, redactor, ops, sessionId, DEFAULT_CAPACITY);
    }

    @Override
    public synchronized void emit(DiagnosticEvent event) {
        if (closed || event == null) {
            rejected++;
            return;
        }
        DiagnosticEvent clean;
        try {
            clean = redactor.redactEvent(event, seq + 1, clock.millis(), sessionId);
        } catch (Throwable failure) {
            rejected++;
            return;
        }
        seq++;
        if (ring.size() >= capacity) {
            ring.removeFirst();
            dropped++;
        }
        ring.addLast(clean);
        file.append(line(clean));
    }

    public static String line(DiagnosticEvent e) {
        return "{\"seq\":" + e.seq() + ",\"atMs\":" + e.atMs() + ",\"moduleId\":" + DiagJson.quote(e.moduleId())
                + ",\"reasonCode\":" + DiagJson.quote(e.reasonCode()) + ",\"severity\":" + DiagJson.quote(e.severity().name())
                + ",\"operationId\":" + DiagJson.quote(e.operationId()) + ",\"sessionId\":" + DiagJson.quote(e.sessionId())
                + ",\"fields\":" + DiagJson.object(e.fields()) + ",\"exceptionClass\":" + DiagJson.quote(e.exceptionClass())
                + ",\"stackRef\":" + DiagJson.quote(e.stackRef()) + "}";
    }

    public synchronized List<DiagnosticEvent> events() {
        return List.copyOf(new ArrayList<>(ring));
    }
    public synchronized long droppedCount() { return dropped; }
    public synchronized long rejectedCount() { return rejected; }
    public synchronized long writeFailures() { return file.writeFailures(); }
    public synchronized void close() { closed = true; }
}
