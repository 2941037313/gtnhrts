package com.gtnhrts.rts.step1.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskAction;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskOutcome;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.autocore.storage.flow.FlowArgs;
import com.gtnhrts.rts.autocore.storage.flow.FlowConstraints;
import com.gtnhrts.rts.autocore.storage.flow.FlowKind;
import com.gtnhrts.rts.autocore.storage.flow.FlowRequest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Real W5/W3 seam: a craft-order-style task issues the real {@code automation.fetch} flow through
 * the real StorageFlowWiring/WindowExecutor/ledger (fake Minecraft window bridge only), then calls
 * {@code syncAfterOrderFetch} exactly like {@code CraftOrderDriver.onInstructionResult}. The stock
 * source must reflect the real transfer so the driver's next ENSURE sees the fetched items instead
 * of re-fetching the old deficit, and the order's STOCK reservation must be settled.
 */
final class OrderFetchStockSyncTest {

    private static final String ORDER_KIND = "step1.craft_order";

    @Test
    void realAutomationFetchUpdatesStockViewAndSettlesOrderReservation() {
        Step1StorageHarness h = new Step1StorageHarness();
        h.chestPut(0, 0, Step1StorageHarness.STONE, 64);
        // Make the initial stock known through the real check flow (player 0 / chest 64).
        var checkResult = h.check();
        assertTrue(checkResult.accepted(), "check command: " + checkResult);
        h.runTask(h.taskId(checkResult), 200);
        assertEquals(TaskState.COMPLETED, h.task(h.taskId(checkResult)).state());
        assertTrue(h.service().known());
        assertEquals(0, h.service().playerStock().getOrDefault(Step1StorageHarness.STONE, 0));
        assertEquals(64, h.service().storageStock().getOrDefault(Step1StorageHarness.STONE, 0));

        AtomicInteger observedPlayer = new AtomicInteger(-1);
        AtomicInteger observedStorage = new AtomicInteger(-1);
        AtomicReference<InstructionStatus> observedStatus = new AtomicReference<>();
        AtomicInteger issued = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean pendingComplete =
                new java.util.concurrent.atomic.AtomicBoolean();
        h.tasks.registerDriver(new TaskDriver() {
            private final TaskKind kind = TaskKind.of(ORDER_KIND);

            @Override public TaskKind kind() { return kind; }

            @Override public void onStart(TaskContext c) { }

            @Override public void onTick(TaskContext c) {
                if (pendingComplete.get()) {
                    // The terminal instruction result has been delivered and the executor is idle;
                    // completing here (not inside onInstructionResult) matches real drivers.
                    pendingComplete.set(false);
                    c.complete();
                    return;
                }
                if (issued.get() != 0) return;
                FlowRequest request = new FlowRequest(c.taskId().canonical() + ":fetch", FlowKind.FETCH,
                        List.of(ResourceAmount.items(Step1StorageHarness.STONE, 7)), List.of(),
                        List.of(new StorageId(h.chestId(0))), null, List.of(), List.of(),
                        FlowConstraints.defaults(FlowKind.FETCH));
                Instruction instruction = new Instruction(c.newInstructionId(), c.taskId(), "automation.fetch",
                        FlowArgs.encode(request), InstructionPolicy.world(800, true));
                if (c.requestInstruction(instruction)) issued.incrementAndGet();
            }

            @Override public void onInstructionResult(TaskContext c, InstructionResult result) {
                // Same seam call CraftOrderDriver makes before re-evaluating its deficit.
                h.service().syncAfterOrderFetch(c.taskId(), result.status(), c.tick());
                observedStatus.set(result.status());
                observedPlayer.set(h.service().playerStock().getOrDefault(Step1StorageHarness.STONE, 0));
                observedStorage.set(h.service().storageStock().getOrDefault(Step1StorageHarness.STONE, 0));
                if (result.status() == InstructionStatus.COMPLETED) pendingComplete.set(true);
                else c.fail(new com.gtnhrts.rts.api.core.TaskFailure("RTS-STEP1-010",
                        "rts.automation.step1.order.fetch_failed", Map.of(), false));
            }

            @Override public void onPause(TaskContext c) { }
            @Override public void onResume(TaskContext c) { }
            @Override public void onCancel(TaskContext c) { }
            @Override public void onRecover(TaskContext c, RecoveryReport report) { }
        });
        TaskOutcome created = h.tasks.create(new TaskSpec(TaskKind.of(ORDER_KIND),
                "rts.automation.step1.order.title", null, Map.of()));
        assertTrue(created.accepted(), "order task: " + created);
        TaskOutcome started = h.tasks.apply(created.taskId(), TaskAction.START, created.revision());
        assertTrue(started.accepted());
        h.runTask(created.taskId(), 300);
        TaskView done = h.task(created.taskId());
        assertNotNull(done);
        assertEquals(TaskState.COMPLETED, done.state(), "real fetch flow must complete: " + done
                + " status=" + observedStatus.get() + " events=" + h.events);
        assertEquals(InstructionStatus.COMPLETED, observedStatus.get());
        // The stock source was updated at the instruction result, before ENSURE would re-check.
        assertEquals(7, observedPlayer.get(), "fetched items must be visible to the order driver");
        assertEquals(57, observedStorage.get(), "chest count must reflect the real transfer");
        assertEquals(7, h.service().playerStock().getOrDefault(Step1StorageHarness.STONE, 0));
        assertEquals(57, h.service().storageStock().getOrDefault(Step1StorageHarness.STONE, 0));
        // The order's STOCK reservation (loaded by the real flow) was settled, not left LOADED.
        for (var reservation : h.ledger.reservations(created.taskId())) {
            assertEquals(0L, reservation.remaining(), "order reservation must not leak: " + reservation);
        }
    }
}
