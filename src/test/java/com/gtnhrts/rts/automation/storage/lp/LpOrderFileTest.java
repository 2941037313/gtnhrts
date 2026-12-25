package com.gtnhrts.rts.automation.storage.lp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.CanonicalJson;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.EnvelopeCodec;
import com.gtnhrts.rts.core.store.ReadOnlyHandle;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.RecoveryResult;
import com.gtnhrts.rts.core.store.StoreBatch;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P037 file codec/store tests (boundaries 3, 4, 11): strict lp-orders persistence via DataStore. */
final class LpOrderFileTest {

    static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000036");

    static final class Fixtures {
        private Fixtures() {
        }

        static ScopeId base() {
            return ScopeId.solo("p037-test-save");
        }

        static MemoryStore memory() {
            return new MemoryStore();
        }

        static LpOrderStore lpStore(MemoryStore memory) {
            return new LpOrderStore(memory, base(), 0, PLAYER);
        }

        static LpOrderTracker.Draft draft(String item, int count, int baseline, String tableRef) {
            return new LpOrderTracker.Draft(base().worldKey(), PLAYER, item, count, baseline, tableRef);
        }

        static LpOrderRecord begin(LpOrderTracker tracker, String item, int count, int baseline, String tableRef,
                long tick) {
            LpOrderTracker.Outcome outcome = tracker.begin(draft(item, count, baseline, tableRef), tick);
            assertTrue(outcome.ok(), outcome.code());
            return outcome.record().orElseThrow();
        }
    }

    /** Minimal in-memory DataStore double using the same canonical checksum as P009. */
    static final class MemoryStore implements DataStore {
        final Map<DataKey, Object> values = new LinkedHashMap<>();
        final Map<DataKey, String> checksums = new HashMap<>();
        RuntimeException saveFailure;
        String loadFailureCode;
        int saveCalls;

        @Override
        @SuppressWarnings("unchecked")
        public <T> StoreHandle<T> handle(DataKey key, Codec<T> codec) {
            return new StoreHandle<T>() {
                @Override
                public Optional<T> load() {
                    if (loadFailureCode != null) {
                        throw new DataStoreException(loadFailureCode, "test.load");
                    }
                    return Optional.ofNullable((T) values.get(key));
                }

                @Override
                public String save(T value, String expectedChecksum) {
                    saveCalls++;
                    if (saveFailure != null) {
                        throw saveFailure;
                    }
                    String current = checksums.get(key);
                    if (!Objects.equals(expectedChecksum, current)) {
                        throw new DataStoreException(LpCodes.DATA_005, "test.conflict");
                    }
                    byte[] bytes = CanonicalJson.bytes(codec.encode(new EncodeContext(key.kind(),
                            key.scope().toString()), value));
                    String checksum = "sha256:" + EnvelopeCodec.sha256(bytes);
                    values.put(key, value);
                    checksums.put(key, checksum);
                    return checksum;
                }

                @Override
                public Backup backup(String reason) {
                    return null;
                }

                @Override
                public void delete(String expectedChecksum) {
                    if (!Objects.equals(expectedChecksum, checksums.get(key))) {
                        throw new DataStoreException(LpCodes.DATA_005, "test.conflict");
                    }
                    values.remove(key);
                    checksums.remove(key);
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public List<DataKey> list(ScopeId scope, int dimension, String kind) {
            return List.of();
        }

        @Override
        public <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec) {
            return null;
        }

        @Override
        public List<Backup> backups(DataKey key) {
            return List.of();
        }

        @Override
        public RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup) {
            return null;
        }

        @Override
        public StoreBatch batch(ScopeId scope) {
            return null;
        }

        @Override
        public void recoverJournal() {
        }
    }

