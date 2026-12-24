package com.gtnhrts.rts.test.core.action;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.core.action.ActionCodes;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.action.IntentLog;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.action.IntentRecord;
import com.gtnhrts.rts.core.action.IntentRecordKind;
import com.gtnhrts.rts.core.action.IntentReplay;
import com.gtnhrts.rts.core.action.JournalPhase;
import com.gtnhrts.rts.core.action.ReplayedInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

final class InstructionReconcileTest {

    private static final String KIND = "test.recover";

    private static final class MemoryLog implements IntentLog {
        final List<IntentRecord> records = new ArrayList<>();

        @Override
        public IntentRecord append(IntentRecord record) {
            long seq = record.seq() == 0 ? records.size() + 1L : record.seq();
            if (seq != records.size() + 1L) {
                throw new IntentLogException(ActionCodes.INTENT_LOG, "rts.core.action.log.append");
            }
            IntentRecord assigned = new IntentRecord(record.formatVersion(), seq, record.kind(),
                    record.instructionId(), record.taskId(), record.taskRevision(), record.handlerKind(),
                    record.args(), record.policy(), record.status(), record.code(), record.messageKey(),
                    record.evidence(), record.observedAtTick(), record.recordedAtTick());
            records.add(assigned);
            return assigned;
        }

        @Override
        public List<IntentRecord> replay() {
            return List.copyOf(records);
        }
    }

    private static final class RecoveryHandler implements InstructionHandler {
        final String kind;
        int beginCalls;
        int tickCalls;
        int reconcileCalls;
        Function<InstructionContext, InstructionResult> onReconcile;

        RecoveryHandler(String kind) {
            this.kind = kind;
        }

        @Override
        public String kind() {
            return kind;
        }

        @Override
        public InstructionResult begin(InstructionContext c, Instruction i) {
            beginCalls++;
            throw new AssertionError("recovery must not call begin");
        }

        @Override
        public InstructionResult tick(InstructionContext c) {
            tickCalls++;
            throw new AssertionError("recovery must not call tick");
        }

        @Override
        public InstructionResult reconcile(InstructionContext c, Instruction i) {
            reconcileCalls++;
            return onReconcile == null ? null : onReconcile.apply(c);
        }
    }

    private static final RtsServices SERVICES = new RtsServices() {
        @Override
        public <T> Optional<T> find(Class<T> type) {
            return Optional.empty();
        }

        @Override
        public <T> T require(Class<T> type) {
            throw new IllegalStateException("missing");
        }

        @Override
        public boolean has(Class<?> type) {
            return false;
        }
    };

    private static Instruction instruction(int n) {
        return new Instruction(InstructionId.of(
                UUID.fromString(String.format("00000000-0000-0000-0000-%012d", 600 + n))),
                TaskId.parse(String.format("00000000-0000-0000-0000-%012d", 700 + n)),
                KIND, Map.of("slot", "north"), InstructionPolicy.query(20));
    }

    private static InstructionResult running(InstructionId id, long tick, String evidence) {
        return new InstructionResult(id, InstructionStatus.RUN, "", "rts.test.running",
                Map.of("confirmed", evidence), tick);
    }

    private static InstructionExecutor executor(
            MemoryLog log, RecoveryHandler handler, List<DiagnosticEvent> events) {
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        if (handler != null) {
            registry.register(handler);
        }
        return new InstructionExecutor(registry, log, SERVICES, events::add);
    }

    private static MemoryLog dispatchedLog(Instruction instruction) {
        MemoryLog log = new MemoryLog();
        IntentRecord intent = log.append(IntentRecord.intent(0L, instruction, 5L, 10L));
        log.append(IntentRecord.dispatch(0L, intent, 11L, 11L));
        return log;
    }

