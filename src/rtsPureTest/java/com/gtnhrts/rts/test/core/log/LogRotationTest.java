package com.gtnhrts.rts.test.core.log;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.log.RotatingLogFile;
import com.gtnhrts.rts.test.core.diag.FakeLogFileOps;
import java.nio.file.Path;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;

final class LogRotationTest {
    static final class MutableClock extends Clock {
        private Instant instant;
        MutableClock(Instant instant) { this.instant = instant; }
        void set(Instant next) { instant = next; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    @Test
    void rotationSizeLimitCrossDayPruneAndFailuresNeverThrow() {
        FakeLogFileOps ops = new FakeLogFileOps();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-23T23:59:50Z"));
        Path dir = Path.of("memlogs");
        RotatingLogFile log = new RotatingLogFile(dir, "rts", clock, ops, 20, 2);
        log.append("aaaaaaaaaa");
        log.append("bbbbbbbbbb");
        log.append("cccccccccc");
        assertEquals(2, log.files().size());
        log.append("dddddddddd");
        assertEquals(2, log.files().size());
        List<Path> names = log.files();
        assertEquals("rts-20261223-3.jsonl", names.get(0).getFileName().toString());
        assertEquals("rts-20261223-4.jsonl", names.get(1).getFileName().toString());
        assertTrue(ops.text(names.get(1)).contains("dddddddddd"));
        assertFalse(ops.text(names.get(1)).contains("aaaaaaaaaa"));

        log.append("x".repeat(16 * 1024 + 1));
        assertEquals(1, log.droppedLines());
        clock.set(Instant.parse("2026-12-24T00:00:01Z"));
        log.append("fresh");
        List<Path> afterDay = log.files();
        assertTrue(afterDay.stream().anyMatch(p -> p.getFileName().toString().equals("rts-20261224-1.jsonl")));
        assertTrue(afterDay.size() <= 2);

        long beforeFailures = log.writeFailures();
        ops.failAppend = true;
        log.append("failure-line");
        assertTrue(log.writeFailures() > beforeFailures);
        ops.failAppend = false;
        ops.failDelete = true;
        log.append("prune-fails");
        assertTrue(log.writeFailures() > beforeFailures);
    }
}
