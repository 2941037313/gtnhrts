package com.gtnhrts.rts.test.core.action;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.action.AbortCause;
import com.gtnhrts.rts.core.action.ActionCodes;
import com.gtnhrts.rts.core.action.InFlightView;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.action.IntentLog;
import com.gtnhrts.rts.core.action.IntentLogException;
import com.gtnhrts.rts.core.action.IntentRecord;
import com.gtnhrts.rts.core.action.IntentRecordKind;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

final class InstructionLifecycleTest {

    private static final String KIND = "test.work";

    private static final class MemoryLog implements IntentLog {
        final List<IntentRecord> records = new ArrayList<>();
        int calls;
        int failAtCall = -1;
        RuntimeException failure;

        @Override
        public IntentRecord append(IntentRecord record) {
            calls++;
            if (calls == failAtCall) {
                throw failure;
            }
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

        List<IntentRecordKind> kinds() {
            return records.stream().map(IntentRecord::kind).toList();
        }
    }

    private static final class ScriptedHandler implements InstructionHandler {
        final String kind;
        int beginCalls;
        int tickCalls;
        int reconcileCalls;
        Function<InstructionContext, InstructionResult> onBegin;
        Function<InstructionContext, InstructionResult> onTick;

        ScriptedHandler(String kind) {
            this.kind = kind;
        }

        @Override
        public String kind() {
            return kind;
        }

        @Override
        public InstructionResult begin(InstructionContext c, Instruction i) {
            beginCalls++;
            return onBegin == null ? running(i.id(), c.tick()) : onBegin.apply(c);
        }

        @Override
        public InstructionResult tick(InstructionContext c) {
            tickCalls++;
            return onTick == null ? running(c.instructionId(), c.tick()) : onTick.apply(c);
        }

        @Override
        public InstructionResult reconcile(InstructionContext c, Instruction i) {
            reconcileCalls++;
            throw new AssertionError("lifecycle executor must not reconcile");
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

    private static InstructionResult running(InstructionId id, long tick) {
        return InstructionResult.running(id, "rts.test.running", tick);
    }

    private static InstructionResult runWithEvidence(InstructionId id, long tick, String key, String value) {
        return new InstructionResult(id, InstructionStatus.RUN, "", "rts.test.running",
                Map.of(key, value), tick);
    }

    private static InstructionResult terminal(InstructionId id, InstructionStatus status, String code,
            String key, Map<String, String> evidence, long tick) {
        return InstructionResult.terminal(id, status, code, key, evidence, tick);
    }

    private static InstructionId instructionId(int n) {
        return InstructionId.of(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", 400 + n)));
    }

    private static TaskId taskId(int n) {
        return TaskId.parse(String.format("00000000-0000-0000-0000-%012d", 500 + n));
    }

    private static Instruction instruction(int n, String kind, int timeoutTicks) {
        return new Instruction(instructionId(n), taskId(n), kind,
                new LinkedHashMap<>(Map.of("slot", "seven")), InstructionPolicy.query(timeoutTicks));
    }

    @Test
    void beginPersistsIntentAndDispatchBeforeCallingTheHandler() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(1, KIND, 10);
        Instruction other = instruction(2, KIND, 10);
        handler.onBegin = context -> {
            assertEquals(List.of(IntentRecordKind.INTENT, IntentRecordKind.DISPATCH), log.kinds());
            assertEquals(instruction.id(), context.instructionId());
            assertEquals(instruction.taskId(), context.taskId());
            assertEquals(10L, context.tick());
            assertFalse(context.cancelRequested());
            assertSame(SERVICES, context.services());
            return running(instruction.id(), context.tick());
        };
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);

        assertEquals("", executor.precheck(instruction));
        assertFalse(executor.isBusy());
        InstructionResult result = executor.begin(instruction, 7L, 10L);

        assertTrue(result.status() == InstructionStatus.RUN);
        assertEquals("rts.test.running", result.messageKey());
        assertEquals(1, handler.beginCalls);
        assertEquals(0, handler.tickCalls);
        assertEquals(List.of(IntentRecordKind.INTENT, IntentRecordKind.DISPATCH), log.kinds());
        IntentRecord intent = log.records.get(0);
        IntentRecord dispatch = log.records.get(1);
        assertEquals(1L, intent.seq());
        assertEquals(1, intent.formatVersion());
        assertEquals(instruction.id(), intent.instructionId());
        assertEquals(instruction.taskId(), intent.taskId());
        assertEquals(7L, intent.taskRevision());
        assertEquals(KIND, intent.handlerKind());
        assertEquals(instruction.args(), intent.args());
        assertEquals(instruction.policy(), intent.policy());
        assertEquals(InstructionStatus.INTENT, intent.status());
        assertEquals("", intent.code());
        assertEquals("", intent.messageKey());
        assertTrue(intent.evidence().isEmpty());
        assertEquals(10L, intent.observedAtTick());
        assertEquals(10L, intent.recordedAtTick());
        assertEquals(2L, dispatch.seq());
        assertEquals(IntentRecordKind.DISPATCH, dispatch.kind());
        assertNull(dispatch.args());
        assertNull(dispatch.policy());
        assertEquals(InstructionStatus.RUN, dispatch.status());
        assertTrue(dispatch.evidence().isEmpty());
        assertTrue(events.isEmpty());

        assertTrue(executor.isBusy());
        InFlightView view = executor.inFlight().orElseThrow();
        assertEquals(instruction.id(), view.id());
        assertEquals(instruction.taskId(), view.taskId());
        assertEquals(7L, view.taskRevision());
        assertEquals(KIND, view.handlerKind());
        assertEquals(10L, view.startedAtTick());
        assertEquals(20L, view.deadlineAtTick());
        assertFalse(view.cancelRequested());
        assertNull(view.cancelCause());
        assertFalse(view.resultPending());

        assertEquals(ActionCodes.IN_FLIGHT, executor.precheck(other));
        assertThrows(IllegalStateException.class, () -> executor.begin(other, 1L, 10L));
        assertEquals(1, handler.beginCalls);
        assertEquals(2, log.records.size());
    }

