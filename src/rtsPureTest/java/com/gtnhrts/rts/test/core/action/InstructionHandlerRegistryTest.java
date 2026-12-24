package com.gtnhrts.rts.test.core.action;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionHandler;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.core.action.ActionCodes;
import com.gtnhrts.rts.core.action.InstructionExecutor;
import com.gtnhrts.rts.core.action.InstructionHandlerRegistry;
import com.gtnhrts.rts.core.action.IntentLog;
import com.gtnhrts.rts.core.action.IntentRecord;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class InstructionHandlerRegistryTest {

    private static InstructionHandler handler(String kind) {
        return new InstructionHandler() {
            @Override
            public String kind() {
                return kind;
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
        };
    }

    @Test
    void registrationIsUniqueByKindAndKeepsTheFirstHandler() {
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        InstructionHandler first = handler("sleep.tick");
        InstructionHandler second = handler("sleep.tick");
        InstructionHandler other = handler("craft.step");
        registry.register(first);
        registry.register(other);
        assertSame(first, registry.find("sleep.tick").orElseThrow());
        assertSame(other, registry.find("craft.step").orElseThrow());
        assertEquals(2, registry.size());
        assertEquals(List.of("sleep.tick", "craft.step"), List.copyOf(registry.kinds()));
        IllegalArgumentException duplicate =
                assertThrows(IllegalArgumentException.class, () -> registry.register(second));
        assertTrue(duplicate.getMessage().contains("sleep.tick"));
        assertSame(first, registry.find("sleep.tick").orElseThrow());
        assertEquals(2, registry.size());
    }

    @Test
    void emptyOrNullKindsAndNullHandlersAreRejectedWithoutMutation() {
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        assertThrows(NullPointerException.class, () -> registry.register(null));
        assertThrows(IllegalArgumentException.class, () -> registry.register(handler("")));
        assertThrows(IllegalArgumentException.class, () -> registry.register(handler(null)));
        assertEquals(0, registry.size());
        assertTrue(registry.kinds().isEmpty());
        assertTrue(registry.find(null).isEmpty());
        assertTrue(registry.find("").isEmpty());
        assertTrue(registry.find("missing.kind").isEmpty());
        registry.register(handler("ok.kind"));
        Set<String> kinds = registry.kinds();
        assertThrows(UnsupportedOperationException.class, () -> kinds.add("other.kind"));
        assertEquals(1, registry.size());
    }

    @Test
    void unregisteredKindPrecheckReturns017WithoutWritingOrBecomingBusy() {
        InstructionHandlerRegistry registry = new InstructionHandlerRegistry();
        List<IntentRecord> appended = new ArrayList<>();
        IntentLog log = new IntentLog() {
            @Override
            public IntentRecord append(IntentRecord record) {
                appended.add(record);
                return record;
            }

            @Override
            public List<IntentRecord> replay() {
                return List.of();
            }
        };
        RtsServices services = new RtsServices() {
            @Override
            public <T> Optional<T> find(Class<T> type) {
                return Optional.empty();
            }

            @Override
            public <T> T require(Class<T> type) {
                throw new IllegalStateException("missing service");
            }

            @Override
            public boolean has(Class<?> type) {
                return false;
            }
        };
        List<DiagnosticEvent> events = new ArrayList<>();
        DiagnosticSink sink = events::add;
        InstructionExecutor executor = new InstructionExecutor(registry, log, services, sink);
        Instruction instruction = new Instruction(
                InstructionId.of(UUID.fromString("00000000-0000-0000-0000-000000000301")),
                TaskId.parse("00000000-0000-0000-0000-000000000302"),
                "missing.kind", Map.of("key", "value"), InstructionPolicy.query(10));
        assertEquals(ActionCodes.HANDLER_REGISTRATION, executor.precheck(instruction));
        assertFalse(executor.isBusy());
        assertTrue(executor.inFlight().isEmpty());
        assertTrue(appended.isEmpty());
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> executor.begin(instruction, 1L, 1L));
        assertTrue(refused.getMessage().contains(ActionCodes.HANDLER_REGISTRATION));
        assertTrue(appended.isEmpty());
        assertTrue(events.isEmpty());
        assertFalse(executor.isBusy());
    }
}
