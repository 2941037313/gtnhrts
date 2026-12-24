package com.gtnhrts.rts.test.store;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.test.store.testkit.TestCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class JournalReplayTest {
    @Test
    void batchWritesWalAndCommittedCaseIsReplayedIdempotently() throws Exception {
        var fx = DataEnvelopeChecksumTest.fixture();
        ScopeId scope = DataEnvelopeChecksumTest.SOLO;
        FileJournal journal = fx.store().journal();
        // Intent log is append-only and tolerates a torn tail line.
        journal.appendIntent(scope, "{\"intent\":1}");
        journal.appendIntent(scope, "{\"intent\":2}");
        assertEquals(2, journal.replayIntents(scope).size());
        Path intent = ScopePaths.intentLog(fx.root(), scope);
        Files.writeString(intent, Files.readString(intent) + "{\"partial\":");
        assertEquals(2, journal.replayIntents(scope).size());
        assertTrue(fx.sink().events().stream().anyMatch(e -> e.fields().get("messageKey").equals("rts.core.data.diag.intentTruncated")));
        journal.truncateIntents(scope, 1);
        assertEquals(List.of("{\"intent\":2}"), journal.replayIntents(scope));

        DataKey first = new DataKey(scope, DataKey.NO_DIMENSION, "queue", "a");
        DataKey second = new DataKey(scope, DataKey.NO_DIMENSION, "queue", "b");
        String cA = fx.store().handle(first, TestCodec.V1).save(new TestCodec.Doc("oldA", 1), null);
        String cB = fx.store().handle(second, TestCodec.V1).save(new TestCodec.Doc("oldB", 2), null);
        String writtenAt = "2026-12-23T15:20:00Z";
        byte[] nA = EnvelopeCodec.encode(TestCodec.V1, "queue", ScopeKey.of(scope).value(), new TestCodec.Doc("newA", 10), writtenAt);
        byte[] nB = EnvelopeCodec.encode(TestCodec.V1, "queue", ScopeKey.of(scope).value(), new TestCodec.Doc("newB", 20), writtenAt);
        String csA = EnvelopeCodec.decode(nA, TestCodec.V1, "queue", ScopeKey.of(scope).value()).checksum();
        String csB = EnvelopeCodec.decode(nB, TestCodec.V1, "queue", ScopeKey.of(scope).value()).checksum();
        String id = "manual-cs-1";
        List<DataKey> keys = List.of(first, second);
        Map<DataKey, String> expected = new LinkedHashMap<>();
        expected.put(first, cA);
        expected.put(second, cB);
        Path stagedDir = ScopePaths.stagedDir(fx.root(), id);
        fx.files().createDirectories(stagedDir);
        Path sA = stagedDir.resolve(DataStoreImpl.encode(fx.root().directory().relativize(ScopePaths.data(fx.root(), first)).toString().replace('\\', '/')) + ".staged");
        Path sB = stagedDir.resolve(DataStoreImpl.encode(fx.root().directory().relativize(ScopePaths.data(fx.root(), second)).toString().replace('\\', '/')) + ".staged");
        fx.files().writeNew(sA, nA);
        fx.files().writeNew(sB, nB);
        journal.begin(scope, id, keys, expected);
        journal.put(scope, id, first, csA, sA);
        journal.put(scope, id, second, csB, sB);
        List<String> lines = new ArrayList<>();
        lines.add(FileJournal.beginLine(id, keys, expected));
        lines.add(FileJournal.putLine(first, csA, sA));
        lines.add(FileJournal.putLine(second, csB, sB));
        journal.commit(scope, id, 2, FileJournal.digest(lines));
        fx.store().recoverJournal();
        assertTrue(journal.applied(scope, id), fx.sink().events().toString());
        assertEquals(new TestCodec.Doc("newA", 10), fx.store().handle(first, TestCodec.V1).load().orElseThrow());
        assertEquals(new TestCodec.Doc("newB", 20), fx.store().handle(second, TestCodec.V1).load().orElseThrow());
        fx.store().recoverJournal();
        assertEquals(new TestCodec.Doc("newA", 10), fx.store().handle(first, TestCodec.V1).load().orElseThrow());

        journal.begin(scope, "uncommitted", List.of(first), Map.of());
        fx.store().recoverJournal();
        assertFalse(fx.files().exists(ScopePaths.wal(fx.root(), scope, "uncommitted")));

        StoreBatch batch = fx.store().batch(scope);
        DataKey third = new DataKey(scope, DataKey.NO_DIMENSION, "queue", "c");
        batch.put(third, TestCodec.V1, new TestCodec.Doc("batch", 7), null);
        StoreBatch.BatchResult result = batch.commit();
        assertEquals(1, result.appliedCount());
        assertEquals(new TestCodec.Doc("batch", 7), fx.store().handle(third, TestCodec.V1).load().orElseThrow());
    }
}
