package com.gtnhrts.rts.addons.exploration.mining;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionProgress;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.PlayerView;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** Pure test fixtures for measured-ore selection, guards and the mining driver (no client). */
final class MiningFixtures {
    public static final String ORE_KEY = "mod:ore";
    public static final StorageId RETURN_STORAGE = new StorageId("v1/test/CHEST/0/0/0/0");
    public static final TaskId TASK = TaskId.of(UUID.fromString("00000000-0000-0000-0000-000000000118"));
    public static final BlockPos TARGET = new BlockPos(0, 65, 0);
    public static final BlockPos STAND = new BlockPos(0, 65, 1);
    public static final BlockPos SAFE_GOAL = new BlockPos(0, 65, 2);
    public static final Observation OBS = new Observation(10L, 1L, "test", Confidence.CONFIRMED);

    private MiningFixtures() {
    }

    public static BlockView air(BlockPos pos) {
        return block(pos, "minecraft:air", true, true, false, false);
    }

    public static BlockView stone(BlockPos pos) {
        return block(pos, "minecraft:stone", true, false, true, true);
    }

    public static BlockView ore(BlockPos pos, String oreKey) {
        return block(pos, oreKey, true, false, false, true);
    }

    public static BlockView block(BlockPos pos, String blockId, boolean loaded, boolean passable, boolean standable,
            boolean blocksSight, String... tags) {
        return new BlockView(pos, blockId, blockId + "#default", loaded, passable, standable, blocksSight, false, false,
                java.util.Set.of(tags), OBS);
    }

    public static BlockView hazard(BlockPos pos, String blockId, String... tags) {
        return block(pos, blockId, true, true, false, false, tags);
    }

    public static WorldSnapshot world(BlockPos feet, BlockView... blocks) {
        return new WorldSnapshot(7L, 0, 50L, OBS,
                new PlayerView(new WorldPos(0, new BlockPos(feet.x(), feet.y() + 1, feet.z())),
                        new WorldPos(0, feet), com.gtnhrts.rts.api.world.BlockFace.NORTH, true, false, 0L),
                List.of(blocks), List.of());
    }

    public static WorldSnapshot validWorld() {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        map.put(TARGET, ore(TARGET, ORE_KEY));
        map.put(new BlockPos(0, 64, 0), stone(new BlockPos(0, 64, 0)));
        map.put(new BlockPos(0, 66, 0), air(new BlockPos(0, 66, 0)));
        map.put(new BlockPos(0, 65, -1), air(new BlockPos(0, 65, -1)));
        map.put(STAND, air(STAND));
        map.put(new BlockPos(-1, 65, 0), air(new BlockPos(-1, 65, 0)));
        map.put(new BlockPos(1, 65, 0), air(new BlockPos(1, 65, 0)));
        map.put(new BlockPos(0, 64, 1), stone(new BlockPos(0, 64, 1)));
        map.put(new BlockPos(0, 66, 1), air(new BlockPos(0, 66, 1)));
        map.put(SAFE_GOAL, air(SAFE_GOAL));
        map.put(new BlockPos(0, 66, 2), air(new BlockPos(0, 66, 2)));
        map.put(new BlockPos(0, 64, 2), stone(new BlockPos(0, 64, 2)));
        return world(STAND, map.values().toArray(BlockView[]::new));
    }

    public static WorldSnapshot worldWithExtra(WorldSnapshot base, BlockView replacement) {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        for (BlockView block : base.blocks()) map.put(block.pos(), block);
        map.put(replacement.pos(), replacement);
        return world(STAND, map.values().toArray(BlockView[]::new));
    }

    public static WorldSnapshot worldWithout(BlockPos... removed) {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        for (BlockView block : validWorld().blocks()) map.put(block.pos(), block);
        for (BlockPos pos : removed) map.remove(pos);
        return world(STAND, map.values().toArray(BlockView[]::new));
    }

    public static List<BlockPos> validSafePositions() {
        return List.of(SAFE_GOAL);
    }

    public static Deposit deposit(String id, EvidenceGrade grade) {
        String modelId = grade == EvidenceGrade.PREDICTED ? "model" : null;
        String modelVersion = grade == EvidenceGrade.PREDICTED ? "1" : null;
        String modelDigest = grade == EvidenceGrade.PREDICTED ? "digest" : null;
        String depletion = grade == EvidenceGrade.DEPLETED ? "recheck-gone" : null;
        return new Deposit(id, DepositKind.VEIN, 0, ScanScope.at(TARGET), ORE_KEY, null, grade, 1, 1L, 1L, "test",
                null, null, modelId, modelVersion, modelDigest, depletion);
    }

    public static SurveySnapshot survey(Deposit... deposits) {
        return new SurveySnapshot("scope:test", 0, 1L, List.of(deposits), List.of(), List.of());
    }

    public static MiningTaskRequest request(int maxOreBlocks) {
        return new MiningTaskRequest("dep-1", 0, maxOreBlocks, RETURN_STORAGE, MiningPolicy.standard());
    }

    public static TaskSpec spec(MiningTaskRequest request) {
        LinkedHashMap<String, String> params = new LinkedHashMap<>();
        params.put(MiningTaskRequest.KEY_DEPOSIT_ID, request.depositId());
        params.put(MiningTaskRequest.KEY_DIMENSION, Integer.toString(request.dimension()));
        params.put(MiningTaskRequest.KEY_MAX_ORE_BLOCKS, Integer.toString(request.maxOreBlocks()));
        params.put(MiningTaskRequest.KEY_RETURN_STORAGE, request.returnStorage().value());
        return new TaskSpec(MiningTaskDriver.TASK_KIND, "rts.exploration.mining.title", null, params);
    }
}

