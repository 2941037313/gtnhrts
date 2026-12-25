package com.gtnhrts.rts.test.api.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.*;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** C05 §2 execution-side public API types: shapes, field order, immutability, validation and ports. */
final class ProductionApiContractTest {

    private static final Map<String, List<String>> RECORDS = new LinkedHashMap<>();
    static {
        RECORDS.put("ProductionQueue", List.of("queueId", "scope", "selectedEntryId", "entries", "running", "paused", "revision"));
        RECORDS.put("QueueEntry", List.of("entryId", "targetKey", "displayKey", "count", "tags", "manualTree", "pins", "confirmedDone", "state", "orderIndex"));
        RECORDS.put("ProductionOrder", List.of("orderId", "taskId", "entryId", "scope", "targetKey", "targetCount", "confirmedProduced", "state", "planGeneration", "baselineRef", "openedTick"));
        RECORDS.put("StageRun", List.of("stageIndex", "planStageId", "planGeneration", "state", "assignedStation", "deviation", "machineRun", "receipts", "retryCount"));
        RECORDS.put("MachineRun", List.of("runId", "stationId", "recipeRef", "batches", "phase", "claims", "outputOwner", "expectedOutputs", "receivedOutputs", "receivedExtras", "startedTick"));
        RECORDS.put("PlanDeviation", List.of("fromStation", "toStation", "reasonCode", "tick"));
        RECORDS.put("OutputOwner", List.of("orderId", "stageIndex", "claimId"));
        RECORDS.put("Receipt", List.of("receiptId", "kind", "key", "expected", "observed", "status", "sourceRef", "observedTick", "evidence"));
        RECORDS.put("OutputPolicy", List.of("main", "guaranteedExtras", "chancedExtras", "tailings", "releaseRequiresEmptyPorts", "maxLocalTopUps", "maxOrderReplans"));
        RECORDS.put("SharedGroup", List.of("groupId", "kind", "memberStations", "ports", "capacity", "fluidKeyOrNull", "recipeRef"));
        RECORDS.put("PortClaim", List.of("claimId", "orderId", "stageIndex", "groupId", "ports", "kind", "state", "acquiredTick"));
        RECORDS.put("LineBinding", List.of("lineId", "name", "mode", "enabled", "dimension", "machinePos", "inPort", "outPort", "recipeRef", "passiveOutputKeys", "version"));
        RECORDS.put("ExternalIoBinding", List.of("bindingId", "lineId", "role", "portPos", "baseline", "observedAt"));
        RECORDS.put("PassiveLine", List.of("lineId", "recipeRef", "outputKeys", "predictable"));
        RECORDS.put("Ae2Request", List.of("requestId", "orderId", "stageId", "continuationOf", "kind", "gridIdentity", "terminalRef", "key", "requested", "confirmed", "state", "submittedTick", "evidence"));
        RECORDS.put("LpOrder", List.of("orderId", "worldKey", "playerKey", "itemKey", "remaining", "tablePos", "state", "createdAtTick", "lastConfirmedTick", "orderFileRef"));
        RECORDS.put("ToolJob", List.of("toolId", "operation", "partKeys", "stationRef", "state", "receipts"));
        RECORDS.put("CancelReport", List.of("releasedClaims", "inFlightUnconfirmed", "machineLeftovers", "outstandingOrders", "recoveryRequired"));
        RECORDS.put("DispatchDecision", List.of("stationId", "waitRequired", "reasonCode"));
        RECORDS.put("CollectionResult", List.of("complete", "receipts", "blockerCode"));
    }