    @Test
    void replayClassifiesUnsentDispatchedUncertainAndTerminalWithReceipts() {
        Instruction a = instruction(1);
        Instruction b = instruction(2);
        Instruction c = instruction(3);
        Instruction d = instruction(4);
        long seq = 1L;
        List<IntentRecord> records = new ArrayList<>();
        IntentRecord ia = IntentRecord.intent(seq++, a, 3L, 10L);
        records.add(ia);
        records.add(IntentRecord.dispatch(seq++, ia, 11L, 11L));
        records.add(IntentRecord.intent(seq++, b, 2L, 9L));
        IntentRecord ic = IntentRecord.intent(seq++, c, 4L, 10L);
        records.add(ic);
        records.add(IntentRecord.dispatch(seq++, ic, 11L, 11L));
        InstructionResult receiptResult = running(c.id(), 13L, "one");
        records.add(IntentRecord.receipt(seq++, ic, receiptResult, 13L));
        InstructionResult uncertain = InstructionResult.terminal(c.id(), InstructionStatus.UNCERTAIN,
                "RTS-INT-009", "rts.test.unknown", Map.of("sent", "unknown"), 14L);
        records.add(IntentRecord.result(seq++, ic, uncertain, 14L));
        IntentRecord id = IntentRecord.intent(seq++, d, 6L, 10L);
        records.add(id);
        records.add(IntentRecord.dispatch(seq++, id, 11L, 11L));
        InstructionResult completed = InstructionResult.terminal(d.id(), InstructionStatus.COMPLETED,
                "", "rts.test.done", Map.of("readback", "ok"), 15L);
        records.add(IntentRecord.result(seq++, id, completed, 15L));

        IntentReplay replay = IntentReplay.of(records);
        assertEquals(records, replay.records());
        assertEquals(4, replay.instructions().size());
        ReplayedInstruction ra = replay.instructions().get(0);
        ReplayedInstruction rb = replay.instructions().get(1);
        ReplayedInstruction rc = replay.instructions().get(2);
        ReplayedInstruction rd = replay.instructions().get(3);
        assertEquals(a, ra.instruction());
        assertEquals(3L, ra.taskRevision());
        assertEquals(JournalPhase.DISPATCHED, ra.phase());
        assertNull(ra.lastResult());
        assertTrue(ra.receipts().isEmpty());
        assertEquals(JournalPhase.UNSENT, rb.phase());
        assertNull(rb.lastResult());
        assertEquals(JournalPhase.UNCERTAIN, rc.phase());
        assertEquals(uncertain, rc.lastResult());
        assertEquals(List.of(receiptResult), rc.receipts());
        assertEquals(JournalPhase.TERMINAL, rd.phase());
        assertEquals(completed, rd.lastResult());
        assertEquals(List.of(a.id(), c.id()), replay.unconfirmedIds());
        assertEquals(List.of(ra, rc), replay.unconfirmed());
        assertEquals(List.of(rb), replay.instructions(JournalPhase.UNSENT));
        assertEquals(List.of(rd), replay.instructions(JournalPhase.TERMINAL));
        assertThrows(UnsupportedOperationException.class, () -> replay.records().clear());
        assertThrows(UnsupportedOperationException.class, () -> ra.receipts().clear());
        assertEquals(0, IntentReplay.of(List.of()).instructions().size());
    }