/** Controllable in-memory ports for pure mining driver tests; no world/client/thread/IO. */
final class FakeMiningPorts implements MiningPorts.WorldPort, MiningPorts.InventoryPort,
        MiningPorts.SurveyPort, MiningPorts.ControlPort {
    public WorldSnapshot snapshot = MiningFixtures.validWorld();
    public List<BlockPos> safePositions = new ArrayList<>(MiningFixtures.validSafePositions());
    public boolean externalHazard;
    public int freeSlots = 10;
    public int totalSlots = 36;
    public List<ToolGuard.Tool> tools = new ArrayList<>(List.of(new ToolGuard.Tool("mod:pickaxe", "pickaxe", true, true,
            100, 200)));
    public SurveySnapshot survey = MiningFixtures.survey(MiningFixtures.deposit("dep-1", com.gtnhrts.rts.api.exploration.EvidenceGrade.MEASURED));
    public boolean recordBrokenResult = true;
    public int recordedBroken;
    public int recordedDepleted;
    public final List<String> events = new ArrayList<>();
    public boolean controlAuto = true;
    public boolean leasePresent = true;
    public boolean returnAvailable = true;
    public boolean returnRegistered = true;
    public boolean storageReady = true;
    public final List<Instruction> instructionsCreated = new ArrayList<>();
    public final ActionPortImpl action = new ActionPortImpl();
    public final ReturnPortImpl returns = new ReturnPortImpl();

    public MiningPorts ports() {
        return new MiningPorts(this, this, action, returns, this, this);
    }

    @Override
    public WorldSnapshot freshSnapshot() {
        return snapshot;
    }

    @Override
    public List<BlockPos> safePositions(StorageId returnStorage, BlockPos from, WorldSnapshot world) {
        return List.copyOf(safePositions);
    }

    @Override
    public boolean externalHazard(BlockPos standPos, WorldSnapshot world) {
        return externalHazard;
    }

    @Override
    public MiningPorts.InventoryView read() {
        return new MiningPorts.InventoryView(freeSlots, totalSlots, List.copyOf(tools));
    }

    @Override
    public SurveySnapshot snapshot(int dimension) {
        return survey;
    }

    @Override
    public boolean recordBroken(String depositId, OreFaceSelector.OreFace face, long tick, int confirmedBroken) {
        recordedBroken++;
        events.add("recordBroken:" + depositId + ":" + tick + ":" + confirmedBroken);
        return recordBrokenResult;
    }

    @Override
    public boolean markDepleted(String depositId, String reason, long tick, OreFaceSelector.OreFace lastFace) {
        recordedDepleted++;
        events.add("markDepleted:" + depositId + ":" + tick);
        return true;
    }

    @Override
    public boolean canAutoRun() {
        return controlAuto;
    }

    @Override
    public Optional<ControlLease> activeLease(TaskId taskId) {
        return leasePresent ? Optional.of(new ControlLease(1L, taskId, 0L, 0L)) : Optional.empty();
    }

    public final class ActionPortImpl implements MiningPorts.ActionPort {
        public String breakKind = MiningPorts.BREAK_KIND;
        public boolean breakRegistered = true;
        public String requiredToolClass = "pickaxe";
        public MiningPorts.ActionReceipt breakReceipt;

        @Override
        public String breakKind() {
            return breakKind;
        }

        @Override
        public boolean registered(String instructionKind) {
            return breakRegistered && breakKind.equals(instructionKind);
        }

        @Override
        public String requiredToolClass(OreFaceSelector.OreFace face) {
            return requiredToolClass;
        }

        @Override
        public Instruction breakInstruction(TaskId taskId, InstructionId instructionId, OreFaceSelector.OreFace face,
                ToolGuard.Choice tool, MiningPolicy policy) {
            Map<String, String> args = Map.of("dim", "0", "x", Integer.toString(face.pos().x()), "y",
                    Integer.toString(face.pos().y()), "z", Integer.toString(face.pos().z()), "face",
                    face.face().name(), "toolClass", "pickaxe");
            Instruction instruction = new Instruction(instructionId, taskId, breakKind, args,
                    InstructionPolicy.world(policy.maxTicks(), false));
            instructionsCreated.add(instruction);
            events.add("breakInstruction:" + instructionId.canonical());
            return instruction;
        }

        @Override
        public MiningPorts.ActionReceipt receipt(InstructionResult result) {
            if (breakReceipt != null) return breakReceipt;
            if (result.status() == com.gtnhrts.rts.api.core.InstructionStatus.UNCERTAIN) {
                return new MiningPorts.ActionReceipt(MiningPorts.ActionType.BREAK, ReceiptStatus.UNCONFIRMED, 0,
                        "mod:ore", result.observedAtTick(), "fake:uncertain");
            }
            if (result.status() == com.gtnhrts.rts.api.core.InstructionStatus.FAILED) {
                return new MiningPorts.ActionReceipt(MiningPorts.ActionType.BREAK, ReceiptStatus.FAILED, 0,
                        "mod:ore", result.observedAtTick(), "fake:failed");
            }
            ReceiptStatus status = result.status() == com.gtnhrts.rts.api.core.InstructionStatus.PARTIAL
                    ? ReceiptStatus.PARTIAL : ReceiptStatus.CONFIRMED;
            return new MiningPorts.ActionReceipt(MiningPorts.ActionType.BREAK, status, 1, "mod:ore",
                    result.observedAtTick(), "fake:break");
        }
    }

    public final class ReturnPortImpl implements MiningPorts.ReturnPort {
        public String returnKind = MiningPorts.RETURN_KIND;
        public MiningPorts.ActionReceipt returnReceipt;

        @Override
        public boolean available() {
            return FakeMiningPorts.this.returnAvailable;
        }

        @Override
        public String returnKind() {
            return returnKind;
        }

        @Override
        public boolean registered() {
            return FakeMiningPorts.this.returnRegistered;
        }

        @Override
        public boolean storageReady(StorageId storage, TaskId taskId) {
            return FakeMiningPorts.this.storageReady;
        }

        @Override
        public Instruction returnInstruction(TaskId taskId, InstructionId instructionId, StorageId storage,
                Map<String, Integer> confirmedOreKeys, MiningPolicy policy) {
            Map<String, String> args = Map.of("flow.kind", "DEPOSIT", "flow.id", "mining:" + instructionId.canonical(),
                    "target", storage.value());
            Instruction instruction = new Instruction(instructionId, taskId, returnKind, args,
                    InstructionPolicy.world(policy.maxTicks(), false));
            instructionsCreated.add(instruction);
            events.add("returnInstruction:" + instructionId.canonical());
            return instruction;
        }

        @Override
        public MiningPorts.ActionReceipt receipt(InstructionResult result) {
            if (returnReceipt != null) return returnReceipt;
            if (result.status() == com.gtnhrts.rts.api.core.InstructionStatus.UNCERTAIN) {
                return new MiningPorts.ActionReceipt(MiningPorts.ActionType.RETURN, ReceiptStatus.UNCONFIRMED, 0,
                        "ore", result.observedAtTick(), "fake:uncertain");
            }
            if (result.status() == com.gtnhrts.rts.api.core.InstructionStatus.FAILED) {
                return new MiningPorts.ActionReceipt(MiningPorts.ActionType.RETURN, ReceiptStatus.FAILED, 0,
                        "ore", result.observedAtTick(), "fake:failed");
            }
            ReceiptStatus status = result.status() == com.gtnhrts.rts.api.core.InstructionStatus.PARTIAL
                    ? ReceiptStatus.PARTIAL : ReceiptStatus.CONFIRMED;
            return new MiningPorts.ActionReceipt(MiningPorts.ActionType.RETURN, status, 1, "ore",
                    result.observedAtTick(), "fake:return");
        }
    }
}

/** P118 pure measured-or-exposed face selection and stable deterministic ordering. */
final class OreFaceSelectorTest {
    private final OreFaceSelector selector = new OreFaceSelector();

    @Test
    void measuredVisibleLoadedOreSelectsNearestDeterministicFaceAndNeverInventsOre() {
        MiningTaskRequest request = MiningFixtures.request(4);
        var survey = MiningFixtures.survey(MiningFixtures.deposit("dep-1", EvidenceGrade.MEASURED));
        OreFaceSelector.Selection first = selector.select(request, MiningFixtures.validWorld(), survey,
                MiningPolicy.standard());
        assertTrue(first.face().isPresent());
        assertEquals(MiningStopReason.class, first.stopReason() == null ? MiningStopReason.class : first.stopReason().getClass());
        OreFaceSelector.OreFace face = first.face().get();
        assertEquals(MiningFixtures.TARGET, face.pos());
        assertEquals(BlockFace.SOUTH, face.face());
        assertEquals(MiningFixtures.STAND, face.accessPos());
        assertEquals(MiningFixtures.ORE_KEY, face.oreKey());
        assertEquals(0L, face.distance());
        OreFaceSelector.Selection again = selector.select(request, MiningFixtures.validWorld(), survey,
                MiningPolicy.standard());
        assertEquals(first, again, "same snapshot/survey/request is stable and random-free");
    }