    @Test
    void runEvidenceAppendsReceiptsAndTerminalResultIsPersistedBeforeIdle() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(3, KIND, 10);
        handler.onBegin = context -> runWithEvidence(instruction.id(), context.tick(), "observed", "source");
        int[] tickIndex = {0};
        handler.onTick = context -> {
            tickIndex[0]++;
            if (tickIndex[0] == 1) {
                return runWithEvidence(instruction.id(), context.tick(), "confirmed", "6");
            }
            if (tickIndex[0] == 2) {
                return running(instruction.id(), context.tick());
            }
            return terminal(instruction.id(), InstructionStatus.COMPLETED, "", "rts.test.done",
                    Map.of("confirmed", "6"), context.tick());
        };
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);

        InstructionResult begin = executor.begin(instruction, 3L, 10L);
        assertEquals(InstructionStatus.RUN, begin.status());
        assertEquals(List.of(IntentRecordKind.INTENT, IntentRecordKind.DISPATCH,
                IntentRecordKind.RECEIPT), log.kinds());
        assertEquals(Map.of("observed", "source"), log.records.get(2).evidence());
        assertEquals(InstructionStatus.RUN, log.records.get(2).status());
        assertNull(log.records.get(2).args());

        InstructionResult receipt = executor.tick(11L);
        assertEquals(InstructionStatus.RUN, receipt.status());
        assertEquals(4, log.records.size());
        assertEquals(IntentRecordKind.RECEIPT, log.records.get(3).kind());
        assertEquals("6", log.records.get(3).evidence().get("confirmed"));

        InstructionResult quiet = executor.tick(12L);
        assertEquals(InstructionStatus.RUN, quiet.status());
        assertEquals(4, log.records.size());

        InstructionResult completed = executor.tick(13L);
        assertEquals(InstructionStatus.COMPLETED, completed.status());
        assertEquals(5, log.records.size());
        IntentRecord result = log.records.get(4);
        assertEquals(IntentRecordKind.RESULT, result.kind());
        assertEquals(InstructionStatus.COMPLETED, result.status());
        assertEquals("6", result.evidence().get("confirmed"));
        assertEquals(13L, result.observedAtTick());
        assertEquals(13L, result.recordedAtTick());
        assertFalse(executor.isBusy());
        assertTrue(executor.inFlight().isEmpty());
        assertEquals(3, handler.tickCalls);
        assertTrue(events.isEmpty());
        assertThrows(IllegalStateException.class, () -> executor.tick(14L));
    }