    @Test
    void codecRoundTripsExactFieldsAndRejectsUnknownMissingOrWrongTypes() {
        LpOrderRecord record = new LpOrderRecord("lp_0123456789abcdef", "solo/s_test", PLAYER,
                "i:12:minecraft:iron_ingot:0:0:0", 10, 6, 100, "lp_tbl_1", LpOrderPhase.PARTIAL,
                1000L, 1004L, 1010L, "arrival-1");
        LpOrderCodec codec = new LpOrderCodec();
        assertEquals(1, codec.dataVersion());
        EncodeContext enc = new EncodeContext(LpCodes.DATA_KIND, "scope");
        DecodeContext dec = new DecodeContext(LpCodes.DATA_KIND, "scope");
        Json encoded = codec.encode(enc, record);
        assertEquals(record, codec.decode(dec, encoded));
        Json.Obj obj = (Json.Obj) encoded;
        assertEquals(13, obj.fields().size());
        assertThrows(DataCodecException.class, () -> codec.decode(new DecodeContext("other", "scope"), encoded));
        Map<String, Json> unknown = new LinkedHashMap<>(obj.fields());
        unknown.put("extra", new Json.Str("x"));
        DataCodecException extra = assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(unknown)));
        assertEquals("extra", extra.fieldPath());
        Map<String, Json> missing = new LinkedHashMap<>(obj.fields());
        missing.remove("remaining");
        DataCodecException miss = assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(missing)));
        assertEquals("remaining", miss.fieldPath());
        Map<String, Json> wrong = new LinkedHashMap<>(obj.fields());
        wrong.put("remaining", new Json.Str("6"));
        assertThrows(DataCodecException.class, () -> codec.decode(dec, new Json.Obj(wrong)));
        Map<String, Json> fractional = new LinkedHashMap<>(obj.fields());
        fractional.put("remaining", new Json.Num(new java.math.BigDecimal("6.5")));
        assertThrows(DataCodecException.class, () -> codec.decode(dec, new Json.Obj(fractional)));
        Map<String, Json> badPhase = new LinkedHashMap<>(obj.fields());
        badPhase.put("phase", new Json.Str("CANCELLED"));
        assertThrows(DataCodecException.class, () -> codec.decode(dec, new Json.Obj(badPhase)));
        assertThrows(DataCodecException.class, () -> codec.decode(dec, new Json.Str("not-object")));
        assertThrows(IllegalArgumentException.class, () -> new LpOrderRecord("bad id!", "solo/s_test", PLAYER,
                "item", 10, 5, 100, "tbl", LpOrderPhase.PARTIAL, 1, 2, 3, ""));
    }

    @Test
    void beginRecordsAtomicallyBeforeAnySendAndDuplicateDraftNeverOverwrites() {
        MemoryStore memory = Fixtures.memory();
        LpOrderStore store = Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        LpOrderRecord first = Fixtures.begin(tracker, "item:iron", 10, 100, "tbl:1", 5L);
        assertEquals(LpOrderPhase.RECORDED, first.phase());
        assertEquals(10, first.remaining());
        assertEquals(100, first.baselineObserved());
        assertEquals(5L, first.createdAtTick());
        assertEquals(-1L, first.submittedAtTick());
        assertTrue(first.outstanding());
        assertEquals(1, memory.saveCalls);
        assertEquals(Optional.of(first), store.load(first.orderId()));
        DataKey key = store.dataKey(first.orderId());
        assertEquals(LpCodes.DATA_KIND, key.kind());
        assertEquals(0, key.dimension());
        assertEquals(com.gtnhrts.rts.api.data.ScopeKind.PLAYER, key.scope().kind());
        assertEquals(PLAYER, key.scope().playerId());
        assertEquals(Fixtures.base().worldKey(), key.scope().worldKey());

        // Repeating the same draft maps to the same stable id and conflicts instead of overwriting.
        LpOrderTracker.Outcome duplicate = tracker.begin(Fixtures.draft("item:iron", 10, 100, "tbl:1"), 99L);
        assertFalse(duplicate.ok());
        assertEquals(LpCodes.DATA_005, duplicate.code());
        assertTrue(duplicate.record().isEmpty());
        assertEquals(Optional.of(first), store.load(first.orderId()));
        assertEquals(1, memory.saveCalls);
        // Different draft intent yields a different stable id.
        LpOrderRecord other = Fixtures.begin(tracker, "item:gold", 10, 100, "tbl:1", 6L);
        assertFalse(first.orderId().equals(other.orderId()));
    }

    @Test
    void failedWritesLeaveNoRecordOrPartialUpdateAndCasConflictIsReported() {
        MemoryStore memory = Fixtures.memory();
        LpOrderStore store = Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        memory.saveFailure = new DataStoreException(LpCodes.DATA_004, "disk.full");
        LpOrderTracker.Outcome failed = tracker.begin(Fixtures.draft("item:iron", 10, 100, "tbl:1"), 5L);
        assertFalse(failed.ok());
        assertEquals(LpCodes.DATA_004, failed.code());
        assertTrue(failed.record().isEmpty());
        assertTrue(memory.values.isEmpty(), "no half order is left on disk failure");
        memory.saveFailure = null;

        LpOrderRecord recorded = Fixtures.begin(tracker, "item:iron", 10, 100, "tbl:1", 5L);
        // A direct CAS save with a stale expected checksum must be rejected and not overwrite.
        memory.saveFailure = null;
        LpOrderRecord tampered = new LpOrderRecord(recorded.orderId(), recorded.worldKey(), recorded.playerId(),
                recorded.itemKey(), 10, 10, 100, "tbl:1", LpOrderPhase.AWAITING, 5L, 6L, 5L, "");
        assertThrows(DataStoreException.class, () -> store.save(tampered, "sha256:stale"));
        assertEquals(Optional.of(recorded), store.load(recorded.orderId()));
        assertEquals(recorded.orderId(), store.dataKey(recorded.orderId()).name());
        assertThrows(IllegalArgumentException.class, () -> store.dataKey("../escape"));
        assertThrows(DataStoreException.class, () -> store.save(new LpOrderRecord(recorded.orderId(),
                "other/world", PLAYER, recorded.itemKey(), 10, 10, 100, "tbl:1", LpOrderPhase.RECORDED, 5L, -1L,
                5L, ""), null));
    }

    @Test
    void corruptOrTooNewStoreLoadsFailClosedAndAreNeverOverwritten() {
        for (String code : List.of(LpCodes.DATA_001, LpCodes.DATA_002, LpCodes.DATA_003)) {
            MemoryStore memory = Fixtures.memory();
            LpOrderStore store = Fixtures.lpStore(memory);
            LpOrderTracker tracker = new LpOrderTracker(store);
            memory.loadFailureCode = code;
            LpOrderTracker.Outcome begin = tracker.begin(Fixtures.draft("item:iron", 3, 1, "tbl:1"), 1L);
            assertFalse(begin.ok());
            assertEquals(code, begin.code());
            assertEquals(0, memory.saveCalls, "corrupt/too-new key is not overwritten by begin");
            LpOrderTracker.Outcome recover = tracker.recover("lp_doesnotmatter", new LpRecoveryCheck(10L, true, true,
                    true, true));
            assertFalse(recover.ok());
            assertEquals(code, recover.code());
            assertEquals(0, memory.saveCalls);
        }
        MemoryStore memory = Fixtures.memory();
        LpOrderStore store = Fixtures.lpStore(memory);
        LpOrderTracker tracker = new LpOrderTracker(store);
        memory.loadFailureCode = LpCodes.DATA_005;
        LpOrderTracker.Outcome conflict = tracker.recover("lp_x", new LpRecoveryCheck(1L, true, true, true, true));
        assertEquals(LpCodes.DATA_005, conflict.code());
        assertEquals(0, memory.saveCalls);
    }
}