    @Test
    void predictedInferredUnknownOrDepletedDepositIsNeverATarget() {
        for (EvidenceGrade grade : List.of(EvidenceGrade.PREDICTED, EvidenceGrade.INFERRED, EvidenceGrade.UNKNOWN)) {
            OreFaceSelector.Selection result = selector.select(MiningFixtures.request(4), MiningFixtures.validWorld(),
                    MiningFixtures.survey(MiningFixtures.deposit("dep-1", grade)), MiningPolicy.standard());
            assertTrue(result.face().isEmpty(), grade.name());
            assertEquals(MiningStopReason.NO_MEASURED_TARGET, result.stopReason(), grade.name());
        }
        OreFaceSelector.Selection depleted = selector.select(MiningFixtures.request(4), MiningFixtures.validWorld(),
                MiningFixtures.survey(MiningFixtures.deposit("dep-1", EvidenceGrade.DEPLETED)),
                MiningPolicy.standard());
        assertTrue(depleted.face().isEmpty());
        assertEquals(MiningStopReason.DEPLETED, depleted.stopReason());
        OreFaceSelector.Selection missing = selector.select(MiningFixtures.request(4), MiningFixtures.validWorld(),
                MiningFixtures.survey(MiningFixtures.deposit("other", EvidenceGrade.MEASURED)),
                MiningPolicy.standard());
        assertTrue(missing.face().isEmpty());
        assertEquals(MiningStopReason.NO_MEASURED_TARGET, missing.stopReason());
    }

    @Test
    void hiddenUnloadedAirAndDifferentOreAreNotSelectableAndNotMarkedDepleted() {
        var survey = MiningFixtures.survey(MiningFixtures.deposit("dep-1", EvidenceGrade.MEASURED));
        MiningFixtures.worldWithout(MiningFixtures.TARGET).blocks(); // unchanged fixture construction smoke
        OreFaceSelector.Selection hidden = selector.select(MiningFixtures.request(4),
                MiningFixtures.worldWithout(new BlockPos(0, 64, 0), new BlockPos(0, 66, 0), new BlockPos(0, 65, -1),
                        MiningFixtures.STAND, new BlockPos(-1, 65, 0), new BlockPos(1, 65, 0)),
                survey, MiningPolicy.standard());
        assertTrue(hidden.face().isEmpty());
        assertEquals(MiningStopReason.NO_EXPOSED_FACE, hidden.stopReason());
        OreFaceSelector.Selection unloaded = selector.select(MiningFixtures.request(4),
                MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                        MiningFixtures.block(MiningFixtures.TARGET, MiningFixtures.ORE_KEY, false, false, false, true)),
                survey, MiningPolicy.standard());
        assertEquals(MiningStopReason.NO_EXPOSED_FACE, unloaded.stopReason());
        OreFaceSelector.Selection air = selector.select(MiningFixtures.request(4),
                MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                        MiningFixtures.air(MiningFixtures.TARGET)), survey, MiningPolicy.standard());
        assertEquals(MiningStopReason.NO_EXPOSED_FACE, air.stopReason());
        OreFaceSelector.Selection wrongOre = selector.select(MiningFixtures.request(4),
                MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                        MiningFixtures.ore(MiningFixtures.TARGET, "mod:other_ore")), survey, MiningPolicy.standard());
        assertEquals(MiningStopReason.NO_EXPOSED_FACE, wrongOre.stopReason());
        assertTrue(hidden.face().isEmpty() && unloaded.face().isEmpty() && air.face().isEmpty()
                && wrongOre.face().isEmpty());
    }

    @Test
    void wrongDimensionIsStaleNotMeasuredAndHazardousAccessFacesAreNeverChosen() {
        var survey = MiningFixtures.survey(MiningFixtures.deposit("dep-1", EvidenceGrade.MEASURED));
        MiningTaskRequest wrongDimension = new MiningTaskRequest("dep-1", 1, 4, MiningFixtures.RETURN_STORAGE,
                MiningPolicy.standard());
        OreFaceSelector.Selection stale = selector.select(wrongDimension, MiningFixtures.validWorld(), survey,
                MiningPolicy.standard());
        assertEquals(MiningStopReason.DEPOSIT_STALE, stale.stopReason());
        var hazard = MiningFixtures.hazard(MiningFixtures.STAND, "minecraft:lava", "rts:hazard");
        OreFaceSelector.Selection safer = selector.select(MiningFixtures.request(4),
                MiningFixtures.worldWithExtra(MiningFixtures.validWorld(), hazard), survey, MiningPolicy.standard());
        assertTrue(safer.face().isPresent(), "another non-hazardous face is still selectable");
        assertNotEquals(BlockFace.SOUTH, safer.face().get().face());
        var allHazard = MiningFixtures.validWorld();
        for (BlockPos pos : List.of(new BlockPos(0, 66, 0), new BlockPos(0, 65, -1), MiningFixtures.STAND,
                new BlockPos(-1, 65, 0), new BlockPos(1, 65, 0))) {
            allHazard = MiningFixtures.worldWithExtra(allHazard,
                    MiningFixtures.hazard(pos, "minecraft:lava", "rts:hazard"));
        }
        OreFaceSelector.Selection blocked = selector.select(MiningFixtures.request(4), allHazard, survey,
                MiningPolicy.standard());
        assertTrue(blocked.face().isEmpty());
        assertEquals(MiningStopReason.HAZARD, blocked.stopReason());
    }
}

/** P118 pure tool/inventory safety, hazard refusal and walk-only retreat tests. */
final class SafetyRetreatTest {
    private final MiningPolicy policy = MiningPolicy.standard();

    private static OreFaceSelector.OreFace face(BlockPos target, BlockFace face, BlockPos access) {
        return new OreFaceSelector.OreFace(target, face, access, MiningFixtures.ORE_KEY, 0L, MiningFixtures.OBS);
    }

    @Test
    void validLoadedStandAndWalkableRetreatAllowSafeBreak() {
        RetreatPlanner.Route route = RetreatPlanner.plan(MiningFixtures.validWorld(), MiningFixtures.STAND,
                MiningFixtures.validSafePositions(), policy);
        assertTrue(route.safe());
        assertEquals("", route.blockerCode());
        assertEquals(List.of(MiningFixtures.STAND, MiningFixtures.SAFE_GOAL), route.steps());
        assertEquals(1, route.ticks());
        assertEquals(MiningFixtures.SAFE_GOAL, route.goal());
        MiningSafetyGuard.Decision safe = MiningSafetyGuard.evaluate(MiningFixtures.validWorld(),
                face(MiningFixtures.TARGET, BlockFace.SOUTH, MiningFixtures.STAND), MiningFixtures.STAND, route, false,
                policy);
        assertTrue(safe.safe());
        assertNull(safe.reason());
        assertEquals("safe", safe.detail());
    }