    private static final Map<String, List<String>> ENUMS = new LinkedHashMap<>();
    static {
        ENUMS.put("QueueEntryState", List.of("QUEUED", "PLANNING", "EXECUTING", "WAITING_MANUAL", "COMPLETED", "FAILED", "CANCELLED"));
        ENUMS.put("OrderState", List.of("PLANNING", "READY", "RUNNING", "WAITING", "PAUSED", "NEEDS_ATTENTION", "RECOVERING", "COMPLETED", "FAILED", "CANCELLED"));
        ENUMS.put("StageState", List.of("PENDING", "READY", "CLAIMED", "LOADING", "CONFIGURING", "STARTING", "WAITING", "COLLECTING", "DRAINING", "RELEASING", "DONE", "FAILED", "CANCELLED"));
        ENUMS.put("MachinePhase", List.of("PREPARE", "LOAD", "CONFIGURE", "START", "WAIT", "COLLECT", "DRAIN", "RELEASE", "DONE", "FAILED"));
        ENUMS.put("ReceiptKind", List.of("WITHDRAW", "DEPOSIT", "LOAD", "CONFIGURE", "START", "COLLECT", "RETURN", "DRAIN", "RELEASE"));
        ENUMS.put("ReceiptStatus", List.of("CONFIRMED", "PARTIAL", "UNCONFIRMED", "FAILED", "STALE"));
        ENUMS.put("OutputDisposition", List.of("COLLECT_AND_COUNT", "COLLECT_OBSERVED", "LEAVE_EXPLICIT"));
        ENUMS.put("TailingsDisposition", List.of("RETURN_TO_SOURCE", "STORE_TO_OUTPUT", "LEAVE_CONFIRMED"));
        ENUMS.put("SharedKind", List.of("INPUT_ITEM", "INPUT_FLUID", "OUTPUT_ITEM", "OUTPUT_FLUID", "SHARED_TANK", "ENERGY"));
        ENUMS.put("ClaimKind", List.of("LOAD", "RUN", "COLLECT", "TOPUP"));
        ENUMS.put("ClaimState", List.of("RESERVED", "HELD", "RELEASING", "RELEASED"));
        ENUMS.put("LineMode", List.of("PROXY", "BLACK_BOX", "PASSIVE"));
        ENUMS.put("IoRole", List.of("INPUT", "OUTPUT", "PASSIVE_OUTPUT"));
        ENUMS.put("Ae2RequestKind", List.of("WITHDRAW_EXISTING", "CRAFT_REQUEST"));
        ENUMS.put("Ae2RequestState", List.of("DRAFT", "RECORDED", "SUBMITTED", "AWAITING", "PARTIAL", "CONFIRMED", "TIMEOUT", "STORAGE_UNAVAILABLE", "PERMISSION_DENIED", "WINDOW_INTERRUPTED", "FAILED"));
        ENUMS.put("LpOrderState", List.of("RECORDED", "SUBMITTED", "AWAITING", "PARTIAL", "FULFILLED", "TIMEOUT", "WINDOW_INTERRUPTED", "STALE"));
        ENUMS.put("ToolOperation", List.of("INSPECT", "REPLACE_PART", "BUILD_NEW"));
        ENUMS.put("ToolJobState", List.of("PLANNED", "AT_STATION", "EXECUTING", "VERIFY_OUTPUT", "DONE", "FAILED"));
    }

    private static Class<?> type(String simpleName) throws ClassNotFoundException {
        return Class.forName("com.gtnhrts.rts.api.plan." + simpleName);
    }

    private static Class<?> plan(String simpleName) throws ClassNotFoundException {
        return type(simpleName);
    }

