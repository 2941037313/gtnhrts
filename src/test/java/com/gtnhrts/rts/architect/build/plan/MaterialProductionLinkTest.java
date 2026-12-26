package com.gtnhrts.rts.architect.build.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.StagePolicy;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class MaterialProductionLinkTest {
    private static final ItemKey IRON = P089TestFixtures.IRON;

    private static WorkOrder create(BuildWorkOrderService service, FakeRuntime runtime, String orderId,
            String planId, int cost) {
        runtime.stock.clear();
        return service.create(P089TestFixtures.context(orderId, runtime.plan, StagePolicy.defaults()));
    }

    private static MaterialProductionLinker.MaterialProductionBlockedException blocked(Runnable action) {
        return assertThrows(MaterialProductionLinker.MaterialProductionBlockedException.class, action::run);
    }

    @Test
    void missingBindingBlocks033WithoutCreatingChildTaskOrClaim() {
        FakeRuntime runtime = new FakeRuntime(P089TestFixtures.singlePlan("p-bind", 7L, 2));
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger);
        WorkOrder order = create(service, runtime, "order-bind", "p-bind", 2);
        assertEquals(1, order.productionNeeds().size());
        MaterialProductionLinker.MaterialProductionBlockedException failure =
                blocked(() -> service.ensureProduction("order-bind"));
        assertEquals("RTS-BLD-033", failure.code());
        assertEquals("binding-missing", failure.detail());
        assertTrue(failure.claims().isEmpty());
        assertEquals(1, tasks.createCalls, "only the build task exists; no production child was created");
        assertEquals(1, tasks.records.size());
        assertEquals(0, ledger.createClaimCalls);
        assertTrue(ledger.claims.isEmpty());
        assertTrue(service.claimsOf("order-bind").isEmpty());
        assertEquals(0, tasks.startCalls);
    }

    @Test
    void ensureProductionCreatesOneChildAndPendingClaimIdempotently() {
        FakeRuntime runtime = new FakeRuntime(P089TestFixtures.singlePlan("p-link", 7L, 2));
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder order = create(service, runtime, "order-link", "p-link", 2);
        List<SupplyClaim> first = service.ensureProduction("order-link");
        assertEquals(1, first.size());
        SupplyClaim claim = first.get(0);
        assertEquals(ClaimState.PENDING, claim.state());
        assertEquals(order.taskId(), claim.parentTaskId());
        assertEquals(IRON, claim.key());
        assertEquals(2L, claim.amount());
        assertEquals(0L, claim.deliveredAmount());
        assertEquals(0L, claim.consumedAmount());
        assertEquals(1, ledger.createClaimCalls);
        assertEquals(0, ledger.deliverClaimCalls);
        assertEquals(0, ledger.consumeClaimCalls);
        assertEquals(2, tasks.createCalls, "one build task plus one production child");
        assertEquals(2, tasks.records.size());
        FakeTasks.Rec child = tasks.records.get(claim.childTaskId());
        assertNotNull(child);
        assertEquals(TaskState.READY, child.state);
        assertEquals(order.taskId(), child.spec.parent());
        assertEquals(binding.taskKind(), child.spec.kind());
        assertEquals(binding.titleKey(), child.spec.titleKey());
        assertEquals("test:recipe", child.spec.params().get("recipe"));
        assertEquals("order-link", child.spec.params().get("orderId"));
        assertEquals(IRON.canonical(), child.spec.params().get("materialKey"));
        assertEquals("2", child.spec.params().get("materialAmount"));
        assertEquals(IRON.canonical(), child.spec.params().get("goalKey"));
        assertEquals("2", child.spec.params().get("goalAmount"));
        assertTrue(service.find(order.orderId()).isPresent());
        assertEquals(1, binding.calls);

        List<SupplyClaim> second = service.ensureProduction("order-link");
        assertEquals(first, second);
        assertEquals(1, ledger.createClaimCalls, "repeated ensure does not create another claim");
        assertEquals(2, tasks.createCalls, "repeated ensure does not create another child task");
        assertEquals(1, binding.calls);
        assertEquals(1, ledger.claims.size());
    }

    @Test
    void onlyAvailableDeliveredAmountCanBeConsumedOncePerDelivery() {
        FakeRuntime runtime = new FakeRuntime(P089TestFixtures.singlePlan("p-consume", 7L, 4));
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder order = create(service, runtime, "order-consume", "p-consume", 4);
        SupplyClaim pending = service.ensureProduction("order-consume").get(0);
        assertEquals(ClaimState.PENDING, pending.state());
        assertTrue(service.consumeClaims("order-consume", List.of(IRON)).isEmpty());
        assertEquals(0, ledger.consumeClaimCalls, "PENDING claim is not stock and cannot be consumed");
        ledger.deliverClaim(pending.claimId(), 2L, FakeClaimsLedger.STORAGE, 60L);
        assertEquals(ClaimState.AVAILABLE, ledger.findClaim(pending.claimId()).orElseThrow().state());
        List<SupplyClaim> consumedPart = service.consumeClaims("order-consume", List.of(IRON));
        assertEquals(1, consumedPart.size());
        SupplyClaim partial = consumedPart.get(0);
        assertEquals(ClaimState.AVAILABLE, partial.state());
        assertEquals(2L, partial.consumedAmount());
        assertEquals(0L, partial.deliveredAmount());
        assertEquals(1, ledger.consumeClaimCalls);
        assertTrue(service.consumeClaims("order-consume", List.of(IRON)).isEmpty(), "no delivered amount remains");
        assertEquals(1, ledger.consumeClaimCalls);
        List<SupplyClaim> afterConsumeEnsure = service.ensureProduction("order-consume");
        assertEquals(1, afterConsumeEnsure.size());
        assertEquals(1, ledger.createClaimCalls, "ensure never reopens/duplicates after a consumed partial delivery");
        assertEquals(2, tasks.createCalls, "one build plus one production child only");
        ledger.deliverClaim(pending.claimId(), 2L, FakeClaimsLedger.STORAGE, 70L);
        List<SupplyClaim> consumedRest = service.consumeClaims("order-consume", List.of(IRON));
        assertEquals(1, consumedRest.size());
        assertEquals(ClaimState.CONSUMED, consumedRest.get(0).state());
        assertEquals(4L, consumedRest.get(0).consumedAmount());
        assertEquals(2, ledger.consumeClaimCalls);
        assertTrue(service.consumeClaims("order-consume", List.of(IRON)).isEmpty());
        assertEquals(2, ledger.consumeClaimCalls);
        assertEquals(1, service.ensureProduction("order-consume").size());
        assertEquals(1, ledger.createClaimCalls, "CONSUMED claim is not replayed");
        assertEquals(2, tasks.createCalls, "no extra child after CONSUMED");
    }

    @Test
    void failedClaimOrStartCompensatesChildAndNeverLeavesHalfLink() {
        FakeRuntime runtime = new FakeRuntime(P089TestFixtures.singlePlan("p-comp", 7L, 2));
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder order = create(service, runtime, "order-comp", "p-comp", 2);
        ledger.failNextCreateClaim = true;
        MaterialProductionLinker.MaterialProductionBlockedException claimFailure =
                blocked(() -> service.ensureProduction("order-comp"));
        assertEquals("child-start-or-claim-failed", claimFailure.detail());
        assertEquals(1, ledger.createClaimCalls);
        assertTrue(ledger.claims.isEmpty(), "claim creation failure leaves no claim");
        assertEquals(2, tasks.createCalls);
        assertEquals(2, tasks.records.size());
        TaskId child = tasks.records.keySet().stream().filter(id -> !id.equals(order.taskId())).findFirst().orElseThrow();
        assertEquals(TaskState.CANCELLED, tasks.records.get(child).state, "failed claim compensated child");
        List<SupplyClaim> recovered = service.ensureProduction("order-comp");
        assertEquals(1, recovered.size());
        assertEquals(ClaimState.PENDING, recovered.get(0).state());
        assertEquals(3, tasks.createCalls, "one fresh child after compensation");

        WorkOrder startOrder = create(service, runtime, "order-start", "p-start", 2);
        tasks.failNextStart = true;
        MaterialProductionLinker.MaterialProductionBlockedException startFailure =
                blocked(() -> service.ensureProduction("order-start"));
        assertEquals("child-start-or-claim-failed", startFailure.detail());
        List<SupplyClaim> startClaims = service.claimsOf("order-start");
        assertEquals(1, startClaims.size());
        assertEquals(ClaimState.RELEASED, startClaims.get(0).state(), "START failure releases the new claim");
        assertEquals(0L, startClaims.get(0).deliveredAmount());
        TaskId startChild = startClaims.get(0).childTaskId();
        assertEquals(TaskState.CANCELLED, tasks.records.get(startChild).state, "START failure cancels child");
        List<SupplyClaim> reopened = service.ensureProduction("order-start");
        assertEquals(2, reopened.size());
        assertEquals(1, reopened.stream().filter(c -> c.state() == ClaimState.PENDING).count());
        assertEquals(1, reopened.stream().filter(c -> c.state() == ClaimState.RELEASED).count());
        assertEquals(6, tasks.createCalls, "build+failure+recovered, then second build+failure+reopened");
        assertNotEquals(startChild, reopened.stream().filter(c -> c.state() == ClaimState.PENDING)
                .findFirst().orElseThrow().childTaskId());
    }

    @Test
    void failedChildReopensAndReleaseNeverRetractsDeliveredOrConsumedAmounts() {
        FakeRuntime runtime = new FakeRuntime(P089TestFixtures.singlePlan("p-reopen", 7L, 2));
        FakeTasks tasks = new FakeTasks();
        FakeClaimsLedger ledger = new FakeClaimsLedger();
        TestProductionBinding binding = new TestProductionBinding();
        BuildWorkOrderService service = new BuildWorkOrderService(runtime, tasks, ledger, binding);
        WorkOrder order = create(service, runtime, "order-reopen", "p-reopen", 2);
        SupplyClaim original = service.ensureProduction("order-reopen").get(0);
        TaskId originalChild = original.childTaskId();
        tasks.failTask(originalChild);
        List<SupplyClaim> reopened = service.ensureProduction("order-reopen");
        assertEquals(2, reopened.size());
        assertEquals(ClaimState.RELEASED, reopened.stream().filter(c -> c.claimId().equals(original.claimId()))
                .findFirst().orElseThrow().state());
        SupplyClaim fresh = reopened.stream().filter(c -> c.state() == ClaimState.PENDING).findFirst().orElseThrow();
        assertNotEquals(original.claimId(), fresh.claimId());
        assertNotEquals(originalChild, fresh.childTaskId());
        assertEquals(TaskState.READY, tasks.records.get(fresh.childTaskId()).state);
        assertEquals(TaskState.FAILED, tasks.records.get(originalChild).state, "terminal failed child stays untouched");
        assertEquals(3, tasks.createCalls, "build + failed child + reopened child");

        WorkOrder releaseOrder = create(service, runtime, "order-release", "p-release", 2);
        SupplyClaim releaseClaim = service.ensureProduction("order-release").get(0);
        List<SupplyClaim> released = service.releaseClaims("order-release", "rts.test.cancel");
        assertEquals(1, released.size());
        assertEquals(ClaimState.RELEASED, released.get(0).state());
        assertEquals(TaskState.CANCELLED, tasks.records.get(releaseClaim.childTaskId()).state);
        assertTrue(service.releaseClaims("order-release", "rts.test.cancel").isEmpty());
        assertEquals(ClaimState.RELEASED, ledger.findClaim(releaseClaim.claimId()).orElseThrow().state());

        WorkOrder deliveredOrder = create(service, runtime, "order-delivered", "p-delivered", 2);
        SupplyClaim deliveredClaim = service.ensureProduction("order-delivered").get(0);
        ledger.deliverClaim(deliveredClaim.claimId(), 1L, FakeClaimsLedger.STORAGE, 80L);
        assertTrue(service.releaseClaims("order-delivered", "rts.test.cancel").isEmpty(),
                "delivered claim is not retracted by release");
        assertEquals(ClaimState.AVAILABLE, deliveredClaimState(ledger, deliveredClaim.claimId()));
        assertEquals(TaskState.READY, tasks.records.get(deliveredClaim.childTaskId()).state);
        List<SupplyClaim> consumed = service.consumeClaims("order-delivered", List.of(IRON));
        assertEquals(1, consumed.size());
        assertEquals(1L, consumed.get(0).consumedAmount());
        assertTrue(service.releaseClaims("order-delivered", "rts.test.cancel").isEmpty(),
                "already consumed amount/claim is not revoked or replayed");
        assertEquals(ClaimState.AVAILABLE, deliveredClaimState(ledger, deliveredClaim.claimId()));
        assertEquals(TaskState.READY, tasks.records.get(deliveredClaim.childTaskId()).state);
    }

    private static ClaimState deliveredClaimState(FakeClaimsLedger ledger,
            com.gtnhrts.rts.api.ledger.ReservationId id) {
        return ledger.findClaim(id).orElseThrow().state();
    }
}