    @Test
    void hazardNeighbourExternalDangerAndSupportUnderPlayerAreRejectedBeforeBreaking() {
        RetreatPlanner.Route route = RetreatPlanner.plan(MiningFixtures.validWorld(), MiningFixtures.STAND,
                MiningFixtures.validSafePositions(), policy);
        OreFaceSelector.OreFace south = face(MiningFixtures.TARGET, BlockFace.SOUTH, MiningFixtures.STAND);
        var lava = MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                MiningFixtures.hazard(new BlockPos(-1, 65, 0), "minecraft:lava", "rts:hazard"));
        MiningSafetyGuard.Decision hazard = MiningSafetyGuard.evaluate(lava, south, MiningFixtures.STAND, route, false,
                policy);
        assertFalse(hazard.safe());
        assertEquals(MiningStopReason.HAZARD, hazard.reason());
        MiningSafetyGuard.Decision external = MiningSafetyGuard.evaluate(MiningFixtures.validWorld(), south,
                MiningFixtures.STAND, route, true, policy);
        assertFalse(external.safe());
        assertEquals(MiningStopReason.HAZARD, external.reason());
        var falling = MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                MiningFixtures.hazard(new BlockPos(0, 66, 0), "minecraft:sand", "rts:falling"));
        assertEquals(MiningStopReason.HAZARD, MiningSafetyGuard.evaluate(falling, south, MiningFixtures.STAND, route,
                false, policy).reason());
        var missing = MiningFixtures.worldWithout(new BlockPos(0, 66, 0));
        assertEquals(MiningStopReason.HAZARD, MiningSafetyGuard.evaluate(missing, south, MiningFixtures.STAND, route,
                false, policy).reason());
        OreFaceSelector.OreFace support = face(new BlockPos(0, 64, 1), BlockFace.UP, MiningFixtures.STAND);
        MiningSafetyGuard.Decision supportResult = MiningSafetyGuard.evaluate(MiningFixtures.validWorld(), support,
                MiningFixtures.STAND, route, false, policy);
        assertFalse(supportResult.safe());
        assertEquals(MiningStopReason.HAZARD, supportResult.reason());
        assertEquals("support-under-player", supportResult.detail());
    }

    @Test
    void noWalkableRetreatHazardPathOrTooLongPathNeverAllowsBreaking() {
        RetreatPlanner.Route none = RetreatPlanner.plan(MiningFixtures.validWorld(), MiningFixtures.STAND, List.of(),
                policy);
        assertFalse(none.safe());
        assertEquals("NO_SAFE_ROUTE", none.blockerCode());
        assertTrue(none.steps().isEmpty());
        var noFloor = MiningFixtures.worldWithout(new BlockPos(0, 64, 2));
        assertFalse(RetreatPlanner.plan(noFloor, MiningFixtures.STAND, MiningFixtures.validSafePositions(), policy)
                .safe(), "cannot pillar or dig a floor to reach a goal");
        var blockedGoal = MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                MiningFixtures.hazard(MiningFixtures.SAFE_GOAL, "minecraft:lava", "rts:hazard"));
        assertFalse(RetreatPlanner.plan(blockedGoal, MiningFixtures.STAND, MiningFixtures.validSafePositions(), policy)
                .safe());
        MiningSafetyGuard.Decision noRoute = MiningSafetyGuard.evaluate(MiningFixtures.validWorld(),
                face(MiningFixtures.TARGET, BlockFace.SOUTH, MiningFixtures.STAND), MiningFixtures.STAND, none, false,
                policy);
        assertFalse(noRoute.safe());
        assertEquals(MiningStopReason.NO_SAFE_ROUTE, noRoute.reason());

        BlockPos farther = new BlockPos(0, 65, 3);
        var longWorld = MiningFixtures.worldWithExtra(MiningFixtures.worldWithExtra(MiningFixtures.validWorld(),
                MiningFixtures.air(farther)), MiningFixtures.stone(new BlockPos(0, 64, 3)));
        longWorld = MiningFixtures.worldWithExtra(longWorld, MiningFixtures.air(new BlockPos(0, 66, 3)));
        RetreatPlanner.Route longRoute = RetreatPlanner.plan(longWorld, MiningFixtures.STAND, List.of(farther), policy);
        assertTrue(longRoute.safe());
        assertEquals(2, longRoute.ticks());
        MiningPolicy shortRetreat = new MiningPolicy(64, 12000, 200, 3, 4, 8, 3, 1);
        assertFalse(RetreatPlanner.plan(longWorld, MiningFixtures.STAND, List.of(farther), shortRetreat).safe());
        RetreatPlanner.Route preferredFallback = RetreatPlanner.plan(MiningFixtures.validWorld(),
                MiningFixtures.STAND, List.of(new BlockPos(99, 65, 99), MiningFixtures.SAFE_GOAL), policy);
        assertTrue(preferredFallback.safe());
        assertEquals(MiningFixtures.SAFE_GOAL, preferredFallback.goal());
    }

    @Test
    void safeStandMustBeLoadedPassableWithSolidBelowAndHeadroom() {
        assertFalse(RetreatPlanner.plan(MiningFixtures.worldWithout(MiningFixtures.STAND), MiningFixtures.STAND,
                MiningFixtures.validSafePositions(), policy).safe(), "unloaded/missing stand is never safe");
        assertFalse(RetreatPlanner.plan(MiningFixtures.worldWithout(new BlockPos(0, 66, 1)), MiningFixtures.STAND,
                MiningFixtures.validSafePositions(), policy).safe(), "no headroom is never safe");
        assertFalse(RetreatPlanner.plan(MiningFixtures.worldWithout(new BlockPos(0, 64, 1)), MiningFixtures.STAND,
                MiningFixtures.validSafePositions(), policy).safe(), "missing support below is never safe");
    }

    @Test
    void wrongToolAndDurabilityReserveStopWithoutCraftingOrRepair() {
        ToolGuard.Tool pick = new ToolGuard.Tool("mod:pickaxe", "pickaxe", true, true, 100, 200);
        ToolGuard.Tool wrong = new ToolGuard.Tool("mod:sword", "sword", true, false, 100, 200);
        ToolGuard.Tool low = new ToolGuard.Tool("mod:pickaxe", "pickaxe", true, true, 8, 200);
        ToolGuard.Choice ok = ToolGuard.choose(List.of(wrong, pick), policy, "pickaxe");
        assertTrue(ok.usable());
        assertNull(ok.reason());
        assertEquals("mod:pickaxe", ok.itemId());
        ToolGuard.Choice missing = ToolGuard.choose(List.of(wrong), policy, "pickaxe");
        assertFalse(missing.usable());
        assertEquals(MiningStopReason.TOOL_MISSING, missing.reason());
        assertNull(missing.itemId());
        ToolGuard.Choice lowChoice = ToolGuard.choose(List.of(low, wrong), policy, "pickaxe");
        assertFalse(lowChoice.usable());
        assertEquals(MiningStopReason.TOOL_LOW, lowChoice.reason());
        ToolGuard.Choice noClass = ToolGuard.choose(List.of(pick), policy, " ");
        assertEquals(MiningStopReason.TOOL_MISSING, noClass.reason());
        ToolGuard.Choice absent = ToolGuard.choose(List.of(new ToolGuard.Tool("mod:pickaxe", "pickaxe", false, true,
                100, 200)), policy, "pickaxe");
        assertEquals(MiningStopReason.TOOL_MISSING, absent.reason());
        assertTrue(ToolGuard.canBreak(pick, policy, "pickaxe"));
        assertFalse(ToolGuard.canBreak(low, policy, "pickaxe"), "durability at reserve is not enough");
        assertFalse(ToolGuard.canBreak(wrong, policy, "pickaxe"));
    }

    @Test
    void inventoryThresholdRequestsReturnButNeverDropsOrMovesItemsHere() {
        InventoryGuard.Decision low = InventoryGuard.evaluate(4, 36, policy, false);
        assertFalse(low.canBreak());
        assertTrue(low.returnRequired());
        assertEquals(MiningStopReason.INVENTORY_FULL, low.reason());
        InventoryGuard.Decision ok = InventoryGuard.evaluate(5, 36, policy, false);
        assertTrue(ok.canBreak());
        assertFalse(ok.returnRequired());
        assertNull(ok.reason());
        InventoryGuard.Decision finished = InventoryGuard.evaluate(20, 36, policy, true);
        assertFalse(finished.canBreak());
        assertTrue(finished.returnRequired());
        assertNull(finished.reason());
        assertEquals(3, InventoryGuard.afterAdd(5, 36, 2));
        assertThrows(IllegalArgumentException.class, () -> InventoryGuard.afterAdd(1, 36, 2));
        assertThrows(IllegalArgumentException.class, () -> InventoryGuard.evaluate(37, 36, policy, false));
        assertFalse(InventoryGuard.canBreak(4, 36, policy));
    }
}

