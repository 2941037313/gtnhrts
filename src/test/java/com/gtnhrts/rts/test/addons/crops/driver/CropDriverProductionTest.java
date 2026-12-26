package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.crops.driver.CropDriverDiagnostics;
import com.gtnhrts.rts.addons.crops.driver.CropDriverParams;
import com.gtnhrts.rts.addons.crops.driver.CropRoundScheduler;
import com.gtnhrts.rts.addons.crops.driver.CropRunState;
import com.gtnhrts.rts.addons.crops.driver.CropSeedBankView;
import com.gtnhrts.rts.addons.crops.driver.CropTaskDriver;
import com.gtnhrts.rts.addons.crops.driver.CropTaskKinds;
import com.gtnhrts.rts.addons.crops.driver.CropWaitPolicy;
import com.gtnhrts.rts.addons.crops.driver.CropReplanPolicy;
import com.gtnhrts.rts.addons.crops.driver.data.CropRunCodec;
import com.gtnhrts.rts.addons.crops.driver.data.CropRunRecord;
import com.gtnhrts.rts.addons.crops.driver.data.CropSeedBankCodec;
import com.gtnhrts.rts.addons.crops.driver.data.CropSeedBankStore;
import com.gtnhrts.rts.addons.crops.exec.CropExecKinds;
import com.gtnhrts.rts.addons.crops.model.CropCatalog;
import com.gtnhrts.rts.addons.crops.model.CropDataSource;
import com.gtnhrts.rts.addons.crops.model.CropField;
import com.gtnhrts.rts.addons.crops.model.CropSpecies;
import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import com.gtnhrts.rts.addons.crops.model.CropStats;
import com.gtnhrts.rts.addons.crops.model.CropTier;
import com.gtnhrts.rts.addons.crops.model.FieldCell;
import com.gtnhrts.rts.addons.crops.model.FieldEvaluation;
import com.gtnhrts.rts.addons.crops.model.FieldPriority;
import com.gtnhrts.rts.addons.crops.model.FieldSet;
import com.gtnhrts.rts.addons.crops.plan.BreedingPlan;
import com.gtnhrts.rts.addons.crops.plan.BreedingRound;
import com.gtnhrts.rts.addons.crops.plan.CropFieldModel;
import com.gtnhrts.rts.addons.crops.plan.CropGoal;
import com.gtnhrts.rts.addons.crops.plan.CropPlanAction;
import com.gtnhrts.rts.addons.crops.plan.CropPlanBudget;
import com.gtnhrts.rts.addons.crops.plan.CropPlanMode;
import com.gtnhrts.rts.addons.crops.plan.CropPlanRequest;
import com.gtnhrts.rts.addons.crops.plan.CropPlanStatus;
import com.gtnhrts.rts.addons.crops.plan.CropPlanner;
import com.gtnhrts.rts.addons.crops.plan.CropPolicy;
import com.gtnhrts.rts.addons.crops.plan.CropStock;
import com.gtnhrts.rts.addons.crops.model.fakes.CropTestFixtures;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.ReadOnlyHandle;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.RecoveryResult;
import com.gtnhrts.rts.core.store.StoreBatch;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Test-only r2 bridge (authorized P124 exception): real production behavior on the headless
 * test classpath. No Minecraft world, no real PlantState, no real handler execution; all actions
 * stop at FakeContext.requestInstruction and are classified by a controllable P123 receipt port.
 */
final class CropDriverProductionTest {
    private static final CropSpeciesId SPECIES = CropSpeciesId.of("p124", "cereal");
    private static final CropStats HIGH = CropStats.of(5, 4, 3);
    private static long nextTaskSeq = 100;