    @Test
    void allC05ExecutionRecordsEnumsAndPortsExistWithExactNamesAndFieldOrder() throws Exception {
        for (Map.Entry<String, List<String>> entry : RECORDS.entrySet()) {
            Class<?> clazz = type(entry.getKey());
            assertTrue(clazz.isRecord(), entry.getKey());
            assertEquals("com.gtnhrts.rts.api.plan", clazz.getPackage().getName(), entry.getKey());
            List<String> components = new ArrayList<>();
            for (RecordComponent component : clazz.getRecordComponents()) {
                components.add(component.getName());
            }
            assertEquals(entry.getValue(), components, entry.getKey());
        }
        for (Map.Entry<String, List<String>> entry : ENUMS.entrySet()) {
            Class<?> clazz = type(entry.getKey());
            assertTrue(clazz.isEnum(), entry.getKey());
            List<String> names = new ArrayList<>();
            for (Object constant : clazz.getEnumConstants()) {
                names.add(((Enum<?>) constant).name());
            }
            assertEquals(entry.getValue(), names, entry.getKey());
        }

        assertMethod("QueueService", "snapshot", ProductionQueue.class, ScopeId.class);
        assertMethod("QueueService", "enqueue", QueueEntry.class, ScopeId.class, String.class, int.class, boolean.class,
                Map.class, boolean.class, CancelToken.class);
        assertMethod("QueueService", "setCount", boolean.class, ScopeId.class, String.class, int.class);
        assertMethod("QueueService", "removeEntry", boolean.class, ScopeId.class, String.class);
        assertMethod("QueueService", "setRunning", void.class, ScopeId.class, boolean.class);
        assertMethod("QueueService", "startEntry", void.class, ScopeId.class, String.class);
        assertMethod("ProductionDriver", "tick", void.class, String.class);
        assertMethod("ProductionDriver", "pause", void.class, String.class);
        assertMethod("ProductionDriver", "resume", void.class, String.class);
        assertMethod("ProductionDriver", "emergencyStop", void.class, String.class);
        assertMethod("ProductionDriver", "cancel", CancelReport.class, String.class);
        assertMethod("PortScheduler", "tryAcquire", Optional.class, String.class, int.class, String.class, Set.class,
                ClaimKind.class);
        assertMethod("PortScheduler", "beginRelease", void.class, String.class);
        assertMethod("PortScheduler", "confirmReleased", void.class, String.class);
        assertMethod("MachineRunPort", "dispatch", DispatchDecision.class, StageRun.class, Set.class, Map.class, long.class);
        assertMethod("MachineRunPort", "collect", CollectionResult.class, MachineRun.class, OutputPolicy.class);
        assertMethod("Ae2Port", "submit", Ae2Request.class, Ae2Request.class);
        assertMethod("Ae2Port", "poll", Ae2Request.class, String.class);
        assertMethod("LpPort", "submit", LpOrder.class, LpOrder.class);
        assertMethod("LpPort", "poll", LpOrder.class, String.class);
        for (String port : List.of("QueueService", "ProductionDriver", "PortScheduler", "MachineRunPort", "Ae2Port",
                "LpPort")) {
            assertTrue(type(port).isInterface(), port);
        }
    }

    private static void assertMethod(String owner, String name, Class<?> returnType, Class<?>... parameters) throws Exception {
        Class<?> clazz = type(owner);
        assertTrue(clazz.isInterface(), owner);
        Method method = clazz.getMethod(name, parameters);
        assertEquals(returnType, method.getReturnType(), owner + "." + name);
        assertEquals(parameters.length, method.getParameterCount(), owner + "." + name);
        assertEquals(false, method.isDefault(), owner + "." + name + " must be an abstract port method");
    }

    private static QueueEntry entry() {
        return new QueueEntry("e1", "item:gear", "item:gear", 2, new ArrayList<>(List.of("tag")), false,
                new HashMap<>(Map.of("pin", "recipe")), 0, QueueEntryState.QUEUED, 0);
    }

    private static Receipt receipt() {
        return new Receipt("r1", ReceiptKind.LOAD, "item:gear", 2, 1, ReceiptStatus.PARTIAL, "source:1", 4L, "observed");
    }

    private static MachineRun run() {
        return new MachineRun("run1", "station1", "recipe:1", 2, MachinePhase.LOAD, new ArrayList<>(List.of()),
                new OutputOwner("order1", 0, "claim1"), new HashMap<>(Map.of("item:out", 2)),
                new HashMap<>(Map.of("item:out", 1)), new HashMap<>(Map.of("item:extra", 1)), 7L);
    }