/** P118 pure no-progress window, strict task params, policy defaults and redacted diagnostics. */
final class NoProgressGuardTest {
    private final MiningPolicy policy = MiningPolicy.standard();

    @Test
    void confirmedProgressResetsAndInFlightOrMereElapsedTicksNeverCountAsProgress() {
        NoProgressGuard.State start = NoProgressGuard.start(0L);
        NoProgressGuard.Result before = NoProgressGuard.observe(start, 199L, false, false, policy);
        assertFalse(before.recheckRequested());
        assertFalse(before.stopped());
        assertEquals(0, before.state().noProgressWindows());
        NoProgressGuard.Result first = NoProgressGuard.observe(start, 200L, false, false, policy);
        assertTrue(first.recheckRequested());
        assertFalse(first.stopped());
        assertEquals(1, first.state().noProgressWindows());
        NoProgressGuard.Result second = NoProgressGuard.observe(first.state(), 400L, false, false, policy);
        assertTrue(second.recheckRequested());
        assertEquals(2, second.state().noProgressWindows());
        NoProgressGuard.Result exhausted = NoProgressGuard.observe(second.state(), 600L, false, false, policy);
        assertTrue(exhausted.stopped());
        assertFalse(exhausted.recheckRequested());
        assertEquals(MiningStopReason.NO_PROGRESS, exhausted.reason());
        assertEquals(3, exhausted.state().noProgressWindows());
        NoProgressGuard.Result repeated = NoProgressGuard.observe(exhausted.state(), 10_000L, true, false, policy);
        assertTrue(repeated.stopped(), "a stopped window cannot be revived or auto-retried");
        assertEquals(MiningStopReason.NO_PROGRESS, repeated.reason());

        NoProgressGuard.State inFlight = new NoProgressGuard.State(0L, 0, false);
        NoProgressGuard.Result waiting = NoProgressGuard.observe(inFlight, 2_000L, false, true, policy);
        assertFalse(waiting.recheckRequested());
        assertFalse(waiting.stopped());
        assertEquals(inFlight, waiting.state(), "in-flight time is not judged as a stuck no-progress window");
        NoProgressGuard.Result reset = NoProgressGuard.observe(second.state(), 650L, true, false, policy);
        assertFalse(reset.stopped());
        assertEquals(0, reset.state().noProgressWindows());
        assertEquals(650L, reset.state().windowStartTick());
        assertThrows(IllegalArgumentException.class,
                () -> NoProgressGuard.observe(reset.state(), 649L, false, false, policy));
        assertThrows(NullPointerException.class, () -> NoProgressGuard.observe(start, 1L, false, false, null));
    }

    @Test
    void taskParamsAllowOnlyExplicitNonPredictionFieldsAndRejectSeedOrUnknownKeys() {
        MiningTaskRequest request = MiningFixtures.request(4);
        TaskSpec spec = MiningFixtures.spec(request);
        assertEquals(request, MiningTaskRequest.decode(spec));
        assertEquals(MiningPolicy.standard(), request.policy());
        LinkedHashMap<String, String> missing = new LinkedHashMap<>(spec.params());
        missing.remove(MiningTaskRequest.KEY_RETURN_STORAGE);
        assertThrows(IllegalArgumentException.class, () -> MiningTaskRequest.decode(
                new TaskSpec(spec.kind(), spec.titleKey(), null, missing)));
        LinkedHashMap<String, String> unknown = new LinkedHashMap<>(spec.params());
        unknown.put("unexpected", "value");
        assertThrows(IllegalArgumentException.class, () -> MiningTaskRequest.decode(
                new TaskSpec(spec.kind(), spec.titleKey(), null, unknown)));
        for (String forbidden : new String[]{"seed", "seedId", "predictionId", "modelId", "estimatedGrade"}) {
            LinkedHashMap<String, String> bad = new LinkedHashMap<>(spec.params());
            bad.put(forbidden, "1");
            assertThrows(IllegalArgumentException.class, () -> MiningTaskRequest.decode(
                    new TaskSpec(spec.kind(), spec.titleKey(), null, bad)), forbidden);
        }
        for (String badNumber : new String[]{"0", "-1", "65", "abc"}) {
            LinkedHashMap<String, String> bad = new LinkedHashMap<>(spec.params());
            bad.put(MiningTaskRequest.KEY_MAX_ORE_BLOCKS, badNumber);
            assertThrows(IllegalArgumentException.class, () -> MiningTaskRequest.decode(
                    new TaskSpec(spec.kind(), spec.titleKey(), null, bad)), badNumber);
        }
        LinkedHashMap<String, String> badStorage = new LinkedHashMap<>(spec.params());
        badStorage.put(MiningTaskRequest.KEY_RETURN_STORAGE, "   ");
        assertThrows(IllegalArgumentException.class, () -> MiningTaskRequest.decode(
                new TaskSpec(spec.kind(), spec.titleKey(), null, badStorage)));
        assertThrows(IllegalArgumentException.class, () -> new MiningTaskRequest("", 0, 1,
                MiningFixtures.RETURN_STORAGE, policy));
    }