    private static TaskId nextTask() {
        return TaskId.of(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", nextTaskSeq++)));
    }

    private static CropCatalog catalog() {
        CropSpecies species = new CropSpecies(SPECIES, "rts.crops.driver.test.cereal", CropTier.first(),
                CropStats.ZERO, List.of(CropTestFixtures.key("test:seed_cereal")),
                List.of(CropTestFixtures.key("test:product_cereal")), CropTestFixtures.simpleRequirement(),
                "p124-test", "v1");
        return CropCatalog.build(List.of(CropDataSource.Snapshot.ready("p124-test", "v1", List.of(species),
                List.of(), List.of("p124 fixture"))));
    }

    private static CropField field(String id, int priority) {
        List<FieldCell> cells = new ArrayList<>();
        cells.add(FieldCell.crop(0, 0, SPECIES));
        cells.add(FieldCell.crop(1, 0, SPECIES));
        cells.add(FieldCell.water(0, 1));
        return new CropField(id, 0, new BlockPos(0, 64, 0), FieldPriority.of(priority), cells);
    }

    private static CropPlanRequest readyRequest(boolean keepLastParents, int seedCount) {
        CropCatalog catalog = catalog();
        CropField field = field("field-main", 10);
        FieldEvaluation evaluation = new FieldEvaluation(field.fieldId(), FieldEvaluation.Status.VALID, List.of(),
                List.of(), 1L, 1L, catalog.version());
        CropFieldModel fields = new CropFieldModel(FieldSet.of(field), Map.of(field.fieldId(), evaluation));
        CropStock stock = new CropStock(List.of(new CropStock.Seed(SPECIES, CropStats.ZERO, seedCount)),
                List.of(), List.of());
        CropGoal goal = new CropGoal(SPECIES, CropPlanMode.RAISE_ONLY, 1, HIGH);
        CropPolicy policy = new CropPolicy(10, 20, 2, keepLastParents, true, true, List.of());
        return new CropPlanRequest(goal, stock, fields, policy, catalog);
    }

    private static CropDriverParams params(boolean keepLastParents, int maxRounds, int maxReplans) {
        return new CropDriverParams(CropPlanMode.RAISE_ONLY, SPECIES, 1, HIGH, List.of("field-main"), maxRounds,
                keepLastParents, maxReplans, "plan-1");
    }

    private static TaskSpec spec(CropDriverParams params) {
        return new TaskSpec(CropTaskKinds.TASK_KIND, "rts.crops.task.run", null, params.toParams());
    }

    private static final class FakeContext implements TaskContext {
        final TaskId id = nextTask();
        final TaskSpec spec;
        final List<Instruction> instructions = new ArrayList<>();
        final List<TaskProgress> progress = new ArrayList<>();
        final List<String> awaits = new ArrayList<>();
        final List<TaskFailure> failures = new ArrayList<>();
        long tick;
        int nextId = 1;
        boolean completed;

        FakeContext(TaskSpec spec) { this.spec = spec; }
        @Override public TaskId taskId() { return id; }
        @Override public TaskSpec spec() { return spec; }
        @Override public TaskView view() { return null; }
        @Override public long tick() { return tick; }
        @Override public RtsServices services() {
            return new RtsServices() {
                @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
                @Override public <T> T require(Class<T> type) { throw new IllegalStateException("none"); }
                @Override public boolean has(Class<?> type) { return false; }
            };
        }
        @Override public InstructionId newInstructionId() { return InstructionId.of(new UUID(0L, nextId++)); }
        @Override public boolean requestInstruction(Instruction instruction) {
            instructions.add(instruction);
            return true;
        }
        @Override public void reportProgress(TaskProgress p) { progress.add(p); }
        @Override public void await(String reasonKey, long wakeAtTick) { awaits.add(reasonKey + "@" + wakeAtTick); }
        @Override public void wake() { }
        @Override public void complete() { completed = true; }
        @Override public void fail(TaskFailure failure) { failures.add(failure); }
    }

    private static final class MemDataStore implements DataStore {
        final Map<String, Object> raw = new LinkedHashMap<>();
        @Override @SuppressWarnings("unchecked")
        public <T> StoreHandle<T> handle(DataKey key, Codec<T> codec) {
            String mapKey = key.kind() + ":" + key.name();
            return new StoreHandle<>() {
                String checksum;
                @Override public Optional<T> load() {
                    Object value = raw.get(mapKey);
                    if (value == null) return Optional.empty();
                    @SuppressWarnings("unchecked") T typed = (T) value;
                    return Optional.of(typed);
                }
                @Override public String save(T value, String expected) {
                    if (!java.util.Objects.equals(expected, checksum)) throw new IllegalStateException("checksum conflict");
                    raw.put(mapKey, value);
                    checksum = "sha256:" + (raw.size() * 31 + value.hashCode());
                    return checksum;
                }
                @Override public Backup backup(String reason) { throw new UnsupportedOperationException(); }
                @Override public void delete(String expected) { throw new UnsupportedOperationException(); }
                @Override public void close() { }
            };
        }
        @Override public List<DataKey> list(ScopeId scope, int dimension, String kind) { return List.of(); }
        @Override public <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec) {
            throw new UnsupportedOperationException();
        }
        @Override public List<Backup> backups(DataKey key) { return List.of(); }
        @Override public RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup) {
            throw new UnsupportedOperationException();
        }
        @Override public StoreBatch batch(ScopeId scope) { throw new UnsupportedOperationException(); }
        @Override public void recoverJournal() { }
    }

    private static final class FakePorts implements CropTaskDriver.Ports {
        final CropPlanRequest request;
        List<CropRoundScheduler.FieldStatus> fields = new ArrayList<>(List.of(
                new CropRoundScheduler.FieldStatus("field-main", true, false, false, 50L)));
        CropTaskDriver.CropActionReceipt receipt = new CropTaskDriver.CropActionReceipt(ReceiptStatus.CONFIRMED, 1,
                "confirmed");
        CropTaskDriver.SeedEvidence evidence;
        boolean targetMet;
        boolean protectedSource;
        int planCalls;
        FakePorts(CropPlanRequest request) { this.request = request; }
        @Override public CropPlanRequest planningRequest(CropDriverParams params, CropRunState state, long tick) {
            planCalls++;
            return request;
        }
        @Override public List<CropRoundScheduler.FieldStatus> observeFields(CropDriverParams params, CropRunState state,
                long tick) { return fields; }
        @Override public Instruction buildInstruction(TaskId taskId, InstructionId id, CropDriverParams params,
                CropRunState state, int roundIndex, BreedingRound round, CropRoundScheduler.FieldStatus field,
                long tick) {
            return new Instruction(id, taskId, CropExecKinds.PLANT, Map.of("fieldId", round.fieldId(), "pos",
                    "0:0,65,0", "seedToken", "seed-token", "expectedSpecies", SPECIES.canonical()),
                    InstructionPolicy.world(100, false));
        }
        @Override public CropTaskDriver.CropActionReceipt receipt(InstructionResult result, BreedingRound round) {
            return receipt;
        }
        @Override public Optional<CropTaskDriver.SeedEvidence> seedEvidence(InstructionResult result,
                BreedingRound round) { return Optional.ofNullable(evidence); }
        @Override public boolean targetMet(CropDriverParams params, CropRunState state, long tick) {
            return targetMet;
        }
        @Override public boolean lastSourceProtected(CropDriverParams params, CropRunState state, BreedingRound round) {
            return protectedSource;
        }
    }

    private static InstructionResult result(Instruction instruction, InstructionStatus status, long tick) {
        String code = status == InstructionStatus.FAILED ? "RTS-EXEC-008" : "";
        return new InstructionResult(instruction.id(), status, code, "rts.crops.driver.test.receipt",
                Map.of("confirmed", "1"), tick);
    }

    @Test
    void invalidParamsFail201WithoutActionAndAllFourModesStrictlyDecode() {
        MemDataStore store = new MemDataStore();
        FakePorts ports = new FakePorts(readyRequest(false, 1));
        CropTaskDriver driver = new CropTaskDriver(ports, store, ScopeId.solo("p124-test"));
        TaskSpec invalid = new TaskSpec(CropTaskKinds.TASK_KIND, "rts.crops.task.run", null,
                Map.of("mode", "RAISE_ONLY"));
        FakeContext context = new FakeContext(invalid);
        driver.onStart(context);
        assertTrue(context.instructions.isEmpty());
        assertEquals(1, context.failures.size());
        assertEquals("rts.crops.driver.diag.201", context.failures.get(0).messageKey());
        assertEquals("201", context.failures.get(0).args().get("code"));
        for (CropPlanMode mode : CropPlanMode.values()) {
            CropDriverParams p = new CropDriverParams(mode, SPECIES, 2, CropStats.of(1, 2, 3),
                    List.of("f1", "f2"), 5, true, 2, "plan-x");
            assertEquals(p, CropDriverParams.decode(spec(p)));
            assertEquals(9, CropTaskKinds.PARAM_KEYS.size());
            assertFalse(p.toParams().containsKey("seed"));
        }
        Map<String, String> extra = new LinkedHashMap<>(params(false, 10, 3).toParams());
        extra.put("inventoryCount", "99");
        assertThrows(IllegalArgumentException.class, () -> CropDriverParams.decode(
                new TaskSpec(CropTaskKinds.TASK_KIND, "rts.crops.task.run", null, extra)));
        assertTrue(context.instructions.isEmpty());
    }

    @Test
    void waitThenConfirmedP123ReceiptCompletesRoundsAndAppendsConfirmedEvidenceOnly() {
        MemDataStore store = new MemDataStore();
        CropTaskDriver.Ports ports = new FakePorts(readyRequest(false, 1));
        FakePorts fake = (FakePorts) ports;
        CropTaskDriver driver = new CropTaskDriver(ports, store, ScopeId.solo("p124-test"));
        FakeContext context = new FakeContext(spec(params(false, 10, 3)));
        driver.onStart(context);
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty(), "no instruction when only waiting field is observed");
        assertTrue(context.awaits.get(0).startsWith(CropTaskDriver.WAIT_WAKE_KEY + "@"), context.awaits.toString());
        assertTrue(driver.status(context.id).orElseThrow().waiting());
        assertFalse(store.raw.isEmpty(), "run record persisted before awaiting");

        fake.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true, false, 0L)));
        context.tick = 50L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        Instruction first = context.instructions.get(0);
        assertTrue(CropExecKinds.isKind(first.kind()));
        assertTrue(driver.status(context.id).orElseThrow().inFlight());
        CropRunState before = driver.status(context.id).orElseThrow().state();
        assertEquals(0, before.completedRounds().size());
        driver.onTick(context);
        assertEquals(1, context.instructions.size(), "in-flight instruction prevents stacking");

        fake.evidence = new CropTaskDriver.SeedEvidence("test:seed_cereal", SPECIES.canonical(), "harvest-1",
                "p123-receipt", 50L);
        fake.targetMet = false;
        driver.onInstructionResult(context, result(first, InstructionStatus.COMPLETED, 50L));
        assertEquals(1, driver.status(context.id).orElseThrow().state().completedRounds().size());
        assertEquals(1, driver.seedBank(context.id).orElseThrow().entries().size());
        assertFalse(driver.seedBank(context.id).orElseThrow().hasStockAuthority());
        assertTrue(driver.seedBank(context.id).orElseThrow().asStockMap().isEmpty());
        assertEquals(2, fake.planCalls, "planning happened on the waiting tick and the post-wake tick");
        assertFalse(context.completed);
        // fake context requestInstruction always succeeds; next tick drives the next P122 round.
        context.tick = 60L;
        driver.onTick(context);
        assertEquals(2, context.instructions.size());
        fake.evidence = new CropTaskDriver.SeedEvidence("test:seed_cereal", SPECIES.canonical(), "harvest-2",
                "p123-receipt", 60L);
        driver.onInstructionResult(context, result(context.instructions.get(1), InstructionStatus.COMPLETED, 60L));
        assertEquals(2, driver.seedBank(context.id).orElseThrow().entries().size());
        context.tick = 70L;
        driver.onTick(context);
        driver.onInstructionResult(context, result(context.instructions.get(2), InstructionStatus.COMPLETED, 70L));
        assertEquals(3, driver.status(context.id).orElseThrow().state().completedRounds().size());
        fake.targetMet = true;
        context.tick = 80L;
        driver.onTick(context);
        assertTrue(context.completed, "targetMet only observed after confirmed progress");
        assertTrue(context.failures.isEmpty());
    }

    @Test
    void multiFieldSchedulerRunsReadyBWhileAwaitsAndUncertainNeedsAttentionNeverReplays() {
        CropGoal goal = new CropGoal(SPECIES, CropPlanMode.RAISE_ONLY, 1, HIGH);
        List<BreedingRound> rounds = List.of(
                new BreedingRound(1, "field-a", CropPlanAction.RAISE, List.of(new com.gtnhrts.rts.addons.crops.plan.CropPlantRef(
                        SPECIES, CropStats.ZERO)), SPECIES, 1, "expected", "growth", Set.of()),
                new BreedingRound(1, "field-b", CropPlanAction.RAISE, List.of(new com.gtnhrts.rts.addons.crops.plan.CropPlantRef(
                        SPECIES, CropStats.ZERO)), SPECIES, 1, "expected", "growth", Set.of()));
        BreedingPlan plan = new BreedingPlan(goal, CropPlanStatus.READY, rounds, List.of(), List.of(),
                Set.of(), List.of(), new CropPlanBudget(10, 20, 2, 1, 1, 1, false));
        List<CropRoundScheduler.FieldStatus> states = List.of(
                new CropRoundScheduler.FieldStatus("field-a", true, false, false, 500L),
                new CropRoundScheduler.FieldStatus("field-b", true, true, false, 0L));
        CropRoundScheduler.Decision decision = CropRoundScheduler.next(plan, states, Set.of(), 100L,
                CropWaitPolicy.standard());
        assertEquals(CropRoundScheduler.Kind.ACT, decision.kind());
        assertEquals("field-b", decision.round().orElseThrow().fieldId());
        CropRoundScheduler.Decision waiting = CropRoundScheduler.next(plan, states, Set.of(1), 100L,
                CropWaitPolicy.standard());
        assertEquals(CropRoundScheduler.Kind.WAIT, waiting.kind());
        assertTrue(waiting.wakeAtTick() >= 120L && waiting.wakeAtTick() <= 300L);

        MemDataStore store = new MemDataStore();
        FakePorts fake = new FakePorts(readyRequest(false, 1));
        fake.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true, false, 0L)));
        CropTaskDriver driver = new CropTaskDriver(fake, store, ScopeId.solo("p124-test"));
        FakeContext context = new FakeContext(spec(params(false, 10, 3)));
        driver.onStart(context);
        driver.onTick(context);
        Instruction instruction = context.instructions.get(0);
        driver.onInstructionResult(context, new InstructionResult(instruction.id(), InstructionStatus.UNCERTAIN,
                "RTS-EXEC-008", "rts.crops.driver.test.uncertain", Map.of("unknown", "1"), 1L));
        CropTaskDriver.Status status = driver.status(context.id).orElseThrow();
        assertTrue(status.needsAttention());
        assertFalse(status.inFlight());
        assertTrue(context.failures.isEmpty(), "UNCERTAIN is C01 NEEDS_ATTENTION, not success/fail/replay");
        context.tick = 2L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        assertEquals(0, driver.status(context.id).orElseThrow().state().completedRounds().size());
    }

    @Test
    void pauseResumeCancelAndRecoverAreReadOnlyAndNeverAutoStartOrReplay() {
        MemDataStore store = new MemDataStore();
        FakePorts fake = new FakePorts(readyRequest(false, 1));
        fake.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true, false, 0L)));
        CropTaskDriver driver = new CropTaskDriver(fake, store, ScopeId.solo("p124-test"));
        FakeContext context = new FakeContext(spec(params(false, 10, 3)));
        driver.onStart(context);
        driver.onPause(context);
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty());
        driver.onResume(context);
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        driver.onCancel(context);
        assertTrue(driver.status(context.id).orElseThrow().cancelled());
        context.tick = 5L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        driver.onResume(context);
        driver.onTick(context);
        assertEquals(1, context.instructions.size(), "cancelled task not revived by resume");

        FakePorts secondFake = new FakePorts(readyRequest(false, 1));
        CropTaskDriver recovering = new CropTaskDriver(secondFake, store, ScopeId.solo("p124-test"));
        FakeContext second = new FakeContext(spec(params(false, 10, 3)));
        recovering.onRecover(second, new RecoveryReport(1L, List.of(), List.of(second.id),
                List.of(InstructionId.of(UUID.fromString("00000000-0000-0000-0000-000000000999"))), List.of()));
        CropTaskDriver.Status recovered = recovering.status(second.id).orElseThrow();
        assertTrue(recovered.recoveryOnly());
        assertTrue(recovered.needsAttention());
        recovering.onTick(second);
        assertTrue(second.instructions.isEmpty());
        assertTrue(second.failures.isEmpty() && second.awaits.isEmpty() && !second.completed);
        assertEquals(0, secondFake.planCalls, "recover does not call planner, world or action");
    }

    @Test
    void replanNoProgressProtectedSourceAndBudgetErrorsAreBounded() {
        MemDataStore store = new MemDataStore();
        FakePorts occupiedFake = new FakePorts(readyRequest(false, 1));
        occupiedFake.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true, true,
                0L)));
        CropTaskDriver driver = new CropTaskDriver(occupiedFake, store, ScopeId.solo("p124-test"),
                CropWaitPolicy.standard(), new CropReplanPolicy(3, 3));
        FakeContext context = new FakeContext(spec(params(false, 10, 3)));
        driver.onStart(context);
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty());
        assertTrue(context.awaits.get(0).startsWith(CropTaskDriver.WAIT_REPLAN_KEY + "@"));
        assertEquals(1, driver.status(context.id).orElseThrow().state().replans());
        context.tick = 50L;
        driver.onTick(context);
        assertEquals("203", context.failures.get(0).args().get("code"),
                "same observation is not replanned repeatedly without progress");

        MemDataStore zeroReplanStore = new MemDataStore();
        FakePorts occupied2 = new FakePorts(readyRequest(false, 1));
        occupied2.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true, true,
                0L)));
        CropTaskDriver zero = new CropTaskDriver(occupied2, zeroReplanStore, ScopeId.solo("p124-test"));
        FakeContext zeroContext = new FakeContext(spec(params(false, 10, 0)));
        zero.onStart(zeroContext);
        zero.onTick(zeroContext);
        assertEquals("204", zeroContext.failures.get(0).args().get("code"));
        assertTrue(zeroContext.instructions.isEmpty());

        MemDataStore protectedStore = new MemDataStore();
        FakePorts protectedFake = new FakePorts(readyRequest(true, 2));
        protectedFake.fields = new ArrayList<>(List.of(new CropRoundScheduler.FieldStatus("field-main", true, true,
                false, 0L)));
        protectedFake.protectedSource = true;
        CropTaskDriver protectedDriver = new CropTaskDriver(protectedFake, protectedStore, ScopeId.solo("p124-test"));
        FakeContext protectedContext = new FakeContext(spec(params(true, 10, 3)));
        protectedDriver.onStart(protectedContext);
        protectedDriver.onTick(protectedContext);
        assertTrue(protectedContext.instructions.isEmpty());
        assertEquals("207", protectedContext.failures.get(0).args().get("code"));

        MemDataStore blockedStore = new MemDataStore();
        CropTaskDriver blockedDriver = new CropTaskDriver(new FakePorts(null), blockedStore, ScopeId.solo("p124-test"));
        FakeContext blocked = new FakeContext(spec(params(false, 10, 3)));
        blockedDriver.onStart(blocked);
        blockedDriver.onTick(blocked);
        assertTrue(blocked.instructions.isEmpty());
        assertEquals("202", blocked.failures.get(0).args().get("code"));
        assertTrue(blocked.failures.get(0).retryable(), "BLOCKED plan is retryable diagnostic 202");
    }

    @Test
    void versionedCodecsRejectUnknownOrTooNewAndCorruptSeedBankIsQuarantinedWithoutOverwrite() {
        CropRunCodec runCodec = new CropRunCodec();
        CropRunRecord record = new CropRunRecord(1, "task-1", "plan-1", List.of(0, 1), 2, 1, 0L, 44L);
        Json.Obj encoded = (Json.Obj) runCodec.encode(new EncodeContext(CropRunCodec.KIND, "scope"), record);
        assertEquals(record, runCodec.decode(new DecodeContext(CropRunCodec.KIND, "scope"), encoded));
        assertThrows(DataCodecException.class, () -> runCodec.decode(new DecodeContext(CropRunCodec.KIND, "scope"),
                new Json.Obj(Map.of("schemaVersion", new Json.Num(java.math.BigDecimal.valueOf(2))))));
        Map<String, Json> extra = new LinkedHashMap<>(encoded.fields());
        extra.put("unknown", new Json.Str("x"));
        assertThrows(DataCodecException.class, () -> runCodec.decode(new DecodeContext(CropRunCodec.KIND, "scope"),
                new Json.Obj(extra)));
        assertEquals("crops-run", CropRunCodec.kindSpec().kind());
        assertEquals("crops", CropRunCodec.kindSpec().ownerModule());
        assertEquals("crops-seedbank", CropSeedBankCodec.kindSpec().kind());
        assertTrue(CropSeedBankCodec.kindSpec().moduleNamespace());

        CropSeedBankCodec bankCodec = new CropSeedBankCodec();
        CropSeedBankView view = CropSeedBankView.empty().append(new CropSeedBankView.SeedEntry("test:seed",
                SPECIES.canonical(), "harvest-1", "receipt-1", 10L));
        assertEquals(view, bankCodec.decode(new DecodeContext(CropSeedBankCodec.KIND, "scope"),
                bankCodec.encode(new EncodeContext(CropSeedBankCodec.KIND, "scope"), view)));
        assertEquals(1, view.append(new CropSeedBankView.SeedEntry("test:seed", SPECIES.canonical(), "harvest-1",
                "duplicate", 11L)).entries().size());
        assertTrue(view.asStockMap().isEmpty());

        MemDataStore corruptStore = new MemDataStore();
        ScopeId scope = ScopeId.solo("p124-corrupt");
        CorruptKindSeed(corruptStore, scope);
        CropSeedBankStore bank = new CropSeedBankStore(corruptStore, scope);
        CropSeedBankStore.LoadResult load = bank.load();
        assertTrue(load.corrupt());
        Object original = corruptStore.raw.get(CropSeedBankCodec.KIND + ":seedbank");
        CropSeedBankStore.AppendResult append = bank.append(view.entries().get(0));
        assertFalse(append.saved());
        assertSame(original, corruptStore.raw.get(CropSeedBankCodec.KIND + ":seedbank"),
                "corrupt seed bank is never overwritten");
    }

    private static void CorruptKindSeed(MemDataStore store, ScopeId scope) {
        String key = CropSeedBankCodec.KIND + ":seedbank";
        store.raw.put(key, "raw-corrupt-json");
    }

    @Test
    void missingOrTooNewRunRecordFails206BeforeAnyActionAndNoPositionalDataEscapes() {
        MemDataStore store = new MemDataStore();
        FakePorts fake = new FakePorts(readyRequest(false, 1));
        CropTaskDriver driver = new CropTaskDriver(fake, store, ScopeId.solo("p124-test"));
        FakeContext context = new FakeContext(spec(params(false, 10, 3)));
        store.raw.put(CropRunCodec.KIND + ":" + context.id.canonical(), "too-new");
        driver.onStart(context);
        assertTrue(context.instructions.isEmpty());
        assertEquals("rts.crops.driver.diag.206", context.failures.get(0).messageKey());
        assertFalse(context.failures.get(0).args().containsKey("x"));
        assertFalse(context.failures.get(0).args().containsKey("z"));
        assertFalse(context.failures.get(0).args().containsKey("seed"));
    }
}
