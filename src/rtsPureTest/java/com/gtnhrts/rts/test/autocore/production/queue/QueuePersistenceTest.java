package com.gtnhrts.rts.test.autocore.production.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.api.plan.QueueEntryState;
import com.gtnhrts.rts.autocore.production.queue.*;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QueuePersistenceTest {

    private static final ScopeId SCOPE = ScopeId.solo("persistence-test");

    @Test
    void encodedSchemaIsExactAndRoundTripPreservesEveryQueueField() {
        Map<String, String> pins = new LinkedHashMap<>();
        pins.put("test:stick", "test:wood");
        pins.put("test:ore", "test:iron");
        ProductionQueue original = new ProductionQueue("queue-7", SCOPE, "b", List.of(
                QueueFixtures.entry("a", "test:torch", 3, QueueEntryState.PLANNING, 0, 1, false,
                        List.of("main", "tag"), pins),
                QueueFixtures.entry("b", "test:plate", 2, QueueEntryState.EXECUTING, 1, 1, true,
                        List.of("manual"), Map.of("test:plate", "test:press")),
                QueueFixtures.entry("c", "test:stick", 5, QueueEntryState.COMPLETED, 2, 5, false,
                        List.of(), Map.of()),
                QueueFixtures.entry("d", "test:coal", 4, QueueEntryState.WAITING_MANUAL, 3, 2, false,
                        List.of(), Map.of())),
                true, false, 12);
        Json.Obj encoded = QueuePersistenceModel.encode(original);
        assertEquals(Set.of("schemaVersion", "queueId", "scope", "selectedEntryId", "running",
                "paused", "revision", "entries"), encoded.fields().keySet());
        assertEquals("queue.v1", ((Json.Str) encoded.fields().get("schemaVersion")).value());
        assertEquals(SCOPE.toString(), ((Json.Str) encoded.fields().get("scope")).value());
        Json.Arr rows = (Json.Arr) encoded.fields().get("entries");
        assertEquals(4, rows.items().size());
        assertEquals(Set.of("entryId", "targetKey", "displayKey", "count", "tags", "manualTree",
                "pins", "confirmedDone", "state", "orderIndex"),
                ((Json.Obj) rows.items().get(0)).fields().keySet());
        assertTrue(encoded.fields().keySet().stream().noneMatch(k -> k.toLowerCase().contains("plan")
                || k.toLowerCase().contains("receipt") || k.equals("stages")));
        QueuePersistenceModel.Stored stored = QueuePersistenceModel.decode(encoded, SCOPE);
        assertEquals(original, stored.queue());
        assertTrue(stored.issues().isEmpty());
        assertEquals(Map.of("test:ore", "test:iron", "test:stick", "test:wood"),
                stored.queue().entries().get(0).pins());
        assertEquals(List.of("main", "tag"), stored.queue().entries().get(0).tags());
    }

    @Test
    void malformedRowsAreSkippedWithIssuesWhileOtherRowsSurvive() {
        ProductionQueue base = new ProductionQueue("q", SCOPE, null, List.of(
                QueueFixtures.entry("good-a", "test:torch", 2, QueueEntryState.QUEUED, 0),
                QueueFixtures.entry("good-b", "test:plate", 3, QueueEntryState.COMPLETED, 1, 3,
                        false, List.of(), Map.of())), false, true, 4);
        Json.Obj encoded = QueuePersistenceModel.encode(base);
        Json.Obj goodA = (Json.Obj) ((Json.Arr) encoded.fields().get("entries")).items().get(0);
        Json.Obj goodB = (Json.Obj) ((Json.Arr) encoded.fields().get("entries")).items().get(1);
        LinkedHashMap<String, Json> badStateFields = new LinkedHashMap<>(goodA.fields());
        badStateFields.put("state", new Json.Str("NOT_A_STATE"));
        Json.Obj badState = new Json.Obj(badStateFields);
        LinkedHashMap<String, Json> badCountFields = new LinkedHashMap<>(goodA.fields());
        badCountFields.put("entryId", new Json.Str("zero-count"));
        badCountFields.put("count", new Json.Num(BigDecimal.ZERO));
        Json.Obj badCount = new Json.Obj(badCountFields);
        LinkedHashMap<String, Json> missingFieldFields = new LinkedHashMap<>(goodA.fields());
        missingFieldFields.remove("targetKey");
        Json.Obj missingField = new Json.Obj(missingFieldFields);
        LinkedHashMap<String, Json> topFields = new LinkedHashMap<>(encoded.fields());
        topFields.put("entries", new Json.Arr(List.of(goodA, badState, badCount, missingField,
                goodB)));
        QueuePersistenceModel.Stored stored = QueuePersistenceModel.decode(new Json.Obj(topFields),
                SCOPE);
        assertEquals(List.of("good-a", "good-b"),
                stored.queue().entries().stream().map(QueueEntry::entryId).toList());
        assertEquals(3, stored.issues().size());
        assertTrue(stored.issues().containsAll(List.of("bad_row:1", "bad_row:2", "bad_row:3")));
    }

    @Test
    void fileLevelSchemaScopeOrFieldCorruptionIsRejectedNotGuessed() {
        ProductionQueue queue = QueueFixtures.state(QueueFixtures.queue("q", SCOPE, null, List.of(),
                false, true, 0)).queue();
        Json.Obj encoded = QueuePersistenceModel.encode(queue);
        LinkedHashMap<String, Json> wrongSchema = new LinkedHashMap<>(encoded.fields());
        wrongSchema.put("schemaVersion", new Json.Str("queue.v99"));
        assertDecodeReason("unsupported_schema", new Json.Obj(wrongSchema), SCOPE);
        LinkedHashMap<String, Json> wrongScope = new LinkedHashMap<>(encoded.fields());
        wrongScope.put("scope", new Json.Str(ScopeId.solo("other").toString()));
        assertDecodeReason("scope_mismatch", new Json.Obj(wrongScope), SCOPE);
        LinkedHashMap<String, Json> extra = new LinkedHashMap<>(encoded.fields());
        extra.put("plan", new Json.Str("never-persisted"));
        assertDecodeReason("invalid_fields", new Json.Obj(extra), SCOPE);
        LinkedHashMap<String, Json> missing = new LinkedHashMap<>(encoded.fields());
        missing.remove("entries");
        assertDecodeReason("invalid_fields", new Json.Obj(missing), SCOPE);
        LinkedHashMap<String, Json> badRevision = new LinkedHashMap<>(encoded.fields());
        badRevision.put("revision", new Json.Num(BigDecimal.valueOf(-1)));
        assertDecodeReason("invalid_revision", new Json.Obj(badRevision), SCOPE);
        LinkedHashMap<String, Json> badEntries = new LinkedHashMap<>(encoded.fields());
        badEntries.put("entries", new Json.Str("not-an-array"));
        assertDecodeReason("invalid_entries", new Json.Obj(badEntries), SCOPE);
        assertThrows(QueuePersistenceModel.QueueDecodeException.class,
                () -> QueuePersistenceModel.decode(new Json.Str("root"), SCOPE));
    }

    @Test
    void sanitizerDegradesActiveRowsDeduplicatesSkipsBadCountsAndPausesAlways() {
        List<QueueEntry> entries = List.of(
                QueueFixtures.entry("a", "test:torch", 3, QueueEntryState.PLANNING, 0, 1, false,
                        List.of(), Map.of()),
                QueueFixtures.entry("b", "test:plate", 2, QueueEntryState.EXECUTING, 1),
                QueueFixtures.entry("c", "test:stick", 5, QueueEntryState.COMPLETED, 2, 2, false,
                        List.of(), Map.of()),
                QueueFixtures.entry("d", "test:coal", 1, QueueEntryState.QUEUED, 3),
                QueueFixtures.entry("a", "test:torch", 9, QueueEntryState.QUEUED, 4),
                QueueFixtures.entry("zero", "test:dust", 0, QueueEntryState.QUEUED, 5));
        ProductionQueue raw = QueueFixtures.queue("persisted-q", SCOPE, "a", entries, true, false, 7);
        QueueRecoverySanitizer.Recovered recovered = QueueRecoverySanitizer.sanitize(raw,
                "generated");
        ProductionQueue q = recovered.queue();
        assertEquals("persisted-q", q.queueId());
        assertEquals(SCOPE, q.scope());
        assertEquals("a", q.selectedEntryId());
        assertFalse(q.running());
        assertTrue(q.paused());
        assertEquals(7, q.revision());
        assertEquals(List.of("a", "b", "c", "d"),
                q.entries().stream().map(QueueEntry::entryId).toList());
        assertEquals(List.of(0, 1, 2, 3),
                q.entries().stream().map(QueueEntry::orderIndex).toList());
        assertEquals(QueueEntryState.WAITING_MANUAL, q.entries().get(0).state());
        assertEquals(1, q.entries().get(0).confirmedDone());
        assertEquals(QueueEntryState.WAITING_MANUAL, q.entries().get(1).state());
        assertEquals(QueueEntryState.WAITING_MANUAL, q.entries().get(2).state());
        assertEquals(QueueEntryState.QUEUED, q.entries().get(3).state());
        assertTrue(recovered.issues().containsAll(List.of("multiple_active",
                "active_downgraded:a", "active_downgraded:b", "completed_underproduced:c",
                "duplicate_entry:a", "bad_count:zero")));
    }

    @Test
    void negativeProgressClampsMissingQueueIdAndBadSelectedAreSanitizedWithIssues() {
        ProductionQueue original = new ProductionQueue("q", SCOPE, null, List.of(
                QueueFixtures.entry("a", "test:torch", 2, QueueEntryState.QUEUED, 0)), false, true, 3);
        Json.Obj encoded = QueuePersistenceModel.encode(original);
        Json.Obj row = (Json.Obj) ((Json.Arr) encoded.fields().get("entries")).items().get(0);
        LinkedHashMap<String, Json> rowFields = new LinkedHashMap<>(row.fields());
        rowFields.put("confirmedDone", new Json.Num(BigDecimal.valueOf(-3)));
        LinkedHashMap<String, Json> top = new LinkedHashMap<>(encoded.fields());
        top.put("queueId", new Json.Str(""));
        top.put("selectedEntryId", new Json.Str("missing-entry"));
        top.put("entries", new Json.Arr(List.of(new Json.Obj(rowFields))));
        QueuePersistenceModel.Stored stored = QueuePersistenceModel.decode(new Json.Obj(top), SCOPE);
        assertTrue(stored.issues().containsAll(List.of("missing_queue_id",
                "negative_confirmed_done:0")));
        assertEquals(QueuePersistenceModel.MISSING_QUEUE_ID, stored.queue().queueId());
        assertEquals(0, stored.queue().entries().get(0).confirmedDone());
        QueueRecoverySanitizer.Recovered recovered = QueueRecoverySanitizer.sanitize(stored,
                "recovered-q");
        assertEquals("recovered-q", recovered.queue().queueId());
        assertNull(recovered.queue().selectedEntryId());
        assertTrue(recovered.issues().contains("selected_cleared"));
        assertFalse(recovered.queue().running());
        assertTrue(recovered.queue().paused());
        assertEquals(3, recovered.queue().revision());
    }

    private static void assertDecodeReason(String reason, Json json, ScopeId scope) {
        QueuePersistenceModel.QueueDecodeException failure = assertThrows(
                QueuePersistenceModel.QueueDecodeException.class,
                () -> QueuePersistenceModel.decode(json, scope));
        assertEquals(reason, failure.reason());
        assertTrue(failure.getMessage().contains("RTS-EXEC-025"));
    }
}
