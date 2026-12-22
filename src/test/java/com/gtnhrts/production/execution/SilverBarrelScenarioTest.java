package com.gtnhrts.production.execution;

import com.gtnhrts.navigation.FactoryWorld;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.navigation.pathing.AStarPathFinder;
import com.gtnhrts.navigation.pathing.MoveType;
import com.gtnhrts.navigation.pathing.PathExecutor;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.*;
import static com.gtnhrts.production.recipe.IngredientSpec.consumed;
import static org.junit.jupiter.api.Assertions.*;

/** 按银桶日志的五道工序构造最小案例，数量固定，另加可选锯切路线验证库存变化。 */
class SilverBarrelScenarioTest {
    private static final ItemKey LOG = ItemKey.of("minecraft:log",0);
    private static final ItemKey DUST = ItemKey.of("fixture:wood_dust");
    private static final ItemKey PLANK = ItemKey.of("minecraft:planks",0);
    private static final ItemKey PLATE = ItemKey.of("fixture:silver_plate");
    private static final ItemKey DOUBLE = ItemKey.of("fixture:double_silver_plate");
    private static final ItemKey WOOD = ItemKey.of("etfuturum:barrel");
    private static final ItemKey TARGET = ItemKey.of("etfuturum:silver_barrel");
    private static final ItemKey OXYGEN = ItemKey.of("IC2:itemFluidCell#fluid=oxygen",0);

    private final List<RecipeStep> recipes = new ArrayList<>();
    private final List<WorldStation> stations = new ArrayList<>();

    private void add(String machine, ItemKey out, int count, IngredientSpec... material) {
        String id = "gt.recipe." + machine;
        recipes.add(new RecipeStep(id + "/" + out.registryId, RecipeStep.Kind.GT_MACHINE, id,
                1,-1,100,List.of(material),List.of(),false,out,count,List.of()));
        if (stations.stream().noneMatch(s -> id.equals(s.machineId))) {
            int y = machine.equals("macerator") ? 103 : 86;
            stations.add(WorldStation.gtMachine(new BlockPos3(stations.size(),y,1),id,id,2,1,-1));
        }
    }

    private ProductionPlan solve(Map<ItemKey,Integer> stock) {
        add("macerator",DUST,6,consumed(LOG,1));
        add("compressor",PLANK,1,consumed(DUST,6));
        add("bender",DOUBLE,1,consumed(PLATE,2));
        add("assembler",WOOD,1,consumed(PLANK,2));
        add("assembler",TARGET,1,consumed(WOOD,1),consumed(DOUBLE,3));
        return ProductionPlanner.plan(TARGET,1,true,stock,stations,
                key -> recipes.stream().filter(r -> r.primaryOutput.equals(key)).toList(), Map.of(),null,new BlockPos3(0,86,0));
    }

    @Test void dryOrderNeedsTwoLogsAndNoDetourForThirtyTwoOxygenCells() {
        var plan = solve(Map.of(LOG,2,PLATE,6,OXYGEN,32));
        assertTrue(plan.success,plan.summary);
        assertEquals(5,plan.stages.size());
        assertEquals(Map.of(LOG,2,PLATE,6),plan.baseResourcesUsed);
        assertFalse(new ProductionJob(plan).needsCellRecycling(0));
    }

    @Test void availablePlanksSkipBothGrindingAndCompression() {
        var plan = solve(Map.of(LOG,2,DUST,12,PLANK,2,PLATE,6,OXYGEN,32));
        assertTrue(plan.success,plan.summary);
        assertEquals(3,plan.stages.size());
        assertEquals(Map.of(PLANK,2,PLATE,6),plan.baseResourcesUsed);
    }

    @Test void availableCutterAndWaterSkipTheExtraGrindingTrip() {
        ItemKey water = ItemKey.fluid("water");
        add("cuttingsaw",PLANK,4,consumed(LOG,1),consumed(water,100));
        var plan = solve(Map.of(LOG,2,PLATE,6,OXYGEN,32,water,100));
        assertTrue(plan.success,plan.summary);
        assertEquals(4,plan.stages.size(),plan.stages.toString());
        assertEquals(Map.of(LOG,1,PLATE,6,water,100),plan.baseResourcesUsed);
        assertTrue(new ProductionJob(plan).needsCellRecycling(0));
        assertFalse(new ProductionJob(plan).needsCellRecycling(16));
    }