    @Test
    void handlerExceptionsBecomeUncertain009WithSanitizedEvidence() {
        for (boolean duringBegin : List.of(true, false)) {
            MemoryLog log = new MemoryLog();
            ScriptedHandler handler = new ScriptedHandler(KIND);
            Instruction instruction = instruction(duringBegin ? 4 : 5, KIND, 10);
            if (duringBegin) {
                handler.onBegin = context -> {
                    throw new IllegalStateException("password=raw-secret");
                };
            } else {
                handler.onBegin = context -> running(instruction.id(), context.tick());
                handler.onTick = context -> {
                    throw new IllegalArgumentException("raw-secret-token");
                };
            }
            InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
            registry.register(handler);
            List<DiagnosticEvent> events = new ArrayList<>();
            InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);
            InstructionResult result = duringBegin
                    ? executor.begin(instruction, 1L, 10L)
                    : beginThenFailTick(executor, instruction);
            assertEquals(InstructionStatus.UNCERTAIN, result.status());
            assertEquals(ActionCodes.UNCERTAIN, result.code());
            assertEquals("rts.core.action.uncertain.handlerException", result.messageKey());
            assertEquals(KIND, result.evidence().get("handlerKind"));
            assertEquals((duringBegin ? IllegalStateException.class : IllegalArgumentException.class).getName(),
                    result.evidence().get("exceptionClass"));
            assertFalse(result.evidence().toString().contains("raw-secret"));
            assertFalse(result.evidence().toString().contains("raw-secret-token"));
            assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals(ActionCodes.UNCERTAIN)
                    && e.severity() == Severity.WARN
                    && e.fields().containsKey("exception_class")
                    && !e.fields().toString().contains("raw-secret")));
            assertTrue(log.records.get(log.records.size() - 1).kind() == IntentRecordKind.RESULT);
            assertEquals(InstructionStatus.UNCERTAIN, log.records.get(log.records.size() - 1).status());
            assertFalse(executor.isBusy());
        }
    }

    private static InstructionResult beginThenFailTick(InstructionExecutor executor, Instruction instruction) {
        InstructionResult begin = executor.begin(instruction, 1L, 10L);
        assertEquals(InstructionStatus.RUN, begin.status());
        return executor.tick(11L);
    }

    @Test
    void timeoutCallsHandlerOneFinalTimeThenForcesUncertain009() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(6, KIND, 5);
        List<Boolean> cancelSeen = new ArrayList<>();
        List<Long> ticksSeen = new ArrayList<>();
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> {
            cancelSeen.add(context.cancelRequested());
            ticksSeen.add(context.tick());
            return running(instruction.id(), context.tick());
        };
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);
        executor.begin(instruction, 1L, 10L);
        assertTrue(executor.inFlight().orElseThrow().deadlineAtTick() == 15L);

        assertEquals(InstructionStatus.RUN, executor.tick(14L).status());
        InstructionResult timeout = executor.tick(15L);
        assertEquals(InstructionStatus.UNCERTAIN, timeout.status());
        assertEquals(ActionCodes.UNCERTAIN, timeout.code());
        assertEquals("rts.core.action.uncertain.timeout", timeout.messageKey());
        assertEquals("5", timeout.evidence().get("timeoutTicks"));
        assertEquals("10", timeout.evidence().get("startedAtTick"));
        assertEquals("15", timeout.evidence().get("observedAtTick"));
        assertEquals(KIND, timeout.evidence().get("handlerKind"));
        assertEquals(List.of(false, true), cancelSeen);
        assertEquals(List.of(14L, 15L), ticksSeen);
        assertEquals(2, handler.tickCalls);
        assertEquals(IntentRecordKind.RESULT, log.records.get(log.records.size() - 1).kind());
        assertEquals(InstructionStatus.UNCERTAIN, log.records.get(log.records.size() - 1).status());
        assertFalse(executor.isBusy());
        assertThrows(IllegalStateException.class, () -> executor.tick(16L));
        assertEquals(2, handler.tickCalls);
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals(ActionCodes.UNCERTAIN)
                && e.fields().get("message_key").equals("rts.core.action.uncertain.timeout")));
    }

    @Test
    void timeoutSafetyTickMayStillConfirmATerminalResultWithEvidence() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(7, KIND, 5);
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> context.tick() < 15L
                ? running(instruction.id(), context.tick())
                : terminal(instruction.id(), InstructionStatus.COMPLETED, "", "rts.test.done",
                        Map.of("readback", "clean"), context.tick());
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);
        executor.begin(instruction, 1L, 10L);
        executor.tick(14L);
        InstructionResult confirmed = executor.tick(15L);
        assertEquals(InstructionStatus.COMPLETED, confirmed.status());
        assertEquals("clean", confirmed.evidence().get("readback"));
        assertEquals(IntentRecordKind.RESULT, log.records.get(log.records.size() - 1).kind());
        assertEquals(InstructionStatus.COMPLETED, log.records.get(log.records.size() - 1).status());
        assertFalse(executor.isBusy());
        assertTrue(events.isEmpty());
        assertEquals(2, handler.tickCalls);
    }

    @Test
    void cancelIsCooperativeAndOnlyAHigherPriorityCauseReplacesTheCurrentCause() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(8, KIND, 20);
        boolean[] cancelSeen = {false};
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> {
            cancelSeen[0] = context.cancelRequested();
            return running(instruction.id(), context.tick());
        };
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });

        executor.requestCancel(AbortCause.PAUSE);
        assertFalse(executor.isBusy());
        executor.begin(instruction, 1L, 10L);
        executor.requestCancel(AbortCause.PAUSE);
        assertEquals(AbortCause.PAUSE, executor.inFlight().orElseThrow().cancelCause());
        executor.requestCancel(AbortCause.PLAYER_YIELD);
        assertEquals(AbortCause.PLAYER_YIELD, executor.inFlight().orElseThrow().cancelCause());
        executor.requestCancel(AbortCause.PAUSE);
        assertEquals(AbortCause.PLAYER_YIELD, executor.inFlight().orElseThrow().cancelCause());
        executor.requestCancel(AbortCause.EMERGENCY_STOP);
        assertEquals(AbortCause.EMERGENCY_STOP, executor.inFlight().orElseThrow().cancelCause());
        executor.requestCancel(AbortCause.TIMEOUT);
        executor.requestCancel(AbortCause.EMERGENCY_STOP);
        assertTrue(executor.inFlight().orElseThrow().cancelRequested());
        assertEquals(AbortCause.TIMEOUT, executor.inFlight().orElseThrow().cancelCause());

        InstructionResult stillRunning = executor.tick(11L);
        assertEquals(InstructionStatus.RUN, stillRunning.status());
        assertTrue(cancelSeen[0]);
        assertTrue(executor.isBusy());
        handler.onTick = context -> terminal(instruction.id(), InstructionStatus.CANCELLED, "",
                "rts.test.cancelled", Map.of("actions", "none"), context.tick());
        InstructionResult cancelled = executor.tick(12L);
        assertEquals(InstructionStatus.CANCELLED, cancelled.status());
        assertEquals("none", cancelled.evidence().get("actions"));
        assertEquals(IntentRecordKind.RESULT, log.records.get(log.records.size() - 1).kind());
        assertFalse(executor.isBusy());
        executor.requestCancel(AbortCause.TASK_CANCEL);
        assertFalse(executor.isBusy());
    }

    @Test
    void mismatchedLateResultIsDiscardedRecordedAs007AndRunContinues() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(9, KIND, 20);
        InstructionId foreign = instructionId(99);
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> terminal(foreign, InstructionStatus.COMPLETED, "", "rts.test.done",
                Map.of("from", "wrong-instruction"), context.tick());
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        List<DiagnosticEvent> events = new ArrayList<>();
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, events::add);
        executor.begin(instruction, 1L, 10L);

        InstructionResult ignored = executor.tick(11L);
        assertEquals(InstructionStatus.RUN, ignored.status());
        assertEquals(instruction.id(), ignored.instructionId());
        assertEquals(IntentRecordKind.DISPATCH, log.records.get(log.records.size() - 1).kind());
        assertEquals(2, log.records.size());
        assertTrue(executor.isBusy());
        DiagnosticEvent audit = events.stream()
                .filter(e -> e.reasonCode().equals(ActionCodes.RESULT_MISMATCH)).findFirst().orElseThrow();
        assertEquals(Severity.WARN, audit.severity());
        assertEquals(instruction.id().canonical(), audit.fields().get("expected_id"));
        assertEquals(foreign.canonical(), audit.fields().get("observed_id"));
        assertEquals("rts.core.action.result.mismatch", audit.fields().get("message_key"));

        handler.onTick = context -> terminal(instruction.id(), InstructionStatus.COMPLETED, "",
                "rts.test.done", Map.of("confirmed", "all"), context.tick());
        InstructionResult completed = executor.tick(12L);
        assertEquals(InstructionStatus.COMPLETED, completed.status());
        assertEquals(IntentRecordKind.RESULT, log.records.get(log.records.size() - 1).kind());
        assertFalse(executor.isBusy());
        assertEquals(2, handler.tickCalls);
    }

    @Test
    void beginReturningForeignInstructionIdBecomesUncertain007() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(10, KIND, 10);
        handler.onBegin = context -> terminal(instructionId(98), InstructionStatus.COMPLETED, "",
                "rts.test.done", Map.of("confirmed", "x"), context.tick());
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        InstructionResult result = executor.begin(instruction, 4L, 10L);
        assertEquals(instruction.id(), result.instructionId());
        assertEquals(InstructionStatus.UNCERTAIN, result.status());
        assertEquals(ActionCodes.RESULT_MISMATCH, result.code());
        assertEquals("rts.core.action.result.mismatch", result.messageKey());
        assertEquals("instructionIdMismatch", result.evidence().get("reason"));
        assertEquals(3, log.records.size());
        assertEquals(IntentRecordKind.RESULT, log.records.get(2).kind());
        assertEquals(InstructionStatus.UNCERTAIN, log.records.get(2).status());
        assertEquals(ActionCodes.RESULT_MISMATCH, log.records.get(2).code());
        assertFalse(executor.isBusy());
    }

    @Test
    void partialTerminalRecordsOnlyConfirmedReceiptAndNeverClaimsCompleted() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(11, KIND, 10);
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> terminal(instruction.id(), InstructionStatus.PARTIAL, "",
                "rts.test.partial", Map.of("confirmed", "6", "remaining", "4"), context.tick());
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        executor.begin(instruction, 1L, 10L);
        InstructionResult result = executor.tick(11L);
        assertEquals(InstructionStatus.PARTIAL, result.status());
        assertNotEquals(InstructionStatus.COMPLETED, result.status());
        assertEquals("6", result.evidence().get("confirmed"));
        assertEquals("4", result.evidence().get("remaining"));
        IntentRecord persisted = log.records.get(log.records.size() - 1);
        assertEquals(IntentRecordKind.RESULT, persisted.kind());
        assertEquals(InstructionStatus.PARTIAL, persisted.status());
        assertEquals("6", persisted.evidence().get("confirmed"));
        assertFalse(executor.isBusy());
    }

    @Test
    void terminalResultPersistenceFailureBuffersPendingRetriesAndPreventsNewWork() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(12, KIND, 20);
        Instruction other = instruction(13, KIND, 20);
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> terminal(instruction.id(), InstructionStatus.COMPLETED, "",
                "rts.test.done", Map.of("confirmed", "done"), context.tick());
        IntentLogException disk = new IntentLogException(ActionCodes.INTENT_LOG,
                "rts.core.action.log.append", Map.of("operation", "append"));
        log.failAtCall = 3;
        log.failure = disk;
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        executor.begin(instruction, 1L, 10L);

        IntentLogException thrown = assertThrows(IntentLogException.class, () -> executor.tick(11L));
        assertSame(disk, thrown);
        assertEquals(2, log.records.size());
        assertTrue(executor.isBusy());
        InFlightView pending = executor.inFlight().orElseThrow();
        assertTrue(pending.resultPending());
        assertEquals(ActionCodes.IN_FLIGHT, executor.precheck(other));
        assertThrows(IllegalStateException.class, () -> executor.begin(other, 1L, 11L));
        assertEquals(1, handler.tickCalls);

        InstructionResult delivered = executor.tick(12L);
        assertEquals(InstructionStatus.COMPLETED, delivered.status());
        assertEquals("done", delivered.evidence().get("confirmed"));
        assertEquals(3, log.records.size());
        assertEquals(IntentRecordKind.RESULT, log.records.get(2).kind());
        assertEquals(12L, log.records.get(2).recordedAtTick());
        assertEquals(11L, log.records.get(2).observedAtTick());
        assertEquals(1, handler.tickCalls);
        assertFalse(executor.isBusy());
        assertThrows(IllegalStateException.class, () -> executor.tick(13L));
        assertEquals(3, log.records.size());
    }

    @Test
    void duplicateInstructionIdIsRejectedBeforeAndAfterRestart() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(14, KIND, 10);
        handler.onBegin = context -> running(instruction.id(), context.tick());
        handler.onTick = context -> terminal(instruction.id(), InstructionStatus.COMPLETED, "",
                "rts.test.done", Map.of("confirmed", "one"), context.tick());
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        executor.begin(instruction, 1L, 10L);
        executor.tick(11L);
        assertEquals(ActionCodes.DUPLICATE_INSTRUCTION, executor.precheck(instruction));
        int before = log.records.size();
        assertThrows(IllegalStateException.class, () -> executor.begin(instruction, 1L, 12L));
        assertEquals(before, log.records.size());
        assertEquals(1, handler.beginCalls);

        // A fresh executor after restart sees the same ID in the durable journal.
        InstructionExecutor restarted = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        assertEquals(ActionCodes.DUPLICATE_INSTRUCTION, restarted.precheck(instruction));
        assertThrows(IllegalStateException.class, () -> restarted.begin(instruction, 1L, 13L));
        assertEquals(before, log.records.size());
        assertFalse(restarted.isBusy());
    }

    @Test
    void contextProgressMonotonicityStateSlotAndTerminalCleanupAreEnforced() {
        MemoryLog log = new MemoryLog();
        ScriptedHandler handler = new ScriptedHandler(KIND);
        Instruction instruction = instruction(15, KIND, 10);
        InstructionContext[] captured = new InstructionContext[1];
        handler.onBegin = context -> {
            captured[0] = context;
            assertNull(context.state(String.class));
            context.state("first");
            assertEquals("first", context.state(String.class));
            assertThrows(IllegalStateException.class, () -> context.state(Integer.class));
            assertThrows(IllegalArgumentException.class, () -> context.state(Integer.valueOf(42)));
            context.reportProgress(new InstructionProgress(0, 10, "rts.test.progress"));
            context.reportProgress(new InstructionProgress(5, 10, "rts.test.progress"));
            assertThrows(IllegalArgumentException.class,
                    () -> context.reportProgress(new InstructionProgress(4, 10, "rts.test.progress")));
            assertThrows(IllegalArgumentException.class,
                    () -> context.reportProgress(new InstructionProgress(11, 10, "rts.test.progress")));
            context.state((Object) null);
            assertNull(context.state(String.class));
            context.state("first");
            return running(instruction.id(), context.tick());
        };
        handler.onTick = context -> {
            assertSame(captured[0], context);
            assertEquals("first", context.state(String.class));
            context.reportProgress(new InstructionProgress(6, 10, "rts.test.progress"));
            assertThrows(IllegalArgumentException.class,
                    () -> context.reportProgress(new InstructionProgress(5, 10, "rts.test.progress")));
            context.state("second");
            assertEquals("second", context.state(String.class));
            return terminal(instruction.id(), InstructionStatus.COMPLETED, "", "rts.test.done",
                    Map.of("confirmed", "six"), context.tick());
        };
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        registry.register(handler);
        InstructionExecutor executor = new InstructionExecutor(registry, log, SERVICES, event -> {
        });
        executor.begin(instruction, 1L, 10L);
        assertEquals("first", captured[0].state(String.class));
        InstructionResult result = executor.tick(11L);
        assertEquals(InstructionStatus.COMPLETED, result.status());
        assertNull(captured[0].state(String.class));
        assertFalse(executor.isBusy());
    }
}