    @Test
    void policyDefaultsAndDiagnosticsStayDesensitizedWithNoCoordinatesOrSeed() {
        assertEquals(new MiningPolicy(64, 12000, 200, 3, 4, 8, 3, 600), policy);
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(0, 12000, 200, 3, 4, 8, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 0, 200, 3, 4, 8, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 12000, 0, 3, 4, 8, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 12000, 200, 0, 4, 8, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 12000, 200, 3, 65, 8, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 12000, 200, 3, 4, -1, 3, 600));
        assertThrows(IllegalArgumentException.class, () -> new MiningPolicy(64, 12000, 200, 3, 4, 8, 3, 0));
        MiningDiagnostics.Diagnostic diagnostic = MiningDiagnostics.of(MiningStopReason.HAZARD, 0, 2, 64);
        assertEquals("EXPLORATION.MINING.HAZARD", diagnostic.reasonCode());
        assertEquals("rts.exploration.mining.reason.hazard", diagnostic.messageKey());
        assertEquals(Map.of("dimension", "0", "reason", "HAZARD", "count", "2", "limit", "64"), diagnostic.args());
        assertFalse(diagnostic.args().keySet().stream().anyMatch(k -> k.contains("seed") || k.contains("coord")));
        assertEquals("EXPLORATION.MINING.NO_PROGRESS".
                toString(), MiningDiagnostics.reasonCode(MiningStopReason.NO_PROGRESS).toString());
        assertThrows(IllegalArgumentException.class, () -> new MiningDiagnostics.Diagnostic("BAD", "key",
                Map.of("reason", "x")));
        assertThrows(IllegalArgumentException.class, () -> new MiningDiagnostics.Diagnostic(
                "EXPLORATION.MINING.HAZARD", "key", Map.of("seed", "1")));
        MiningProgress p = MiningProgress.initial();
        assertEquals(new MiningProgress(1, 2, 3, 1), p.broken(1).collected(2, 1).position(3));
        assertThrows(IllegalArgumentException.class, () -> new MiningProgress(-1, 0, 0, 0));
    }
}

/** P118 driver lifecycle, staged receipts, control/lease, safety stops, recovery and no replay. */
final class MiningTaskDriverTest {
    private static TaskId nextTask() {
        return TaskId.of(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", taskSeq++)));
    }
    private static long taskSeq = 1;

    private static InstructionResult success(Instruction instruction, InstructionStatus status, long tick) {
        String code = status == InstructionStatus.FAILED ? "RTS-EXEC-008" : "";
        return new InstructionResult(instruction.id(), status, code, "rts.exploration.mining.action", Map.of("confirmed", "1"),
                tick);
    }

    private static InstructionResult uncertain(Instruction instruction, long tick) {
        return new InstructionResult(instruction.id(), InstructionStatus.UNCERTAIN, "RTS-EXEC-008",
                "rts.exploration.mining.uncertain", Map.of("unknown", "1"), tick);
    }

    private static void start(MiningTaskDriver driver, FakeContext context) {
        TaskSpec spec = context.spec();
        driver.onStart(context);
        assertNotNull(spec);
    }

    @Test
    void invalidRequestIsRejectedOnStartWithZeroActionsAndStrictTaskParams() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        LinkedHashMap<String, String> params = new LinkedHashMap<>(MiningFixtures.spec(MiningFixtures.request(1)).params());
        params.put("seedId", "42");
        TaskSpec badSpec = new TaskSpec(MiningTaskDriver.TASK_KIND, "rts.exploration.mining.title", null, params);
        FakeContext context = new FakeContext(nextTask(), badSpec);
        driver.onStart(context);
        assertNotNull(context.failure);
        assertEquals("rts.exploration.mining.invalid-task-params", context.failure.messageKey());
        assertEquals("RTS-CORE-001", context.failure.code());
        assertTrue(context.instructions.isEmpty());
        assertTrue(driver.status(context.id).isEmpty());
        assertTrue(fake.recordedBroken == 0 && fake.events.isEmpty());

        FakeContext missing = new FakeContext(nextTask(), new TaskSpec(MiningTaskDriver.TASK_KIND,
                "rts.exploration.mining.title", null, Map.of("depositId", "dep-1")));
        driver.onStart(missing);
        assertNotNull(missing.failure);
        assertTrue(missing.instructions.isEmpty());
    }