    @Test void routeAllFiveStagesUsingElevator(@TempDir Path dir) {
        routeOrder(dir, true);
    }

    @Test void sealedUpperFloorFallsBackToLowerGrinder(@TempDir Path dir) {
        routeOrder(dir, false);
    }

    // 实际规划、选机、A*、到达判断串联。用物料账本模拟机器投产，不模拟 GUI 和网络。
    private void routeOrder(Path dir, boolean elevator) {
        String machine = "gt.recipe.macerator";
        var top = new WorldStation(new BlockPos3(7, 104, 1), StationType.GT_MULTIBLOCK, machine,
                "大型蒸汽研磨机", 1, 31041, -1, 0, false, List.of("gt:out_slots=1"),
                List.of(new BlockPos3(6, 103, 1)), List.of(new BlockPos3(8, 103, 1)), List.of(), List.of());
        var lower = WorldStation.gtMachine(new BlockPos3(-1, 86, 2), machine, "基础研磨机", 1, 301, -1);
        stations.add(top);
        stations.add(lower);
        var stock = new HashMap<>(Map.of(LOG, 2, PLATE, 6, OXYGEN, 32));
        var plan = solve(stock);
        assertTrue(plan.success, plan.summary);
        assertEquals(5, plan.stages.size());
        var access = StorageAccessConfig.createIsolatedForTest(dir.resolve("rules.properties").toFile());
        access.setMachineMode(StorageAccessConfig.MachineMode.BLACKLIST);
        boolean[] done = new boolean[plan.stages.size()];
        var dispatch = new MachineDispatch(plan, done, new HashMap<>());
        Set<BlockPos3> blocks = new HashSet<>();
        for (var station : stations) {
            blocks.add(station.pos);
            blocks.addAll(station.inputBuses);
            blocks.addAll(station.outputBuses);
        }
        var world = new FactoryWorld(103, elevator) {
            @Override protected boolean solid(int x, int y, int z) {
                return super.solid(x, y, z) || blocks.contains(new BlockPos3(x, y, z));
            }
        };
        var feet = new BlockPos3(0, 86, 0);
        var moves = new ArrayList<MoveType>();
        int reroutes = 0;
        for (var stage : plan.stages) {
            var assigned = dispatch.findMachine(stage, feet, null, stations, access);
            assertNotNull(assigned, stage.toString());
            if (stage.recipe.primaryOutput.equals(DUST)) assertSame(top, assigned);
            var endpoints = assigned == top ? List.of(top.inputBuses.get(0), top.outputBuses.get(0))
                    : List.of(assigned.pos);
            for (var endpoint : endpoints) {
                var path = new AStarPathFinder(feet, new Goals.GoalAdjacentBlock(endpoint), world)
                        .calculate(500, 1000, Map.of(), true);
                if (path.isEmpty()) {
                    assertFalse(elevator);
                    assertEquals(top.inputBuses.get(0), endpoint);
                    var run = new ActiveMachineRun(stage, assigned, 0);
                    assertTrue(run.hasUntouchedInputs());
                    assertTrue(dispatch.excludeUnreachable(run, feet, stations, access));
                    assigned = dispatch.findMachine(stage, feet, null, stations, access);
                    assertSame(lower, assigned);
                    reroutes++;
                    path = new AStarPathFinder(feet, new Goals.GoalAdjacentBlock(assigned.pos), world)
                            .calculate(500, 1000, Map.of(), true);
                }
                var arrival = path.orElseThrow();
                feet = arrival.dest();
                assertTrue(new PathExecutor(arrival, false, false, false, world).hasReachedGoal(feet));
                moves.addAll(arrival.moves);
                if (assigned == lower) break;
            }
            stage.consumedInputs.forEach((k, count) -> assertTrue(stock.merge(k, -count, Integer::sum) >= 0, k.toString()));
            stock.merge(stage.recipe.primaryOutput, stage.expectedOutputCount, Integer::sum);
            done[stage.stageIndex] = true;
        }
        assertEquals(elevator ? 0 : 1, reroutes);
        assertEquals(elevator, moves.contains(MoveType.ELEVATOR_UP));
        assertEquals(elevator, moves.contains(MoveType.ELEVATOR_DOWN));
        stock.values().removeIf(n -> n == 0);
        assertEquals(Map.of(OXYGEN, 32, TARGET, 1), stock);
    }
}
