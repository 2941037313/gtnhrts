package com.gtnhrts.rts.test.core.task;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.scope.ScopePaths;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.core.task.model.*;
import com.gtnhrts.rts.core.task.store.*;
import com.gtnhrts.rts.test.core.task.testkit.*;
import com.gtnhrts.rts.test.testkit.FakeClock;
import com.gtnhrts.rts.test.testkit.FakeMainThread;
import com.gtnhrts.rts.test.testkit.InMemoryStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;

final class TaskPersistenceTest {

    private static final DataKey STORE_KEY = new DataKey(TaskFixtures.PLAYER,
            DataKey.NO_DIMENSION, DataStoreTaskStore.KIND, DataStoreTaskStore.NAME);
    private static final KindSpec SPEC = new KindSpec(DataStoreTaskStore.KIND,
            Set.of(ScopeKind.PLAYER), false, FailurePolicy.FAIL_CLOSED, "core", false,
            2_000_000L, 1);

    @Test
    void codecRoundTripsAndRejectsUnknownFieldsTypesAndBrokenInvariants() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        h.ticker.set(4);
        TaskId root = h.service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null,
                Map.of("item", "minecraft:iron_ingot", "count", "4"))).taskId();
        TaskId child = h.service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B, h.service.find(root).orElseThrow())).taskId();
        TaskView rootView = h.service.find(root).orElseThrow();
        h.service.apply(child, TaskAction.START, 1L);
        h.service.runtime().enterRunning(child);
        h.service.runtime().reportProgress(child, TaskFixtures.progress(1, 3));
        h.service.runtime().enterWaiting(child, "rts.core.task.test.wait", 50L);
        TaskDocument doc = h.store.storedDoc;
        TaskDocumentCodec codec = new TaskDocumentCodec();
        EncodeContext enc = new EncodeContext("tasks", "player");
        DecodeContext dec = new DecodeContext("tasks", "player");
        Json encoded = codec.encode(enc, doc);
        TaskDocument decoded = codec.decode(dec, encoded);
        assertEquals(doc, decoded);
        assertEquals(1, codec.dataVersion());
        assertEquals(codec.encode(enc, decoded), encoded);

        Json.Obj rootObj = (Json.Obj) encoded;
        Map<String, Json> extra = new LinkedHashMap<>(rootObj.fields());
        extra.put("extra", new Json.Bool(true));
        DataCodecException unknown = assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(extra)));
        assertEquals("$.extra", unknown.fieldPath());
        Map<String, Json> wrongVersionType = new LinkedHashMap<>(rootObj.fields());
        wrongVersionType.put("dataVersion", new Json.Str("1"));
        assertEquals("$.dataVersion", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(wrongVersionType))).fieldPath());
        Map<String, Json> future = new LinkedHashMap<>(rootObj.fields());
        future.put("dataVersion", new Json.Num(java.math.BigDecimal.valueOf(2)));
        assertEquals("$.dataVersion", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(future))).fieldPath());

        List<Json> tasks = new ArrayList<>(((Json.Arr) rootObj.fields().get("tasks")).items());
        Json.Obj firstTask = (Json.Obj) tasks.get(0);
        Map<String, Json> badState = new LinkedHashMap<>(firstTask.fields());
        badState.put("state", new Json.Str("BOGUS"));
        tasks.set(0, new Json.Obj(badState));
        Map<String, Json> badRoot = new LinkedHashMap<>(rootObj.fields());
        badRoot.put("tasks", new Json.Arr(tasks));
        assertEquals("$.tasks[0]", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(badRoot))).fieldPath());

        List<Json> originalTasks = new ArrayList<>(((Json.Arr) rootObj.fields().get("tasks")).items());
        List<Json> duplicateTasks = new ArrayList<>(originalTasks);
        duplicateTasks.add(originalTasks.get(0));
        Map<String, Json> duplicate = new LinkedHashMap<>(rootObj.fields());
        duplicate.put("tasks", new Json.Arr(duplicateTasks));
        assertEquals("$", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(duplicate))).fieldPath());

        List<Json> groups = new ArrayList<>(((Json.Arr) rootObj.fields().get("groups")).items());
        List<Json> missingRoot = new ArrayList<>();
        for (Json g : groups) {
            Json.Obj go = (Json.Obj) g;
            if (!(go.fields().get("parent") instanceof Json.Nil)) missingRoot.add(g);
        }
        Map<String, Json> noRoot = new LinkedHashMap<>(rootObj.fields());
        noRoot.put("groups", new Json.Arr(missingRoot));
        assertEquals("$", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(noRoot))).fieldPath());

        // Two-node parent cycle encoded as structurally complete groups must be rejected by DFS reachability.
        List<Json> cyclicTasks = new ArrayList<>(((Json.Arr) rootObj.fields().get("tasks")).items());
        Json.Obj task0 = (Json.Obj) cyclicTasks.get(0);
        Json.Obj task1 = (Json.Obj) cyclicTasks.get(1);
        String id0 = ((Json.Str) task0.fields().get("id")).value();
        String id1 = ((Json.Str) task1.fields().get("id")).value();
        Map<String, Json> spec0 = new LinkedHashMap<>(((Json.Obj) task0.fields().get("spec")).fields());
        spec0.put("parent", new Json.Str(id1));
        Map<String, Json> changed0 = new LinkedHashMap<>(task0.fields());
        changed0.put("spec", new Json.Obj(spec0));
        cyclicTasks.set(0, new Json.Obj(changed0));
        List<Json> cyclicGroups = new ArrayList<>();
        for (Json groupJson : ((Json.Arr) rootObj.fields().get("groups")).items()) {
            Json.Obj group = (Json.Obj) groupJson;
            Map<String, Json> changedGroup = new LinkedHashMap<>(group.fields());
            Json parent = group.fields().get("parent");
            List<Json> order = new ArrayList<>();
            if (parent instanceof Json.Str p) {
                if (p.value().equals(id0)) order.add(new Json.Str(id1));
                if (p.value().equals(id1)) order.add(new Json.Str(id0));
            }
            changedGroup.put("orderedChildren", new Json.Arr(order));
            cyclicGroups.add(new Json.Obj(changedGroup));
        }
        Map<String, Json> cycleRoot = new LinkedHashMap<>(rootObj.fields());
        cycleRoot.put("tasks", new Json.Arr(cyclicTasks));
        cycleRoot.put("groups", new Json.Arr(cyclicGroups));
        assertEquals("$", assertThrows(DataCodecException.class,
                () -> codec.decode(dec, new Json.Obj(cycleRoot))).fieldPath());

        // Direct model construction rejects both detached two-node and self-parent cycles.
        TaskId a = new SequenceTaskIds(401).next();
        TaskId b = new SequenceTaskIds(402).next();
        TaskProgress p = new TaskProgress(0, -1, "");
        TaskRecord recA = new TaskRecord(a, new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", b, Map.of()),
                TaskState.DRAFT, p, 1L, null, null, null, 0L, false, 0L, 0L, 0L, 0L);
        TaskRecord recB = new TaskRecord(b, new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", a, Map.of()),
                TaskState.DRAFT, p, 1L, null, null, null, 0L, false, 0L, 0L, 0L, 0L);
        assertThrows(IllegalArgumentException.class, () -> new TaskDocument(1, List.of(recA, recB),
                List.of(new TaskGroupRecord(null, List.of(), 0L),
                        new TaskGroupRecord(a, List.of(b), 0L),
                        new TaskGroupRecord(b, List.of(a), 0L))));
        TaskRecord self = new TaskRecord(a, new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", a, Map.of()),
                TaskState.DRAFT, p, 1L, null, null, null, 0L, false, 0L, 0L, 0L, 0L);
        assertThrows(IllegalArgumentException.class, () -> new TaskDocument(1, List.of(self),
                List.of(new TaskGroupRecord(null, List.of(), 0L),
                        new TaskGroupRecord(a, List.of(a), 0L))));
        assertThrows(DataCodecException.class, () -> codec.encode(enc, null));
        assertThrows(DataCodecException.class, () -> codec.decode(dec, new Json.Str("x")));
        assertEquals(rootView.spec().kind(), TaskFixtures.KIND_A);
        assertTrue(h.sink.events().isEmpty());
    }

    @Test
    void realP009AdapterRoundTripsPlayerScopedDocumentAndRestartDoesNotWriteRecovery() throws Exception {
        KindRegistry kinds = new KindRegistry();
        kinds.register(SPEC);
        InMemoryStore memory = InMemoryStore.create(Path.of("C:/rts2-p018-test"),
                kinds, new FakeClock(1_700_000_000_000L),
                new com.gtnhrts.rts.test.testkit.RecordingSink());
        DataStoreTaskStore adapter = new DataStoreTaskStore(memory.store(), TaskFixtures.PLAYER);
        assertEquals(STORE_KEY, adapter.key());
        RecordingSink sink = new RecordingSink();
        ManualTicker ticker = new ManualTicker(5);
        FakeMainThread mainThread = new FakeMainThread(true, sink);
        SequenceTaskIds ids = new SequenceTaskIds();
        TaskServiceImpl service = new TaskServiceImpl(TaskFixtures.PLAYER, adapter, ticker,
                mainThread, new FakeClock(1_700_000_000_000L), sink, ids);
        service.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_A));
        service.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_B));
        assertTrue(service.runtime().storeStatus().blocked() == false);
        TaskOutcome rootOut = service.create(new TaskSpec(TaskFixtures.KIND_A, "rts.core.task.test", null,
                Map.of("item", "iron")));
        TaskId root = rootOut.taskId();
        TaskId child = service.create(TaskFixtures.childSpec(TaskFixtures.KIND_B,
                service.find(root).orElseThrow())).taskId();
        assertEquals(2L, service.find(root).orElseThrow().revision());
        assertTrue(service.apply(root, TaskAction.START, 2L).accepted());
        ticker.set(8);
        service.runtime().enterRunning(root);
        assertEquals(TaskState.RUNNING, service.find(root).orElseThrow().state());
        assertEquals(TaskState.DRAFT, service.find(child).orElseThrow().state());
        TaskStorePort.StoredTasks rawBefore = adapter.load().orElseThrow();
        assertEquals(TaskState.RUNNING, rawBefore.doc().byId().get(root).state());
        assertEquals(TaskState.DRAFT, rawBefore.doc().byId().get(child).state());
        assertNotNull(rawBefore.checksum());
        assertTrue(rawBefore.checksum().startsWith("sha256:"));
        assertEquals(rawBefore.checksum(), adapter.load().orElseThrow().checksum());
        byte[] persistedBytes = memory.files().readAllBytes(
                ScopePaths.data(memory.root(), STORE_KEY, SPEC));

        RecordingSink sink2 = new RecordingSink();
        ManualTicker ticker2 = new ManualTicker(50);
        TaskServiceImpl restarted = new TaskServiceImpl(TaskFixtures.PLAYER,
                new DataStoreTaskStore(memory.store(), TaskFixtures.PLAYER), ticker2,
                new FakeMainThread(true, sink2), new FakeClock(1_700_000_000_000L), sink2,
                new SequenceTaskIds(100));
        restarted.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_A));
        restarted.registerDriver(TaskFixtures.noopDriver(TaskFixtures.KIND_B));
        TaskView recoveredRoot = restarted.find(root).orElseThrow();
        assertEquals(TaskState.RECOVERING, recoveredRoot.state());
        assertEquals(5L, recoveredRoot.revision()); // root rev1 -> child +1=2 -> READY 3 -> RUNNING 4 -> derived +1
        assertEquals(2L, restarted.find(child).orElseThrow().revision()); // DRAFT rev1 -> RECOVERING rev2
        assertArrayEquals(persistedBytes, memory.files().readAllBytes(
                ScopePaths.data(memory.root(), STORE_KEY, SPEC)));
        assertEquals(rawBefore.checksum(), adapter.load().orElseThrow().checksum());
        assertTrue(sink.events().isEmpty());
        assertTrue(sink2.events().isEmpty());
        assertFalse(restarted.runtime().storeStatus().blocked());
        // The checksum derived on load is usable as expectedChecksum for a real P009 CAS save.
        ticker2.set(51L);
        TaskOutcome afterRestart = restarted.apply(root, TaskAction.CANCEL, 5L);
        assertTrue(afterRestart.accepted(), () -> "post-reload save failed: " + afterRestart.failure());
        assertEquals(TaskState.CANCELLED, afterRestart.state());
        assertEquals(6L, afterRestart.revision());
        TaskDocument persistedAfter = adapter.load().orElseThrow().doc();
        assertEquals(TaskState.CANCELLED, persistedAfter.byId().get(root).state());
        assertEquals(TaskState.CANCELLED, persistedAfter.byId().get(child).state());
        assertEquals(3L, persistedAfter.byId().get(child).revision());
    }

    @Test
    void saveFailureRollsBackMemoryBlocksAndEmitsOneErrorWithUnderlyingCode() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        h.ticker.set(7);
        h.store.failNextSave = true;
        int savesBefore = h.store.saveCalls;
        TaskOutcome failed = h.service.apply(id, TaskAction.START, 1L);
        assertFalse(failed.accepted());
        assertEquals(id, failed.taskId());
        assertEquals(TaskState.DRAFT, failed.state());
        assertEquals(1L, failed.revision());
        assertEquals("RTS-CORE-016", failed.failure().code());
        assertEquals("rts.core.task.persist-failed", failed.failure().messageKey());
        assertEquals("RTS-DATA-004", failed.failure().args().get("data.code"));
        assertEquals(TaskState.DRAFT, h.store.storedDoc.tasks().get(0).state());
        assertEquals(1L, h.store.storedDoc.tasks().get(0).revision());
        assertEquals(TaskState.DRAFT, h.service.find(id).orElseThrow().state());
        assertEquals(savesBefore + 1, h.store.saveCalls);
        TaskStoreStatus status = h.service.runtime().storeStatus();
        assertTrue(status.blocked());
        assertEquals("RTS-CORE-016", status.code());
        assertEquals("rts.core.task.store-blocked", status.messageKey());
        assertEquals(1L, h.sink.count("RTS-CORE-016"));
        DiagnosticEvent error = h.sink.events().get(0);
        assertEquals(Severity.ERROR, error.severity());
        assertEquals("core", error.moduleId());
        assertEquals(id.canonical(), error.operationId());
        assertEquals("RTS-DATA-004", error.fields().get("data.code"));
        assertEquals("RTS-CORE-016", error.fields().get("code"));
        assertEquals("1", error.fields().get("revision"));
        assertEquals("DRAFT", error.fields().get("state"));
        assertEquals("7", error.fields().get("tick"));
        assertEquals(Set.of("taskId", "code", "revision", "tick", "state", "data.code"),
                error.fields().keySet());

        TaskOutcome blocked = h.service.apply(id, TaskAction.START, 1L);
        assertFalse(blocked.accepted());
        assertEquals("RTS-CORE-016", blocked.failure().code());
        assertEquals("rts.core.task.store-blocked", blocked.failure().messageKey());
        TaskOutcome blockedCreate = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A));
        assertEquals("RTS-CORE-016", blockedCreate.failure().code());
        assertEquals(savesBefore + 1, h.store.saveCalls);
        assertEquals(1L, h.sink.count("RTS-CORE-016"));
        assertEquals(1, h.service.list(TaskFilter.all()).size());
    }

    @Test
    void externalChecksumConflictIsFailClosedWithData005() {
        TaskFixtures.Harness h = TaskFixtures.harness();
        TaskId id = h.service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A)).taskId();
        h.store.checksum = "sha256:external-writer";
        TaskOutcome conflict = h.service.apply(id, TaskAction.START, 1L);
        assertFalse(conflict.accepted());
        assertEquals("RTS-CORE-016", conflict.failure().code());
        assertEquals("RTS-DATA-005", conflict.failure().args().get("data.code"));
        assertEquals(TaskState.DRAFT, h.store.storedDoc.tasks().get(0).state());
        assertEquals(TaskState.DRAFT, h.service.find(id).orElseThrow().state());
        assertTrue(h.service.runtime().storeStatus().blocked());
        assertEquals("RTS-DATA-005", h.sink.events().get(0).fields().get("data.code"));
        int saves = h.store.saveCalls;
        assertEquals("RTS-CORE-016", h.service.apply(id, TaskAction.START, 1L).failure().code());
        assertEquals(saves, h.store.saveCalls);
        assertEquals(1, h.sink.events().size());
    }

    @Test
    void loadFailureAndTooNewAreBlockedEmptyMemoryWithOneError() {
        for (String dataCode : List.of("RTS-DATA-001", "RTS-DATA-002", "RTS-DATA-006")) {
            TaskFixtures.Harness h = TaskFixtures.harness();
            // Construct directly against a store that throws on load.
            FakeTaskStore store = new FakeTaskStore().failLoad(new DataStoreException(dataCode, "rts.core.data.diag.corrupt"));
            RecordingSink sink = new RecordingSink();
            FakeMainThread mainThread = new FakeMainThread(true, sink);
            TaskServiceImpl service = new TaskServiceImpl(TaskFixtures.PLAYER, store,
                    new ManualTicker(), mainThread, new FakeClock(1L), sink, new SequenceTaskIds());
            assertTrue(service.list(TaskFilter.all()).isEmpty());
            assertTrue(service.rootGroup().orderedChildren().isEmpty());
            assertEquals(0L, service.rootGroup().revision());
            TaskStoreStatus blocked = service.runtime().storeStatus();
            assertTrue(blocked.blocked());
            assertEquals("RTS-CORE-016", blocked.code());
            assertEquals(1, store.loadCalls);
            TaskOutcome saveAttempt = service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A));
            assertFalse(saveAttempt.accepted());
            assertEquals("RTS-CORE-016", saveAttempt.failure().code());
            assertEquals("rts.core.task.store-blocked", saveAttempt.failure().messageKey());
            assertEquals(0, store.saveCalls);
            assertEquals(1L, sink.count("RTS-CORE-016"));
            DiagnosticEvent event = sink.events().get(0);
            assertEquals(Severity.ERROR, event.severity());
            assertEquals(dataCode, event.fields().get("data.code"));
            assertEquals("RTS-CORE-016", event.fields().get("code"));
            assertFalse(event.fields().containsKey("taskId"));
        }
    }

    @Test
    void corruptFileIsBlockedByAdapterAndNeverOverwrittenOrRetried() throws Exception {
        KindRegistry kinds = new KindRegistry();
        kinds.register(SPEC);
        InMemoryStore memory = InMemoryStore.create(Path.of("C:/rts2-p018-corrupt"),
                kinds, new FakeClock(1_700_000_000_000L),
                new com.gtnhrts.rts.test.testkit.RecordingSink());
        DataRoot root = memory.root();
        Path path = ScopePaths.data(root, STORE_KEY, SPEC);
        memory.files().seed(path, "{\"formatVersion\":1,\"bad\":true}".getBytes(StandardCharsets.UTF_8));
        RecordingSink sink = new RecordingSink();
        TaskServiceImpl service = new TaskServiceImpl(TaskFixtures.PLAYER,
                new DataStoreTaskStore(memory.store(), TaskFixtures.PLAYER),
                new ManualTicker(1), new FakeMainThread(true, sink), new FakeClock(1L), sink,
                new SequenceTaskIds());
        assertTrue(service.list(TaskFilter.all()).isEmpty());
        assertTrue(service.runtime().storeStatus().blocked());
        assertEquals(1L, sink.count("RTS-CORE-016"));
        String code = sink.events().get(0).fields().get("data.code");
        assertTrue(code.startsWith("RTS-DATA-"));
        Map<String, Long> fileCallsAfterLoad = Map.copyOf(memory.files().calls());
        TaskOutcome attempt = service.create(TaskFixtures.rootSpec(TaskFixtures.KIND_A));
        assertEquals("RTS-CORE-016", attempt.failure().code());
        assertEquals(fileCallsAfterLoad, memory.files().calls());
        assertFalse(memory.files().callCounts().isEmpty());
    }

    @Test
    void dataStoreTaskStoreRequiresPlayerScopeAndNonNullArguments() {
        KindRegistry kinds = new KindRegistry();
        kinds.register(SPEC);
        InMemoryStore memory = InMemoryStore.create(Path.of("C:/rts2-p018-scope"),
                kinds, new FakeClock(1L), new com.gtnhrts.rts.test.testkit.RecordingSink());
        assertThrows(IllegalArgumentException.class,
                () -> new DataStoreTaskStore(memory.store(), ScopeId.global()));
        assertThrows(IllegalArgumentException.class,
                () -> new DataStoreTaskStore(memory.store(), ScopeId.solo("s")));
        assertThrows(NullPointerException.class,
                () -> new DataStoreTaskStore(null, TaskFixtures.PLAYER));
        assertThrows(NullPointerException.class,
                () -> new DataStoreTaskStore(memory.store(), null));
        assertThrows(IllegalArgumentException.class,
                () -> new TaskRuntime(ScopeId.global(), new FakeTaskStore(), new ManualTicker(),
                        new FakeMainThread(true, new RecordingSink()), new FakeClock(1L),
                        new RecordingSink()));
    }
}
