package com.gtnhrts.rts.test.core.log;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.core.diag.Redactor;
import com.gtnhrts.rts.core.log.LogLevel;
import com.gtnhrts.rts.core.log.LogService;
import com.gtnhrts.rts.core.log.RtsLog;
import com.gtnhrts.rts.test.core.diag.FakeLogFileOps;
import com.gtnhrts.rts.test.store.testkit.RecordingSink;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class LogServiceTest {
    @Test
    void levelFallbackRedactionMirrorIsolationAndFailureCounters() {
        FakeLogFileOps ops = new FakeLogFileOps();
        var clock = new LogRotationTest.MutableClock(Instant.parse("2026-12-23T15:20:00Z"));
        RecordingSink diagnostics = new RecordingSink();
        AtomicBoolean mirrorFail = new AtomicBoolean();
        StringBuilder mirrored = new StringBuilder();
        LogService service = new LogService(Path.of("memlogs"), clock, ops, new Redactor(), diagnostics,
                record -> {
                    if (mirrorFail.get()) throw new IllegalStateException("mirror down");
                    mirrored.append(record.eventKey()).append(':').append(record.fields()).append('\n');
                });
        RtsLog log = service.forModule("core");
        assertEquals(LogLevel.INFO, service.level());
        log.debug("debug.hidden");
        log.info("info.allowed", Map.of("token", "secret-token", "count", "2"));
        assertFalse(ops.files.isEmpty());
        String content = ops.files.values().stream().map(b -> new String(b, java.nio.charset.StandardCharsets.UTF_8)).reduce("", String::concat);
        assertTrue(content.contains("\"eventKey\":\"info.allowed\""));
        assertFalse(content.contains("debug.hidden"));
        assertFalse(content.contains("secret-token"));
        assertTrue(content.contains("\"token\":\"***\""));
        assertTrue(mirrored.toString().contains("info.allowed:{"));
        assertTrue(mirrored.toString().contains("token=***"));
        assertTrue(mirrored.toString().contains("count=2"));

        service.applyLevel("debug");
        assertEquals(LogLevel.DEBUG, service.level());
        log.trace("trace.hidden");
        log.debug("debug.visible");
        assertTrue(content.length() < ops.files.values().stream().mapToInt(a -> a.length).sum());
        service.applyLevel("verbose");
        assertEquals(LogLevel.INFO, service.level());
        service.applyLevel("");
        assertEquals(1, diagnostics.count("RTS-DIAG-004"));
        DiagnosticEvent warning = diagnostics.events().get(0);
        assertTrue(warning.fields().values().stream().noneMatch(v -> v.contains("verbose")));

        mirrorFail.set(true);
        long failures = service.writeFailures();
        log.error("error.mirror", Map.of("password", "p@ss"), new IllegalStateException("secret detail"));
        assertEquals(failures + 1, service.writeFailures());
        assertTrue(ops.files.values().stream().anyMatch(b -> new String(b, java.nio.charset.StandardCharsets.UTF_8).contains("java.lang.IllegalStateException")));
        mirrorFail.set(false);
        ops.failAppend = true;
        long before = service.writeFailures();
        log.warn("warn.writefails");
        assertTrue(service.writeFailures() > before);
        ops.failAppend = false;
        assertTrue(log.isEnabled(LogLevel.ERROR));
        service.close();
        service.close();
        long count = ops.files.values().stream().mapToInt(a -> a.length).sum();
        log.error("error.afterclose");
        assertEquals(count, ops.files.values().stream().mapToInt(a -> a.length).sum());
    }
}