    @Test
    void collectionsAreDefensiveCopiesAndRejectMutationAndNullElements() {
        List<String> tags = new ArrayList<>(List.of("tag"));
        Map<String, String> pins = new HashMap<>(Map.of("pin", "recipe"));
        QueueEntry entry = new QueueEntry("e1", "item:gear", "item:gear", 2, tags, false, pins, 0, QueueEntryState.QUEUED, 0);
        tags.add("later");
        pins.put("later", "x");
        assertEquals(List.of("tag"), entry.tags());
        assertEquals(Map.of("pin", "recipe"), entry.pins());
        assertThrows(UnsupportedOperationException.class, () -> entry.tags().add("x"));
        assertThrows(UnsupportedOperationException.class, () -> entry.pins().put("x", "y"));

        List<QueueEntry> entries = new ArrayList<>(List.of(entry));
        ProductionQueue queue = new ProductionQueue("q1", nullScope(), null, entries, false, false, 0L);
        entries.clear();
        assertEquals(1, queue.entries().size());
        assertThrows(UnsupportedOperationException.class, () -> queue.entries().clear());
        assertThrows(NullPointerException.class, () -> new QueueEntry("e", "t", "d", 1, List.of((String) null), false,
                Map.of(), 0, QueueEntryState.QUEUED, 0));
        assertThrows(NullPointerException.class, () -> new QueueEntry("e", "t", "d", 1, List.of(), false,
                java.util.Collections.singletonMap(null, "v"), 0, QueueEntryState.QUEUED, 0));

        Set<String> members = new HashSet<>(Set.of("s1"));
        Set<String> ports = new HashSet<>(Set.of("p1"));
        SharedGroup group = new SharedGroup("g1", SharedKind.INPUT_ITEM, members, ports, 8, null, "recipe:1");
        members.add("s2");
        ports.add("p2");
        assertEquals(Set.of("s1"), group.memberStations());
        assertEquals(Set.of("p1"), group.ports());
        assertThrows(UnsupportedOperationException.class, () -> group.memberStations().add("s2"));

        Map<String, Integer> expected = new HashMap<>(Map.of("item:out", 2));
        MachineRun run = new MachineRun("run1", "station1", "recipe:1", 2, MachinePhase.LOAD, new ArrayList<>(),
                new OutputOwner("order1", 0, "claim1"), expected, Map.of(), Map.of(), 7L);
        expected.put("later", 9);
        assertEquals(Map.of("item:out", 2), run.expectedOutputs());
        assertThrows(UnsupportedOperationException.class, () -> run.expectedOutputs().put("x", 1));
        assertThrows(UnsupportedOperationException.class, () -> run.claims().add(null));

        List<String> released = new ArrayList<>(List.of("claim1"));
        CancelReport report = new CancelReport(released, List.of(), List.of(), List.of("order2"), true);
        released.clear();
        assertEquals(List.of("claim1"), report.releasedClaims());
        assertTrue(report.recoveryRequired());
        assertThrows(UnsupportedOperationException.class, () -> report.outstandingOrders().add("x"));
    }

    private static com.gtnhrts.rts.api.data.ScopeId nullScope() {
        return com.gtnhrts.rts.api.data.ScopeId.global();
    }

