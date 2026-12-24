package com.gtnhrts.rts.test.core.action;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.action.ActionCodes;
import com.gtnhrts.rts.core.action.IntentCodec;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.action.IntentRecord;
import com.gtnhrts.rts.core.action.IntentRecordKind;
import com.gtnhrts.rts.core.action.JournalIntentLog;
import com.gtnhrts.rts.core.store.Journal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class InstructionIntentLogTest {

    private static final UUID INSTRUCTION_UUID = UUID.fromString("00000000-0000-0000-0000-000000000401");
    private static final InstructionId ID = InstructionId.of(INSTRUCTION_UUID);
    private static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000402");
    private static final String KIND = "test.work";
    private static final InstructionPolicy POLICY = InstructionPolicy.world(25, false);

    private static IntentRecord intentRecord(long seq) {
        Instruction instruction = new Instruction(ID, TASK, KIND,
                new LinkedHashMap<>(Map.of("z", "last", "a", "first")), POLICY);
        return IntentRecord.intent(seq, instruction, 7L, 10L);
    }

    private static final class StubJournal implements Journal {
        final List<String> lines = new ArrayList<>();
        boolean failAppend;
        boolean failReplay;
        int appendCalls;

        @Override
        public void begin(ScopeId scope, String changeSetId, List<DataKey> keys, Map<DataKey, String> expected) {
        }

        @Override
        public void put(ScopeId scope, String changeSetId, DataKey key, String newChecksum, Path stagedFile) {
        }

        @Override
        public void commit(ScopeId scope, String changeSetId, int count, String digest) {
        }

        @Override
        public boolean applied(ScopeId scope, String changeSetId) {
            return false;
        }

        @Override
        public List<String> unapplied(ScopeId scope) {
            return List.of();
        }

        @Override
        public void prune(ScopeId scope, int keep) {
        }

        @Override
        public void appendIntent(ScopeId scope, String jsonLine) {
            appendCalls++;
            if (failAppend) {
                throw new IllegalStateException("secret disk /home/private/path");
            }
            lines.add(jsonLine);
        }

        @Override
        public List<String> replayIntents(ScopeId scope) {
            if (failReplay) {
                throw new IllegalStateException("secret replay failure");
            }
            return List.copyOf(lines);
        }

        @Override
        public void truncateIntents(ScopeId scope, long keepFromIndex) {
        }
    }

    @Test
    void factoriesPopulateFrozenFieldsAndDefensiveCopies() {
        IntentRecord intent = intentRecord(0L);
        assertEquals(1, intent.formatVersion());
        assertEquals(0L, intent.seq());
        assertEquals(IntentRecordKind.INTENT, intent.kind());
        assertEquals(ID, intent.instructionId());
        assertEquals(TASK, intent.taskId());
        assertEquals(7L, intent.taskRevision());
        assertEquals(KIND, intent.handlerKind());
        assertEquals(Map.of("a", "first", "z", "last"), intent.args());
        assertEquals(POLICY, intent.policy());
        assertEquals(InstructionStatus.INTENT, intent.status());
        assertEquals("", intent.code());
        assertEquals("", intent.messageKey());
        assertTrue(intent.evidence().isEmpty());
        assertEquals(ID, intent.toInstruction().id());
        assertThrows(UnsupportedOperationException.class, () -> intent.args().put("x", "y"));

        IntentRecord dispatch = IntentRecord.dispatch(0L, intent, 11L, 11L);
        assertEquals(IntentRecordKind.DISPATCH, dispatch.kind());
        assertEquals(InstructionStatus.RUN, dispatch.status());
        assertNull(dispatch.args());
        assertNull(dispatch.policy());
        assertEquals(11L, dispatch.observedAtTick());

        InstructionResult running = new InstructionResult(ID, InstructionStatus.RUN, "",
                "rts.test.running", new LinkedHashMap<>(Map.of("z", "9", "a", "1")), 12L);
        IntentRecord receipt = IntentRecord.receipt(0L, intent, running, 12L);
        assertEquals(IntentRecordKind.RECEIPT, receipt.kind());
        assertEquals(InstructionStatus.RUN, receipt.status());
        assertEquals("rts.test.running", receipt.messageKey());
        assertEquals(running, receipt.toInstructionResult());

        InstructionResult failed = InstructionResult.terminal(ID, InstructionStatus.FAILED,
                "RTS-INT-008", "rts.test.failed", Map.of("z", "2", "a", "1"), 13L);
        IntentRecord result = IntentRecord.result(0L, intent, failed, 13L);
        assertEquals(IntentRecordKind.RESULT, result.kind());
        assertEquals(InstructionStatus.FAILED, result.status());
        assertEquals("RTS-INT-008", result.code());
        assertEquals("rts.test.failed", result.messageKey());
        assertEquals(13L, result.recordedAtTick());
        assertEquals(failed, result.toInstructionResult());
        assertThrows(IllegalStateException.class, intent::toInstructionResult);
        assertThrows(IllegalStateException.class, dispatch::toInstruction);
    }

    @Test
    void recordValidationBoundsEvidenceMapsAndKindSpecificPayloads() {
        IntentRecord intent = intentRecord(0L);
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(2, 1L, IntentRecordKind.INTENT,
                ID, TASK, 1L, KIND, Map.of(), POLICY, InstructionStatus.INTENT, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.INTENT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.INTENT, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.DISPATCH,
                ID, TASK, 1L, KIND, Map.of(), null, InstructionStatus.RUN, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.DISPATCH,
                ID, TASK, 1L, KIND, null, POLICY, InstructionStatus.RUN, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.RUN, "", "", Map.of("a", "b"), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.COMPLETED, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.FAILED, "bad", "rts.test.failed",
                Map.of("a", "b"), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.FAILED, "RTS-INT-008", "failure",
                Map.of("a", "b"), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RECEIPT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.RUN, "", "rts.test.running",
                Map.of(), 1L, 1L));

        Map<String, String> many = new LinkedHashMap<>();
        for (int i = 0; i < 33; i++) {
            many.put("k" + i, "v" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.COMPLETED, "", "",
                many, 1L, 1L));
        Map<String, String> longKey = new LinkedHashMap<>();
        longKey.put("k".repeat(65), "value");
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.COMPLETED, "", "",
                longKey, 1L, 1L));
        Map<String, String> longValue = new LinkedHashMap<>();
        longValue.put("key", "v".repeat(513));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.RESULT,
                ID, TASK, 1L, KIND, null, null, InstructionStatus.COMPLETED, "", "",
                longValue, 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.INTENT,
                ID, TASK, 1L, KIND, Map.of("", "v"), POLICY, InstructionStatus.INTENT, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, 1L, IntentRecordKind.INTENT,
                ID, TASK, 1L, KIND, Map.of("k", ""), POLICY, InstructionStatus.INTENT, "", "", Map.of(), 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> new IntentRecord(1, -1L, IntentRecordKind.INTENT,
                ID, TASK, 1L, KIND, Map.of(), POLICY, InstructionStatus.INTENT, "", "", Map.of(), 1L, 1L));
        IntentRecord dispatch = IntentRecord.dispatch(0L, intent, 2L, 2L);
        assertThrows(IllegalArgumentException.class, () -> IntentRecord.receipt(0L, dispatch, new InstructionResult(
                ID, InstructionStatus.RUN, "", "rts.test.running", Map.of("a", "b"), 2L), 2L));
    }

    @Test
    void codecIsDeterministicRoundTripsEveryKindAndSortsMapKeys() {
        IntentCodec codec = new IntentCodec();
        IntentRecord intent = intentRecord(0L);
        String intentJson = codec.encode(intent);
        assertTrue(intentJson.contains("\"args\":{\"a\":\"first\",\"z\":\"last\"}"));
        assertEquals(intent, codec.decode(intentJson));
        assertEquals(intentJson, codec.encode(codec.decode(intentJson)));
        assertTrue(intentJson.contains("\"policy\":{\"cancelOnYield\":false,\"timeoutTicks\":25,\"worldMutating\":true}"));
        assertTrue(intentJson.contains("\"args\":{\"a\":\"first\",\"z\":\"last\"}"));

        IntentRecord dispatch = IntentRecord.dispatch(0L, intent, 11L, 11L);
        assertEquals(dispatch, codec.decode(codec.encode(dispatch)));
        InstructionResult running = new InstructionResult(ID, InstructionStatus.RUN, "",
                "rts.test.running", new LinkedHashMap<>(Map.of("z", "9", "a", "1")), 12L);
        IntentRecord receipt = IntentRecord.receipt(0L, intent, running, 12L);
        String receiptJson = codec.encode(receipt);
        assertTrue(receiptJson.contains("\"evidence\":{\"a\":\"1\",\"z\":\"9\"}"));
        assertEquals(receipt, codec.decode(receiptJson));
        InstructionResult failed = InstructionResult.terminal(ID, InstructionStatus.FAILED,
                "RTS-INT-008", "rts.test.failed", Map.of("z", "2", "a", "1"), 13L);
        IntentRecord result = IntentRecord.result(0L, intent, failed, 13L);
        String resultJson = codec.encode(result);
        assertTrue(resultJson.contains("\"evidence\":{\"a\":\"1\",\"z\":\"2\"}"));
        assertEquals(result, codec.decode(resultJson));
        assertEquals(resultJson, codec.encode(codec.decode(resultJson)));
        assertTrue(resultJson.startsWith("{\"formatVersion\":1,\"seq\":0,\"kind\":\"RESULT\","));
    }

    @Test
    void codecRejectsUnknownMissingMalformedAndWrongTypedFieldsAs016() {
        IntentCodec codec = new IntentCodec();
        String valid = codec.encode(intentRecord(0L));
        List<String> badInputs = List.of(
                "{",
                "[]",
                valid.substring(0, valid.length() - 1) + ",\"extra\":1}",
                valid.replace("\"seq\":0", "\"seq\":\"0\""),
                valid.replace("\"seq\":0", "\"seq\":1.5"),
                valid.replace("\"formatVersion\":1", "\"formatVersion\":2"),
                valid.replace("\"kind\":\"INTENT\"", "\"kind\":\"BOGUS\""),
                valid.replace(ID.canonical(), "not-a-uuid"),
                valid.replace("\"status\":\"INTENT\"", "\"status\":\"RUN\""),
                valid.replace(",\"recordedAtTick\":10", ""));
        for (String bad : badInputs) {
            IntentLogException failure = assertThrows(IntentLogException.class, () -> codec.decode(bad), bad);
            assertEquals(ActionCodes.INTENT_LOG, failure.code());
            assertEquals("rts.core.action.log.decode", failure.messageKey());
            assertEquals("decode", failure.fields().get("operation"));
            assertFalse(failure.fields().get("reason").isEmpty());
        }
        assertThrows(IntentLogException.class, () -> codec.decode(null));
        assertThrows(NullPointerException.class, () -> codec.encode(null));
    }

    @Test
    void journalIntentLogAllocatesStrictSequenceAndReplaysInOrder() {
        StubJournal journal = new StubJournal();
        ScopeId scope = ScopeId.solo("save-a");
        JournalIntentLog log = new JournalIntentLog(journal, scope);
        IntentRecord base = intentRecord(0L);
        IntentRecord intent = log.append(base);
        assertEquals(1L, intent.seq());
        IntentRecord dispatch = log.append(IntentRecord.dispatch(0L, intent, 11L, 11L));
        assertEquals(2L, dispatch.seq());
        InstructionResult running = new InstructionResult(ID, InstructionStatus.RUN, "",
                "rts.test.running", Map.of("confirmed", "1"), 12L);
        IntentRecord receipt = log.append(IntentRecord.receipt(0L, intent, running, 12L));
        assertEquals(3L, receipt.seq());
        InstructionResult done = InstructionResult.terminal(ID, InstructionStatus.COMPLETED, "",
                "rts.test.done", Map.of("confirmed", "all"), 13L);
        IntentRecord result = log.append(IntentRecord.result(0L, intent, done, 13L));
        assertEquals(4L, result.seq());
        assertEquals(List.of(intent, dispatch, receipt, result), log.replay());
        assertEquals(4, journal.lines.size());
        assertEquals(new IntentCodec().encode(result), journal.lines.get(3));
        IntentRecord explicit = log.append(IntentRecord.dispatch(5L, intent, 14L, 14L));
        assertEquals(5L, explicit.seq());
        IntentLogException rejected = assertThrows(IntentLogException.class,
                () -> log.append(IntentRecord.dispatch(3L, intent, 15L, 15L)));
        assertEquals(ActionCodes.INTENT_LOG, rejected.code());
        assertEquals(5, journal.lines.size());
        assertEquals(5, log.replay().size());
    }

    @Test
    void journalFailuresAndCorruptLinesBecome016WithoutOverwritingLines() {
        StubJournal journal = new StubJournal();
        ScopeId scope = ScopeId.solo("save-a");
        JournalIntentLog log = new JournalIntentLog(journal, scope);
        IntentRecord intent = log.append(intentRecord(0L));
        int linesBefore = journal.lines.size();
        journal.failAppend = true;
        IntentLogException appendFailure = assertThrows(IntentLogException.class,
                () -> log.append(IntentRecord.dispatch(0L, intent, 11L, 11L)));
        assertEquals(ActionCodes.INTENT_LOG, appendFailure.code());
        assertEquals("rts.core.action.log.append", appendFailure.messageKey());
        assertEquals("append", appendFailure.fields().get("operation"));
        assertEquals("IllegalStateException", appendFailure.fields().get("cause"));
        assertNotNull(appendFailure.getCause());
        assertFalse(appendFailure.fields().toString().contains("secret"));
        assertFalse(appendFailure.getMessage().contains("secret"));
        assertEquals(linesBefore, journal.lines.size());
        assertEquals(List.of(intent), log.replay());

        journal.failAppend = false;
        journal.failReplay = true;
        IntentLogException replayFailure = assertThrows(IntentLogException.class, log::replay);
        assertEquals(ActionCodes.INTENT_LOG, replayFailure.code());
        assertEquals("replay", replayFailure.fields().get("operation"));
        assertEquals("IllegalStateException", replayFailure.fields().get("cause"));
        assertFalse(replayFailure.fields().toString().contains("secret"));
        journal.failReplay = false;

        journal.lines.add("{corrupt");
        IntentLogException corrupt = assertThrows(IntentLogException.class, log::replay);
        assertEquals(ActionCodes.INTENT_LOG, corrupt.code());
        assertEquals("rts.core.action.log.decode", corrupt.messageKey());
        assertEquals(linesBefore + 1, journal.lines.size());
        assertEquals("{corrupt", journal.lines.get(journal.lines.size() - 1));
    }

    @Test
    void intentLogExceptionCarriesStableCodeMessageKeyAndImmutableFields() {
        LinkedHashMap<String, String> fields = new LinkedHashMap<>();
        fields.put("operation", "append");
        fields.put("reason", "io");
        IntentLogException failure = new IntentLogException(ActionCodes.RECONCILE_FAILED,
                "rts.core.action.test", fields);
        assertEquals("RTS-CORE-012", failure.code());
        assertEquals("rts.core.action.test", failure.messageKey());
        assertEquals(Map.of("operation", "append", "reason", "io"), failure.fields());
        fields.put("reason", "changed");
        assertEquals("io", failure.fields().get("reason"));
        assertThrows(UnsupportedOperationException.class, () -> failure.fields().put("x", "y"));
        assertThrows(IllegalArgumentException.class,
                () -> new IntentLogException("RTS-CORE-007", "rts.core.action.bad"));
    }
}