    @Test
    void replayRejectsBadSequenceMissingIntentAndIllegalTransitionsAs012() {
        Instruction a = instruction(10);
        Instruction b = instruction(11);
        IntentRecord ia = IntentRecord.intent(1L, a, 1L, 10L);
        IntentRecord ia2 = IntentRecord.intent(2L, a, 1L, 10L);
        IntentRecord ida = IntentRecord.dispatch(2L, ia, 11L, 11L);
        IntentRecord idaNext = IntentRecord.dispatch(3L, ia, 12L, 12L);
        IntentRecord ib = IntentRecord.intent(2L, b, 1L, 10L);
        IntentRecord resultBeforeDispatch = IntentRecord.result(2L, ia, InstructionResult.terminal(a.id(),
                InstructionStatus.COMPLETED, "", "rts.test.done", Map.of("readback", "ok"), 12L), 12L);
        IntentRecord uncertain1 = IntentRecord.result(3L, ia, InstructionResult.terminal(a.id(),
                InstructionStatus.UNCERTAIN, "RTS-INT-009", "rts.test.unknown", Map.of("sent", "1"), 12L), 12L);
        IntentRecord uncertain2 = IntentRecord.result(4L, ia, InstructionResult.terminal(a.id(),
                InstructionStatus.UNCERTAIN, "RTS-INT-009", "rts.test.unknown", Map.of("sent", "1"), 12L), 12L);
        IntentRecord completed = IntentRecord.result(3L, ia, InstructionResult.terminal(a.id(),
                InstructionStatus.COMPLETED, "", "rts.test.done", Map.of("readback", "ok"), 12L), 12L);
        IntentRecord late = IntentRecord.result(4L, ia, InstructionResult.terminal(a.id(),
                InstructionStatus.PARTIAL, "", "rts.test.partial", Map.of("confirmed", "1"), 13L), 13L);
        IntentRecord receiptNoDispatch = IntentRecord.receipt(2L, ia, running(a.id(), 11L, "x"), 11L);
        IntentRecord wrongOwnership = new IntentRecord(1, 3L, IntentRecordKind.RESULT, a.id(), a.taskId(),
                99L, KIND, null, null, InstructionStatus.COMPLETED, "", "rts.test.done",
                Map.of("readback", "ok"), 12L, 12L);
        List<List<IntentRecord>> invalid = List.of(
                List.of(IntentRecord.intent(2L, a, 1L, 10L)),
                List.of(IntentRecord.dispatch(1L, ia, 11L, 11L)),
                List.of(ia, ia2),
                List.of(ia, ib, ida),
                List.of(ia, ida, idaNext),
                List.of(ia, receiptNoDispatch),
                List.of(ia, resultBeforeDispatch),
                List.of(ia, ida, uncertain1, uncertain2),
                List.of(ia, ida, completed, late),
                List.of(ia, ida, wrongOwnership));
        for (List<IntentRecord> records : invalid) {
            IntentLogException failure = assertThrows(IntentLogException.class,
                    () -> IntentReplay.of(records), records.toString());
            assertEquals(ActionCodes.RECONCILE_FAILED, failure.code());
            assertEquals("rts.core.action.replay.invalid", failure.messageKey());
            assertEquals("replay", failure.fields().get("operation"));
            assertNotNull(failure.fields().get("reason"));
        }
    }

    @Test
    void cancelUnsentAppendsCancelledResultWithoutCallingAnyHandler() {
        Instruction instruction = instruction(20);
        MemoryLog log = new MemoryLog();
        log.append(IntentRecord.intent(0L, instruction, 8L, 10L));
        RecoveryHandler handler = new RecoveryHandler(KIND);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = executor(log, handler, events);
        IntentReplay replay = executor.replayJournal();
        assertEquals(JournalPhase.UNSENT, replay.instructions().get(0).phase());
        ReplayedInstruction replayed = replay.instructions().get(0);

        InstructionResult cancelled = executor.cancelUnsent(replayed, 20L);
        assertEquals(InstructionStatus.CANCELLED, cancelled.status());
        assertEquals("intentOnly", cancelled.evidence().get("reason"));
        assertEquals(KIND, cancelled.evidence().get("handlerKind"));
        assertEquals(20L, cancelled.observedAtTick());
        assertEquals(2, log.records.size());
        IntentRecord persisted = log.records.get(1);
        assertEquals(IntentRecordKind.RESULT, persisted.kind());
        assertEquals(InstructionStatus.CANCELLED, persisted.status());
        assertEquals("rts.core.action.cancelled.unsent", persisted.messageKey());
        assertEquals(20L, persisted.recordedAtTick());
        assertEquals(0, handler.beginCalls);
        assertEquals(0, handler.tickCalls);
        assertEquals(0, handler.reconcileCalls);
        assertTrue(events.isEmpty());

        IntentReplay after = executor.replayJournal();
        assertEquals(JournalPhase.TERMINAL, after.instructions().get(0).phase());
        assertEquals(cancelled, after.instructions().get(0).lastResult());
        InstructionResult repeated = executor.cancelUnsent(replayed, 21L);
        assertEquals(cancelled, repeated);
        assertEquals(2, log.records.size());
        assertEquals(0, handler.beginCalls + handler.tickCalls + handler.reconcileCalls);
    }

    @Test
    void dispatchedReconcileConfirmedTerminalPersistsOnceAndNeverCallsLiveHooks() {
        Instruction instruction = instruction(21);
        MemoryLog log = dispatchedLog(instruction);
        RecoveryHandler handler = new RecoveryHandler(KIND);
        int[] seenTick = {-1};
        boolean[] cancelSeen = {true};
        handler.onReconcile = context -> {
            assertEquals(instruction.id(), context.instructionId());
            assertEquals(instruction.taskId(), context.taskId());
            assertEquals(SERVICES, context.services());
            seenTick[0] = (int) context.tick();
            cancelSeen[0] = context.cancelRequested();
            return InstructionResult.terminal(instruction.id(), InstructionStatus.COMPLETED, "",
                    "rts.test.reconciled", Map.of("readback", "formed"), context.tick());
        };
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = executor(log, handler, events);
        ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);
        assertEquals(JournalPhase.DISPATCHED, replayed.phase());