    @Test
    void onlyAutoWithLeaseSendsExactlyOneBreakAndControlLossWaitsWithoutReplay() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        driver.onStart(context);
        fake.controlAuto = false;
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty());
        assertEquals(List.of("rts.exploration.mining.reason.control_lost"), context.awaits);
        assertEquals(MiningStopReason.CONTROL_LOST, driver.status(context.id).orElseThrow().stopReason().orElseThrow());
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty(), "ticks while control is lost never issue a replay/new action");
        fake.controlAuto = true;
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty(), "control return alone does not auto-resume");
        driver.onResume(context);
        context.tick = 2L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        assertEquals("automation.break", context.instructions.get(0).kind());
        assertTrue(driver.status(context.id).orElseThrow().inFlight());
        driver.onTick(context);
        assertEquals(1, context.instructions.size(), "an in-flight instruction prevents stacking a second action");

        FakeMiningPorts noLease = new FakeMiningPorts();
        noLease.leasePresent = false;
        MiningTaskDriver leaseDriver = new MiningTaskDriver(noLease.ports());
        FakeContext leaseContext = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        leaseDriver.onStart(leaseContext);
        leaseDriver.onTick(leaseContext);
        assertTrue(leaseContext.instructions.isEmpty(), "AUTO without a valid ControlLease never sends an action");
        assertEquals("rts.exploration.mining.reason.control_lost", leaseContext.awaits.get(0));
    }

    @Test
    void onlyConfirmedBreakWritesSurveyThenFinalReturnCompletesAndNeverReplays() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        driver.onStart(context);
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        Instruction breakInstruction = context.instructions.get(0);
        assertEquals("automation.break", breakInstruction.kind());
        assertEquals(0, fake.recordedBroken, "sending an instruction is not a confirmed break");
        driver.onInstructionResult(context, success(breakInstruction, InstructionStatus.COMPLETED, 1L));
        MiningTaskDriver.Status afterBreak = driver.status(context.id).orElseThrow();
        assertEquals(new MiningProgress(1, 0, 0, 0), afterBreak.progress());
        assertEquals(1, fake.recordedBroken);
        assertFalse(afterBreak.inFlight());
        assertTrue(afterBreak.finalPhase());
        assertFalse(context.completed);
        assertFalse(afterBreak.stopped());

        context.tick = 2L;
        driver.onTick(context);
        assertEquals(2, context.instructions.size());
        Instruction returnInstruction = context.instructions.get(1);
        assertEquals("automation.deposit", returnInstruction.kind());
        assertFalse(context.completed, "return instruction requires its confirmed receipt before completion");
        driver.onInstructionResult(context, success(returnInstruction, InstructionStatus.COMPLETED, 2L));
        assertTrue(context.completed);
        assertEquals(new MiningProgress(1, 1, 0, 1), driver.status(context.id).orElseThrow().progress());
        context.tick = 3L;
        driver.onTick(context);
        assertEquals(2, context.instructions.size(), "completed task never issues another action");
        assertEquals(1, fake.recordedBroken);
    }

    @Test
    void partialBreakRecordsOnlyObservedAmountAndFailureStopsWithoutReplay() {
        FakeMiningPorts fake = new FakeMiningPorts();
        fake.action.breakReceipt = new MiningPorts.ActionReceipt(MiningPorts.ActionType.BREAK,
                com.gtnhrts.rts.api.plan.ReceiptStatus.PARTIAL, 1, "mod:ore", 1L, "partial-observed");
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(4)));
        driver.onStart(context);
        driver.onTick(context);
        Instruction instruction = context.instructions.get(0);
        driver.onInstructionResult(context, success(instruction, InstructionStatus.PARTIAL, 1L));
        MiningTaskDriver.Status status = driver.status(context.id).orElseThrow();
        assertEquals(1, status.progress().confirmedBroken(), "only the confirmed observed amount counts");
        assertEquals(1, fake.recordedBroken);
        assertFalse(status.finalPhase());
        context.tick = 2L;
        driver.onTick(context);
        assertEquals(2, context.instructions.size());

        FakeMiningPorts staleFake = new FakeMiningPorts();
        staleFake.action.breakReceipt = new MiningPorts.ActionReceipt(MiningPorts.ActionType.BREAK,
                com.gtnhrts.rts.api.plan.ReceiptStatus.STALE, 0, "mod:ore", 1L, "stale");
        MiningTaskDriver staleDriver = new MiningTaskDriver(staleFake.ports());
        FakeContext staleContext = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(4)));
        staleDriver.onStart(staleContext);
        staleDriver.onTick(staleContext);
        Instruction first = staleContext.instructions.get(0);
        staleDriver.onInstructionResult(staleContext, success(first, InstructionStatus.COMPLETED, 1L));
        assertEquals(MiningStopReason.DEPOSIT_STALE, staleDriver.status(staleContext.id).orElseThrow()
                .stopReason().orElseThrow());
        assertEquals(0, staleDriver.status(staleContext.id).orElseThrow().progress().confirmedBroken());
        assertEquals(0, staleFake.recordedBroken);
        staleContext.tick = 2L;
        staleDriver.onTick(staleContext);
        assertEquals(1, staleContext.instructions.size(), "stale receipt is never replayed");
    }

    @Test
    void missingLowToolInventoryStorageHazardNoRouteAndUnregisteredKindFailClosedWithoutAction() {
        record Scenario(String name, java.util.function.Consumer<FakeMiningPorts> setup) {
        }
        List<Scenario> scenarios = List.of(
                new Scenario("missing-tool", f -> f.tools.clear()),
                new Scenario("low-tool", f -> f.tools = new ArrayList<>(List.of(
                        new com.gtnhrts.rts.addons.exploration.mining.ToolGuard.Tool("mod:pickaxe", "pickaxe",
                                true, true, 8, 200)))),
                new Scenario("full-inventory", f -> f.freeSlots = 4),
                new Scenario("external-hazard", f -> f.externalHazard = true),
                new Scenario("no-route", f -> f.safePositions.clear()),
                new Scenario("unregistered-break", f -> f.action.breakRegistered = false),
                new Scenario("storage-blocked", f -> { f.freeSlots = 4; f.returnAvailable = false; }));
        for (Scenario scenario : scenarios) {
            FakeMiningPorts fake = new FakeMiningPorts();
            scenario.setup().accept(fake);
            MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
            FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
            driver.onStart(context);
            driver.onTick(context);
            assertTrue(context.instructions.isEmpty(), scenario.name());
            assertNotNull(context.failure, scenario.name());
            if (scenario.name().equals("unregistered-break")) {
                assertEquals("rts.exploration.mining.blocked", context.failure.messageKey());
                assertEquals("action-kind-unregistered", context.failure.args().get("reason"));
            } else {
                assertTrue(context.failure.messageKey().startsWith("rts.exploration.mining.reason."),
                        scenario.name());
            }
            MiningStopReason expected = switch (scenario.name()) {
                case "missing-tool" -> MiningStopReason.TOOL_MISSING;
                case "low-tool" -> MiningStopReason.TOOL_LOW;
                case "full-inventory", "storage-blocked" -> MiningStopReason.STORAGE_BLOCKED;
                case "external-hazard" -> MiningStopReason.HAZARD;
                case "no-route" -> MiningStopReason.NO_SAFE_ROUTE;
                default -> null;
            };
            if (expected != null) {
                assertEquals(expected, driver.status(context.id).orElseThrow().stopReason().orElseThrow(),
                        scenario.name());
            }
        }
    }

    @Test
    void uncertainOrUnconfirmedReceiptNeedsAttentionWithoutFailOrReplay() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        driver.onStart(context);
        driver.onTick(context);
        Instruction instruction = context.instructions.get(0);
        driver.onInstructionResult(context, uncertain(instruction, 1L));
        MiningTaskDriver.Status status = driver.status(context.id).orElseThrow();
        assertTrue(status.needsAttention());
        assertFalse(status.inFlight());
        assertEquals(MiningStopReason.DEPOSIT_UNCONFIRMED, status.stopReason().orElseThrow());
        assertEquals(0, status.progress().confirmedBroken());
        assertEquals(0, fake.recordedBroken);
        assertTrue(context.failures.isEmpty(), "UNCERTAIN is handed to C01 NEEDS_ATTENTION, not marked success");
        context.tick = 2L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size(), "unconfirmed action is never replayed");
        assertFalse(context.completed);
    }

    @Test
    void recoverIsReadOnlyAndUnconfirmedReportNeedsAttentionWithoutAutoMiningOrReturn() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        RecoveryReport report = new RecoveryReport(10L, List.of(), List.of(context.id),
                List.of(InstructionId.of(UUID.fromString("00000000-0000-0000-0000-000000000999"))),
                List.of("rts.exploration.mining.needs-attention"));
        driver.onRecover(context, report);
        MiningTaskDriver.Status status = driver.status(context.id).orElseThrow();
        assertTrue(status.needsAttention());
        assertEquals(MiningStopReason.DEPOSIT_UNCONFIRMED, status.stopReason().orElseThrow());
        assertTrue(context.instructions.isEmpty());
        assertTrue(context.awaits.isEmpty());
        assertFalse(context.completed);
        assertTrue(context.failures.isEmpty());
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty(), "recovery is reconcile-only, no automatic mining/return/replay");

        FakeMiningPorts cleanFake = new FakeMiningPorts();
        MiningTaskDriver cleanDriver = new MiningTaskDriver(cleanFake.ports());
        FakeContext cleanContext = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        cleanDriver.onRecover(cleanContext, new RecoveryReport(11L, List.of(), List.of(), List.of(), List.of()));
        assertTrue(cleanDriver.status(cleanContext.id).isPresent());
        cleanDriver.onTick(cleanContext);
        assertTrue(cleanContext.instructions.isEmpty(), "even a clean recovery never auto-starts mining");
        assertTrue(cleanContext.awaits.isEmpty());
        assertFalse(cleanContext.completed);
    }

    @Test
    void pauseResumeCancelAndMaxTicksPreventNewActions() {
        FakeMiningPorts fake = new FakeMiningPorts();
        MiningTaskDriver driver = new MiningTaskDriver(fake.ports());
        FakeContext context = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        driver.onStart(context);
        driver.onPause(context);
        driver.onTick(context);
        assertTrue(context.instructions.isEmpty());
        driver.onResume(context);
        driver.onTick(context);
        assertEquals(1, context.instructions.size());
        driver.onCancel(context);
        assertTrue(driver.status(context.id).orElseThrow().cancelled());
        context.tick = 2L;
        driver.onTick(context);
        assertEquals(1, context.instructions.size(), "cancel stops issuing new instructions");

        FakeMiningPorts expiredFake = new FakeMiningPorts();
        MiningTaskDriver expiredDriver = new MiningTaskDriver(expiredFake.ports());
        FakeContext expired = new FakeContext(nextTask(), MiningFixtures.spec(MiningFixtures.request(1)));
        expiredDriver.onStart(expired);
        expired.tick = 12_000L;
        expiredDriver.onTick(expired);
        assertTrue(expired.instructions.isEmpty(), "maxTicks is a safety bound before issuing any action");
        assertEquals(MiningStopReason.NO_PROGRESS, expiredDriver.status(expired.id).orElseThrow()
                .stopReason().orElseThrow());
        assertNotNull(expired.failure);
    }

    private static final class FakeContext implements TaskContext {
        final TaskId id;
        final TaskSpec spec;
        final List<Instruction> instructions = new ArrayList<>();
        final List<TaskProgress> progress = new ArrayList<>();
        final List<String> awaits = new ArrayList<>();
        final List<TaskFailure> failures = new ArrayList<>();
        long tick;
        int nextId = 1;
        boolean completed;
        TaskFailure failure;

        FakeContext(TaskId id, TaskSpec spec) {
            this.id = id;
            this.spec = spec;
        }

        @Override public TaskId taskId() { return id; }
        @Override public TaskSpec spec() { return spec; }
        @Override public TaskView view() { return null; }
        @Override public long tick() { return tick; }
        @Override public RtsServices services() {
            return new RtsServices() {
                @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
                @Override public <T> T require(Class<T> type) { throw new IllegalStateException("missing"); }
                @Override public boolean has(Class<?> type) { return false; }
            };
        }
        @Override public InstructionId newInstructionId() {
            return InstructionId.of(new UUID(0L, nextId++));
        }
        @Override public boolean requestInstruction(Instruction instruction) {
            instructions.add(instruction);
            return true;
        }
        @Override public void reportProgress(TaskProgress p) { progress.add(p); }
        @Override public void await(String reasonKey, long wakeAtTick) { awaits.add(reasonKey); }
        @Override public void wake() { }
        @Override public void complete() { completed = true; }
        @Override public void fail(TaskFailure f) { failures.add(f); failure = f; }
    }
}