    @Test
    void representativeNonNullNonNegativeAndConsistencyValidation() {
        assertThrows(IllegalArgumentException.class, () -> new QueueEntry("e", "t", "d", -1, List.of(), false,
                Map.of(), 0, QueueEntryState.QUEUED, 0));
        assertThrows(IllegalArgumentException.class, () -> new QueueEntry(" ", "t", "d", 1, List.of(), false,
                Map.of(), 0, QueueEntryState.QUEUED, 0));
        assertThrows(NullPointerException.class, () -> new QueueEntry("e", "t", "d", 1, null, false,
                Map.of(), 0, QueueEntryState.QUEUED, 0));
        assertThrows(NullPointerException.class, () -> new QueueEntry("e", "t", "d", 1, List.of(), false,
                Map.of(), 0, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new ProductionQueue("q", nullScope(), " ", List.of(), false, false, 0));
        assertThrows(IllegalArgumentException.class, () -> new ProductionQueue("q", nullScope(), null, List.of(), false, false, -1));
        assertThrows(IllegalArgumentException.class, () -> new ProductionOrder("o", "t", "e", nullScope(), "item:x", -1, 0,
                OrderState.PLANNING, 0, "base", 0));
        assertThrows(IllegalArgumentException.class, () -> new StageRun(-1, "s", 0, StageState.READY, Optional.empty(),
                Optional.empty(), Optional.empty(), List.of(), 0));
        assertThrows(NullPointerException.class, () -> new StageRun(0, "s", 0, StageState.READY, null,
                Optional.empty(), Optional.empty(), List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new MachineRun("r", "s", "recipe", -1, MachinePhase.LOAD,
                List.of(), new OutputOwner("o", 0, "c"), Map.of(), Map.of(), Map.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new MachineRun("r", "s", "recipe", 1, MachinePhase.LOAD,
                List.of(), new OutputOwner("o", 0, "c"), Map.of("x", -1), Map.of(), Map.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new Receipt("r", ReceiptKind.LOAD, "k", 1, -1,
                ReceiptStatus.FAILED, "src", 0, "e"));
        assertThrows(NullPointerException.class, () -> new Receipt("r", null, "k", 1, 1,
                ReceiptStatus.CONFIRMED, "src", 0, "e"));
        assertThrows(IllegalArgumentException.class, () -> new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_OBSERVED,
                TailingsDisposition.RETURN_TO_SOURCE, true, -1, 0));
        assertThrows(NullPointerException.class, () -> new OutputPolicy(null, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, TailingsDisposition.RETURN_TO_SOURCE, true, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SharedGroup("g", SharedKind.ENERGY, Set.of(), Set.of(),
                -1, null, ""));
        assertThrows(IllegalArgumentException.class, () -> new SharedGroup("g", SharedKind.SHARED_TANK, Set.of(), Set.of(),
                1, " ", "r"));
        assertThrows(IllegalArgumentException.class, () -> new LineBinding("l", "n", LineMode.PROXY, true, 0,
                new GridPos(0, 0, 0), new GridPos(0, 0, 1), new GridPos(0, 0, 2), "recipe", List.of(), -1));
        assertThrows(NullPointerException.class, () -> new LineBinding("l", "n", LineMode.PROXY, true, 0,
                null, new GridPos(0, 0, 1), new GridPos(0, 0, 2), "recipe", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> new PassiveLine("line", "recipe", List.of("a"), true));
        assertFalse(new PassiveLine("line", "recipe", List.of("a"), false).predictable());
        assertThrows(IllegalArgumentException.class, () -> new Ae2Request("r", "o", "s", null, Ae2RequestKind.WITHDRAW_EXISTING,
                "grid", "terminal", "item:a", 2, 3, Ae2RequestState.DRAFT, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new Ae2Request("r", "o", "s", " ", Ae2RequestKind.WITHDRAW_EXISTING,
                "grid", "terminal", "item:a", 2, 1, Ae2RequestState.DRAFT, 0, ""));
        assertThrows(IllegalArgumentException.class, () -> new LpOrder("o", "w", "p", "item:a", -1,
                new GridPos(0, 0, 0), LpOrderState.RECORDED, 0, 0, "file"));
        assertThrows(NullPointerException.class, () -> new LpOrder("o", "w", "p", "item:a", 1,
                null, LpOrderState.RECORDED, 0, 0, "file"));
        assertThrows(IllegalArgumentException.class, () -> new Receipt("r", ReceiptKind.LOAD, "k", 0, 0,
                ReceiptStatus.CONFIRMED, "src", -1, "e"));
        assertThrows(NullPointerException.class, () -> new DispatchDecision(null, true, ""));
    }

    @Test
    void nullOptionalAndNullCollectionSemanticsAreExplicit() {
        // Optional fields are required containers; their payload may be empty.
        StageRun stage = new StageRun(0, "stage-1", 1, StageState.PENDING, Optional.empty(), Optional.empty(),
                Optional.empty(), List.of(), 0);
        assertTrue(stage.assignedStation().isEmpty());
        DispatchDecision wait = new DispatchDecision(Optional.empty(), true, "RTS-EXEC-005");
        assertFalse(wait.stationId().isPresent());
        assertTrue(wait.waitRequired());
        // Nullable contract fields are intentionally accepted where marked or semantically optional.
        Ae2Request first = new Ae2Request("r", "o", "s", null, Ae2RequestKind.CRAFT_REQUEST, "grid", "terminal",
                "item:a", 2, 0, Ae2RequestState.DRAFT, 0, "");
        assertEquals(null, first.continuationOf());
        LpOrder draft = new LpOrder("o", "w", "p", "item:a", 2, new GridPos(1, 2, 3), LpOrderState.RECORDED,
                1L, 1L, "orders/o.order");
        assertEquals("orders/o.order", draft.orderFileRef());
        assertThrows(NullPointerException.class, () -> new CollectionResult(true, null, " "));
        assertFalse(new CollectionResult(false, List.of(receipt()), null).complete());
    }
}
