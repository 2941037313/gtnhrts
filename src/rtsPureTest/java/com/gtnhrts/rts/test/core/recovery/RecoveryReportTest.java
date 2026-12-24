package com.gtnhrts.rts.test.core.recovery;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.core.recovery.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RecoveryReportTest {
    @Test
    void emptyRecoveryCompletesWithEmptyReportAndPersistsDoneRecord() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(RecoveryPhase.DONE, result.phase());
        assertEquals("", result.code());
        assertEquals("", result.messageKey());
        assertEquals(10L, result.report().observedAtTick());
        assertTrue(result.report().tasksToPause().isEmpty());
        assertTrue(result.report().tasksNeedingAttention().isEmpty());
        assertTrue(result.report().unconfirmedInstructions().isEmpty());
        assertTrue(result.report().diagnosticCodes().isEmpty());
        assertTrue(result.outcomes().isEmpty());
        assertTrue(result.fields().isEmpty());
        assertTrue(h.coordinator.completed());
        assertTrue(h.coordinator.gate().allowsAutoRun());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(2, h.store.saves);
        assertEquals(RecoveryPhase.DONE, h.store.record.phase());
        assertTrue(h.store.record.completed());
        assertSame(result, h.coordinator.lastResult());
        assertSame(result, h.coordinator.recover());
        assertEquals(2, h.store.saves);
    }

    @Test
    void codecRoundTripsAndRejectsUnknownMissingAndWrongVersionFields() {
        RecoveryRecordCodec codec = new RecoveryRecordCodec();
        TaskId taskId = TaskId.parse("00000000-0000-0000-0000-000000000101");
        InstructionId instructionId = InstructionId.parse("00000000-0000-0000-0000-000000000202");
        RecoveryRecord record = new RecoveryRecord(1, 12L, 8L, RecoveryPhase.APPLY_TASKS, false,
                List.of(new RecoveryTaskOutcome(taskId, RecoveryTaskOutcome.Disposition.NEEDS_ATTENTION)),
                List.of(instructionId), List.of("RTS-CORE-012", "RTS-CORE-009"));
        EncodeContext encode = new EncodeContext("recovery", "player");
        DecodeContext decode = new DecodeContext("recovery", "player");
        Json encoded = codec.encode(encode, record);
        assertEquals(record, codec.decode(decode, encoded));
        assertEquals(1, codec.dataVersion());
        Map<String, Json> fields = new LinkedHashMap<>(((Json.Obj) encoded).fields());
        fields.put("unknown", new Json.Str("x"));
        assertThrows(DataCodecException.class, () -> codec.decode(decode, new Json.Obj(fields)));
        fields.remove("unknown");
        fields.remove("phase");
        assertThrows(DataCodecException.class, () -> codec.decode(decode, new Json.Obj(fields)));
        Map<String, Json> wrong = new LinkedHashMap<>(((Json.Obj) encoded).fields());
        wrong.put("formatVersion", new Json.Num(java.math.BigDecimal.valueOf(2L)));
        assertThrows(DataCodecException.class, () -> codec.decode(decode, new Json.Obj(wrong)));
    }

    @Test
    void unconfirmedInstructionsForTerminalAndMissingTasksRemainReportedWithoutResurrection() {
        RecoverySequenceTest.Harness h = new RecoverySequenceTest.Harness();
        TaskId terminal = h.port.add(TaskState.COMPLETED, 6L);
        TaskId missing = TaskId.parse("00000000-0000-0000-0000-000000000999");
        TaskId live = h.port.add(TaskState.READY, 2L);
        h.handler.byTask.put(terminal, InstructionStatus.UNCERTAIN);
        h.handler.byTask.put(missing, InstructionStatus.UNCERTAIN);
        InstructionId terminalInstruction = h.seedUncertain(terminal);
        InstructionId missingInstruction = h.seedUncertain(missing);
        RecoveryResult result = h.coordinator.recover();
        assertTrue(result.completed());
        assertEquals(List.of(terminalInstruction, missingInstruction),
                result.report().unconfirmedInstructions());
        assertTrue(result.report().tasksToPause().contains(live));
        assertFalse(result.report().tasksNeedingAttention().contains(terminal));
        assertFalse(result.report().tasksNeedingAttention().contains(missing));
        assertEquals(TaskState.COMPLETED, h.port.get(terminal).state());
        assertEquals(6L, h.port.get(terminal).revision());
        assertTrue(h.port.find(missing).isEmpty());
        assertEquals(TaskState.PAUSED, h.port.get(live).state());
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-002"));
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-012"));
        assertTrue(result.report().diagnosticCodes().contains("RTS-CORE-009"));
        assertEquals(List.of(terminalInstruction, missingInstruction),
                h.store.record.unconfirmedInstructions());
    }
}