/** P118 optional module smoke: default off, no driver without ports, explicit lifecycle only. */
final class MiningModuleSmokeTest {
    private static MiningPorts stubPorts() {
        MiningPorts.WorldPort world = new MiningPorts.WorldPort() {
            @Override public WorldSnapshot freshSnapshot() { return null; }
            @Override public List<BlockPos> safePositions(StorageId returnStorage, BlockPos from, WorldSnapshot snapshot) {
                return List.of();
            }
            @Override public boolean externalHazard(BlockPos standPos, WorldSnapshot snapshot) { return true; }
        };
        MiningPorts.InventoryPort inventory = () -> new MiningPorts.InventoryView(0, 36, List.of());
        MiningPorts.ActionPort action = new MiningPorts.ActionPort() {
            @Override public String breakKind() { return MiningPorts.BREAK_KIND; }
            @Override public boolean registered(String kind) { return false; }
            @Override public String requiredToolClass(OreFaceSelector.OreFace face) { return ""; }
            @Override public Instruction breakInstruction(TaskId taskId, InstructionId id, OreFaceSelector.OreFace face,
                    ToolGuard.Choice tool, MiningPolicy policy) { return null; }
            @Override public MiningPorts.ActionReceipt receipt(InstructionResult result) { return null; }
        };
        MiningPorts.ReturnPort returns = new MiningPorts.ReturnPort() {
            @Override public boolean available() { return false; }
            @Override public String returnKind() { return MiningPorts.RETURN_KIND; }
            @Override public boolean registered() { return false; }
            @Override public boolean storageReady(StorageId storage, TaskId taskId) { return false; }
            @Override public Instruction returnInstruction(TaskId taskId, InstructionId id, StorageId storage,
                    Map<String, Integer> counts, MiningPolicy policy) { return null; }
            @Override public MiningPorts.ActionReceipt receipt(InstructionResult result) { return null; }
        };
        MiningPorts.SurveyPort survey = new MiningPorts.SurveyPort() {
            @Override public SurveySnapshot snapshot(int dimension) { return null; }
            @Override public boolean recordBroken(String depositId, OreFaceSelector.OreFace face, long tick, int count) {
                return false;
            }
            @Override public boolean markDepleted(String depositId, String reason, long tick,
                    OreFaceSelector.OreFace lastFace) { return false; }
        };
        MiningPorts.ControlPort control = new MiningPorts.ControlPort() {
            @Override public boolean canAutoRun() { return false; }
            @Override public Optional<ControlLease> activeLease(TaskId taskId) { return Optional.empty(); }
        };
        return new MiningPorts(world, inventory, action, returns, survey, control);
    }

    @Test
    void noArgModuleIsDefaultOffWithNoDriverOrPorts() {
        MiningModule module = new MiningModule();
        ModuleDescriptor descriptor = module.descriptor();
        assertEquals(new ModuleId("exploration.mining"), descriptor.id());
        assertEquals("0.1.0", descriptor.version());
        assertEquals(ModuleSide.CLIENT, descriptor.side());
        assertFalse(descriptor.defaultEnabled());
        assertFalse(descriptor.required());
        assertTrue(descriptor.requires().contains(new ModuleId("core")));
        assertFalse(module.enabled());
        assertFalse(module.registered());
        assertTrue(module.driver().isEmpty());
        assertTrue(module.ports().isEmpty());
        module.onLoad(null);
        module.onEnable(null);
        assertTrue(module.enabled());
        assertTrue(module.driver().isEmpty());
        module.disable();
        module.onDisable(null);
        assertFalse(module.enabled());
    }

    @Test
    void portsModuleRemainsDisabledUntilExplicitEnableAndDisableStopsDriverAdmission() {
        MiningModule module = new MiningModule(stubPorts());
        assertFalse(module.enabled());
        assertFalse(module.registered());
        assertTrue(module.ports().isPresent());
        MiningTaskDriver driver = module.driver().orElseThrow();
        assertEquals("exploration.mining.mine", driver.kind().id());
        assertEquals(MiningTaskDriver.TASK_KIND, driver.kind());
        assertFalse(driver.moduleEnabled(), "default-off module never admits actions before explicit enable");
        module.onLoad(null);
        module.onEnable(null);
        assertTrue(module.enabled());
        assertTrue(driver.moduleEnabled());
        assertTrue(module.disable());
        assertFalse(module.enabled());
        assertFalse(driver.moduleEnabled(), "disable stops new driver admissions, keeping task/survey state");
        module.onEnable(null);
        assertTrue(module.enabled());
        assertTrue(driver.moduleEnabled());
        module.onUnload(null);
        assertFalse(module.enabled());
        assertFalse(driver.moduleEnabled());
    }
}
