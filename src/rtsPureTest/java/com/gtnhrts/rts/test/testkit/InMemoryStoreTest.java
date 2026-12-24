package com.gtnhrts.rts.test.testkit;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.diag.DiagnosticService;
import com.gtnhrts.rts.core.diag.Redactor;
import com.gtnhrts.rts.core.log.LogRecord;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
final class InMemoryStoreTest {
    private static final Codec<String> STRINGS = new Codec<>() {
        @Override public int dataVersion() { return 1; }
        @Override public Json encode(EncodeContext ctx, String value) { return new Json.Str(value); }
        @Override public String decode(DecodeContext ctx, Json json) {
            if (!(json instanceof Json.Str s)) throw new DataCodecException("$", "string required");
            return s.value();
        }
    };
    @Test void realDataStoreAndDiagnosticServiceRunEntirelyOnMemoryPorts() {
        FakeClock clock = new FakeClock(1_000L);
        RecordingSink sink = new RecordingSink();
        InMemoryStore memory = InMemoryStore.create(Path.of("mem-game"), new KindRegistry(), clock, sink);
        DataKey key = new DataKey(ScopeId.solo("World"), DataKey.NO_DIMENSION, "queue", "main");
        StoreHandle<String> handle = memory.store().handle(key, STRINGS);
        assertTrue(handle.load().isEmpty());
        String first = handle.save("one", null);
        assertEquals("one", handle.load().orElseThrow());
        clock.advanceMillis(500L);
        String second = handle.save("two", first);
        assertNotEquals(first, second);
        assertEquals("two", handle.load().orElseThrow());
        assertEquals(1, memory.store().backups(key).size());
        assertEquals(1, memory.files().list(ScopePaths.data(memory.root(), key).getParent()).size());
        assertEquals("RTS-DATA-005", assertThrows(DataStoreException.class, () -> handle.save("stale", first)).code());
        assertEquals("two", handle.load().orElseThrow());
        StoreBatch batch = memory.store().batch(key.scope());
        DataKey other = new DataKey(key.scope(), DataKey.NO_DIMENSION, "queue", "other");
        batch.put(other, STRINGS, "batch", null);
        assertEquals(1, batch.commit().appliedCount());
        assertEquals("batch", memory.store().handle(other, STRINGS).load().orElseThrow());
        // P010 diagnostic service fills seq/atMs/session and writes only to memory.
        DiagnosticService diag = new DiagnosticService(Path.of("mem-logs"), clock, new Redactor(), memory.files(), "session-x", 2);
        diag.emit(new DiagnosticEvent(0, 0, "core", "RTS-TEST-1", Severity.INFO, null, "", Map.of("message_key", "v"), null, null));
        diag.emit(new DiagnosticEvent(0, 0, "core", "RTS-TEST-2", Severity.WARN, null, "", Map.of(), null, null));
        List<DiagnosticEvent> recorded = diag.events();
        assertEquals(2, recorded.size());
        assertEquals(1L, recorded.get(0).seq());
        assertEquals(1_500L, recorded.get(0).atMs());
        assertEquals("session-x", recorded.get(0).sessionId());
        assertEquals(2L, recorded.get(1).seq());
        DeterministicIds ids = new DeterministicIds();
        assertEquals(0L, ids.next());
        UUID zero = ids.nextUuid();
        assertEquals(new UUID(0L, 1L), zero);
        assertEquals("00000000-0000-0000-0000-000000000002", ids.nextCanonical());
        ids.reset();
        assertEquals(0L, ids.next());
        RecordingLogSink logs = new RecordingLogSink();
        logs.write(new LogRecord(1L, "core", com.gtnhrts.rts.core.log.LogLevel.INFO, "e", Map.of("a", "b"), null, null));
        assertEquals(1, logs.records().size());
        logs.clear();
        assertTrue(logs.records().isEmpty());
    }
}