        InstructionResult result = executor.reconcile(replayed, 20L);
        assertEquals(InstructionStatus.COMPLETED, result.status());
        assertEquals("formed", result.evidence().get("readback"));
        assertEquals(20, seenTick[0]);
        assertFalse(cancelSeen[0]);
        assertEquals(1, handler.reconcileCalls);
        assertEquals(0, handler.beginCalls + handler.tickCalls);
        assertEquals(3, log.records.size());
        IntentRecord persisted = log.records.get(2);
        assertEquals(IntentRecordKind.RESULT, persisted.kind());
        assertEquals(InstructionStatus.COMPLETED, persisted.status());
        assertEquals("rts.test.reconciled", persisted.messageKey());
        assertEquals(20L, persisted.recordedAtTick());
        assertFalse(executor.isBusy());
        assertTrue(events.isEmpty());

        InstructionResult repeated = executor.reconcile(replayed, 21L);
        assertEquals(result, repeated);
        assertEquals(1, handler.reconcileCalls);
        assertEquals(3, log.records.size());
    }

    @Test
    void dispatchedReconcileRecordsValidUncertainAndThenTreatsItAsKnownUnknown() {
        Instruction instruction = instruction(22);
        MemoryLog log = dispatchedLog(instruction);
        RecoveryHandler handler = new RecoveryHandler(KIND);
        InstructionResult uncertain = InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                "RTS-INT-009", "rts.test.unknown", Map.of("sent", "unknown"), 20L);
        handler.onReconcile = context -> uncertain;
        InstructionExecutor executor = executor(log, handler, new ArrayList<>());
        ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);
        InstructionResult first = executor.reconcile(replayed, 20L);
        assertEquals(uncertain, first);
        assertEquals(3, log.records.size());
        assertEquals(IntentRecordKind.RESULT, log.records.get(2).kind());
        assertEquals(InstructionStatus.UNCERTAIN, log.records.get(2).status());
        assertEquals("RTS-INT-009", log.records.get(2).code());
        assertEquals(JournalPhase.UNCERTAIN, executor.replayJournal().instructions().get(0).phase());
        assertEquals(1, handler.reconcileCalls);
    }

    @Test
    void invalidReconcileOutcomesBecomeRecordedUncertain012ForDispatchedWork() {
        Instruction instruction = instruction(23);
        List<Function<InstructionContext, InstructionResult>> badOutcomes = new ArrayList<>(List.of(
                context -> {
                    throw new IllegalStateException("raw-secret-message");
                },
                context -> null,
                context -> InstructionResult.running(instruction.id(), "rts.test.running", context.tick()),
                context -> InstructionResult.terminal(instruction.id(), InstructionStatus.CANCELLED,
                        "", "rts.test.cancelled", Map.of(), context.tick())));
        badOutcomes.add(context -> InstructionResult.terminal(instructionIdOf(instruction, 999),
                InstructionStatus.COMPLETED, "", "rts.test.done", Map.of("readback", "ok"), context.tick()));
        for (Function<InstructionContext, InstructionResult> outcome : badOutcomes) {
            MemoryLog log = dispatchedLog(instruction);
            RecoveryHandler handler = new RecoveryHandler(KIND);
            handler.onReconcile = outcome;
            List<DiagnosticEvent> events = new ArrayList<>();
            InstructionExecutor executor = executor(log, handler, events);
            ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);
            InstructionResult result = executor.reconcile(replayed, 20L);
            assertEquals(InstructionStatus.UNCERTAIN, result.status());
            assertEquals(ActionCodes.RECONCILE_FAILED, result.code());
            assertEquals("rts.core.action.reconcile.failed", result.messageKey());
            assertEquals(KIND, result.evidence().get("handlerKind"));
            assertNotNull(result.evidence().get("reason"));
            assertFalse(result.evidence().toString().contains("raw-secret"));
            assertEquals(3, log.records.size());
            assertEquals(IntentRecordKind.RESULT, log.records.get(2).kind());
            assertEquals(InstructionStatus.UNCERTAIN, log.records.get(2).status());
            assertEquals(ActionCodes.RECONCILE_FAILED, log.records.get(2).code());
            assertEquals(20L, log.records.get(2).recordedAtTick());
            assertEquals(JournalPhase.UNCERTAIN, executor.replayJournal().instructions().get(0).phase());
            assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals(ActionCodes.RECONCILE_FAILED)
                    && !e.fields().toString().contains("raw-secret")));
            assertEquals(1, handler.reconcileCalls);
            assertEquals(0, handler.beginCalls + handler.tickCalls);
        }
    }

    private static InstructionId instructionIdOf(Instruction instruction, int n) {
        return InstructionId.of(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", 800 + n)));
    }

    @Test
    void missingHandlerDuringReconcileYieldsUncertain017() {
        Instruction instruction = instruction(24);
        MemoryLog log = dispatchedLog(instruction);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = executor(log, null, events);
        ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);
        InstructionResult result = executor.reconcile(replayed, 20L);
        assertEquals(InstructionStatus.UNCERTAIN, result.status());
        assertEquals(ActionCodes.HANDLER_REGISTRATION, result.code());
        assertEquals("rts.core.action.reconcile.handlerUnavailable", result.messageKey());
        assertEquals(KIND, result.evidence().get("handlerKind"));
        assertEquals("handlerUnavailable", result.evidence().get("reason"));
        assertEquals(3, log.records.size());
        assertEquals(ActionCodes.HANDLER_REGISTRATION, log.records.get(2).code());
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals(ActionCodes.HANDLER_REGISTRATION)
                && e.fields().get("handler_kind").equals(KIND)));
    }

    @Test
    void alreadyUncertainCanBeCorrectedOnceWithEvidenceAndIdenticalChecksDoNotAppend() {
        Instruction instruction = instruction(25);
        MemoryLog log = dispatchedLog(instruction);
        InstructionResult uncertain = InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                "RTS-INT-009", "rts.test.unknown", Map.of("sent", "unknown"), 14L);
        log.append(new IntentRecord(1, 3L, IntentRecordKind.RESULT, instruction.id(), instruction.taskId(),
                5L, KIND, null, null, uncertain.status(), uncertain.code(), uncertain.messageKey(),
                uncertain.evidence(), uncertain.observedAtTick(), 14L));
        RecoveryHandler handler = new RecoveryHandler(KIND);
        handler.onReconcile = context -> uncertain;
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = executor(log, handler, events);
        ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);
        assertEquals(JournalPhase.UNCERTAIN, replayed.phase());
        assertEquals(uncertain, replayed.lastResult());

        InstructionResult same = executor.reconcile(replayed, 20L);
        assertEquals(uncertain, same);
        assertEquals(3, log.records.size());
        assertEquals(1, handler.reconcileCalls);

        InstructionResult partial = InstructionResult.terminal(instruction.id(), InstructionStatus.PARTIAL,
                "", "rts.test.partial", Map.of("confirmed", "2"), 19L);
        handler.onReconcile = context -> partial;
        InstructionResult corrected = executor.reconcile(replayed, 20L);
        assertEquals(partial, corrected);
        assertEquals(4, log.records.size());
        IntentRecord correction = log.records.get(3);
        assertEquals(4L, correction.seq());
        assertEquals(IntentRecordKind.RESULT, correction.kind());
        assertEquals(InstructionStatus.PARTIAL, correction.status());
        assertEquals(19L, correction.observedAtTick());
        assertEquals(20L, correction.recordedAtTick());
        assertEquals(2, handler.reconcileCalls);
        assertTrue(events.isEmpty());
        assertEquals(JournalPhase.TERMINAL, executor.replayJournal().instructions().get(0).phase());

        InstructionResult afterCorrection = executor.reconcile(replayed, 21L);
        assertEquals(partial, afterCorrection);
        assertEquals(4, log.records.size());
        assertEquals(2, handler.reconcileCalls);
    }

    @Test
    void uncertainReconcileThatThrowsOrChangesUnknownRetainsOriginalLog() {
        Instruction instruction = instruction(26);
        MemoryLog log = dispatchedLog(instruction);
        InstructionResult uncertain = InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                "RTS-INT-009", "rts.test.unknown", Map.of("sent", "unknown"), 14L);
        log.append(new IntentRecord(1, 3L, IntentRecordKind.RESULT, instruction.id(), instruction.taskId(),
                5L, KIND, null, null, uncertain.status(), uncertain.code(), uncertain.messageKey(),
                uncertain.evidence(), uncertain.observedAtTick(), 14L));
        RecoveryHandler handler = new RecoveryHandler(KIND);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = executor(log, handler, events);
        ReplayedInstruction replayed = executor.replayJournal().instructions().get(0);

        handler.onReconcile = context -> {
            throw new IllegalArgumentException("stacktrace secret");
        };
        InstructionResult failure = executor.reconcile(replayed, 20L);
        assertEquals(InstructionStatus.UNCERTAIN, failure.status());
        assertEquals(ActionCodes.RECONCILE_FAILED, failure.code());
        assertEquals("handlerException", failure.evidence().get("reason"));
        assertEquals(IllegalArgumentException.class.getName(), failure.evidence().get("exceptionClass"));
        assertEquals(3, log.records.size());
        assertEquals(JournalPhase.UNCERTAIN, executor.replayJournal().instructions().get(0).phase());
        assertFalse(failure.evidence().toString().contains("secret"));
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals(ActionCodes.RECONCILE_FAILED)
                && !e.fields().toString().contains("secret")));

        InstructionResult different = InstructionResult.terminal(instruction.id(), InstructionStatus.UNCERTAIN,
                "RTS-INT-010", "rts.test.stillUnknown", Map.of("sent", "maybe"), 15L);
        handler.onReconcile = context -> different;
        InstructionResult changed = executor.reconcile(replayed, 21L);
        assertEquals(InstructionStatus.UNCERTAIN, changed.status());
        assertEquals(ActionCodes.RECONCILE_FAILED, changed.code());
        assertEquals("differentUncertain", changed.evidence().get("reason"));
        assertEquals(3, log.records.size());
        ReplayedInstruction retained = executor.replayJournal().instructions().get(0);
        assertEquals(JournalPhase.UNCERTAIN, retained.phase());
        assertEquals(uncertain, retained.lastResult());
        assertEquals(2, handler.reconcileCalls);

        handler.onReconcile = context -> uncertain;
        assertEquals(uncertain, executor.reconcile(replayed, 22L));
        assertEquals(3, log.records.size());
        assertEquals(3, handler.reconcileCalls);
    }

    @Test
    void recoveryIsRefusedWhileBusyAndRejectsWrongPhaseInputs() {
        Instruction instruction = instruction(27);
        MemoryLog log = new MemoryLog();
        RecoveryHandler handler = new RecoveryHandler(KIND);
        handler.onReconcile = context -> InstructionResult.running(instruction.id(), "rts.test.running", 0L);
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(new InstructionHandler() {
            @Override
            public String kind() {
                return KIND;
            }

            @Override
            public InstructionResult begin(InstructionContext c, Instruction i) {
                return InstructionResult.running(i.id(), "rts.test.running", c.tick());
            }

            @Override
            public InstructionResult tick(InstructionContext c) {
                return InstructionResult.running(c.instructionId(), "rts.test.running", c.tick());
            }

            @Override
            public InstructionResult reconcile(InstructionContext c, Instruction i) {
                return InstructionResult.running(i.id(), "rts.test.running", c.tick());
            }
        });
        InstructionExecutor busy = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        busy.begin(instruction, 1L, 10L);
        ReplayedInstruction dummy = new ReplayedInstruction(instruction, 1L, JournalPhase.UNSENT, null, List.of());
        assertThrows(IllegalStateException.class, () -> busy.reconcile(dummy, 11L));
        assertThrows(IllegalStateException.class, () -> busy.cancelUnsent(dummy, 11L));
        assertThrows(IllegalArgumentException.class, () -> busy.tick(-1L));
        assertTrue(log.records.stream().noneMatch(r -> r.kind() == IntentRecordKind.RESULT));

        MemoryLog sent = dispatchedLog(instruction);
        InstructionExecutor recovery = executor(sent, handler, new ArrayList<>());
        ReplayedInstruction dispatched = recovery.replayJournal().instructions().get(0);
        assertThrows(IllegalArgumentException.class, () -> recovery.cancelUnsent(dispatched, 20L));
        assertEquals(2, sent.records.size());
        assertEquals(0, handler.reconcileCalls);
    }
}
