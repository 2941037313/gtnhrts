package com.gtnhrts.production.execution;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.DispatchIntent;
import com.gtnhrts.production.scheduling.HeuristicJobScheduler;
import com.gtnhrts.production.scheduling.SchedulingSnapshot;
import com.gtnhrts.production.scheduling.constraint.ConstraintSpacePlanner;
import com.gtnhrts.ui.core.settings.SettingsId;
import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import com.sun.net.httpserver.HttpServer;
import net.minecraftforge.common.config.Configuration;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证“调度策略三档切换（启发式/约束规划/OR-Tools）”、“生产记录器默认关闭与持久化”
 * 以及 {@link OrToolsJobScheduler} 的本地 HTTP 联调与断联自动回退。
 */
class SchedulerAndRecorderSettingsTest {

    @Test void localSolverRejectsRemoteDestinationsBeforeSendingInventory() throws Exception {
        assertEquals(25576, OrToolsJobScheduler.localEndpoint(RtsConfig.DEFAULT_ORTOOLS_SERVER_URL).getPort());
        assertEquals("localhost", OrToolsJobScheduler.localEndpoint("http://localhost:25576/solve").getHost());
        assertThrows(java.net.MalformedURLException.class,
                () -> OrToolsJobScheduler.localEndpoint("http://example.invalid/solve"));
        assertThrows(java.net.MalformedURLException.class,
                () -> OrToolsJobScheduler.localEndpoint("http://127.0.0.1@example.invalid/solve"));
    }

    @Test void emptySolveMustTriggerTheSameFallbackAsAnUnavailableServer() {
        assertThrows(IllegalStateException.class, () -> OrToolsJobScheduler.parseResponse("{\"actions\":[]}"));
        assertThrows(IllegalStateException.class, () -> OrToolsJobScheduler.parseResponse("{\"status\":\"INFEASIBLE\"}"));
    }

    @Test
    void defaultsAreHeuristicAndRecorderOffAndPersistAcrossReload() {
        String prevCarrier = RtsConfig.preferredFluidContainer;
        String prevStrategy = RtsConfig.schedulingStrategy;
        boolean prevRecorder = RtsConfig.productionRecorderEnabled;
        String prevUrl = RtsConfig.orToolsServerUrl;
        try {
            Configuration cfg = new Configuration();
            RtsConfig.readSchedulingAndRecorderConfig(cfg);
            assertEquals("AUTO", RtsConfig.preferredFluidContainer);
            assertEquals("AUTO", RtsConfig.normalizeFluidContainer("gregtech:gt.blockmachines@99999"));
            assertEquals("METAL", RtsConfig.normalizeFluidContainer("metal"));
            assertEquals(SettingsSectionId.CRAFT, SettingsId.PREFERRED_FLUID_CONTAINER.section);
            RtsConfig.preferredFluidContainer = "gregtech:gt.blockmachines@120";
            assertEquals(RtsConfig.SCHEDULER_HEURISTIC, RtsConfig.schedulingStrategy, "默认调度策略应保持原版启发式");
            assertFalse(RtsConfig.productionRecorderEnabled, "默认应关闭生产记录器以减少非开发场景磁盘读写");
            assertInstanceOf(HeuristicJobScheduler.class, ProductionJob.createConfiguredScheduler());

            // 切换到约束规划并开启生产记录器，验证写入与重读持久化
            RtsConfig.schedulingStrategy = RtsConfig.SCHEDULER_CONSTRAINT;
            RtsConfig.productionRecorderEnabled = true;
            RtsConfig.writeSchedulingAndRecorderConfig(cfg);

            RtsConfig.schedulingStrategy = RtsConfig.SCHEDULER_HEURISTIC;
            RtsConfig.preferredFluidContainer = "AUTO";
            RtsConfig.productionRecorderEnabled = false;
            RtsConfig.readSchedulingAndRecorderConfig(cfg);
            assertEquals("gregtech:gt.blockmachines@120", RtsConfig.preferredFluidContainer);
            assertEquals(RtsConfig.SCHEDULER_CONSTRAINT, RtsConfig.schedulingStrategy);
            assertTrue(RtsConfig.productionRecorderEnabled);
            assertInstanceOf(ConstraintSpacePlanner.class, ProductionJob.createConfiguredScheduler());

            // 切换到 OR-Tools 并自定义本机端口
            RtsConfig.schedulingStrategy = RtsConfig.SCHEDULER_ORTOOLS;
            RtsConfig.orToolsServerUrl = "http://127.0.0.1:25599/solve";
            RtsConfig.writeSchedulingAndRecorderConfig(cfg);

            RtsConfig.schedulingStrategy = RtsConfig.SCHEDULER_HEURISTIC;
            RtsConfig.orToolsServerUrl = RtsConfig.DEFAULT_ORTOOLS_SERVER_URL;
            RtsConfig.readSchedulingAndRecorderConfig(cfg);
            assertEquals(RtsConfig.SCHEDULER_ORTOOLS, RtsConfig.schedulingStrategy);
            assertEquals("http://127.0.0.1:25599/solve", RtsConfig.orToolsServerUrl);
            assertInstanceOf(OrToolsJobScheduler.class, ProductionJob.createConfiguredScheduler());

            assertEquals(RtsConfig.SCHEDULER_HEURISTIC, RtsConfig.normalizeSchedulingStrategy("UNKNOWN"));
            assertEquals(SettingsSectionId.CRAFT, SettingsId.SCHEDULING_STRATEGY.section);
            assertEquals(SettingsSectionId.CRAFT, SettingsId.PRODUCTION_RECORDER.section);
        } finally {
            RtsConfig.preferredFluidContainer = prevCarrier;
            RtsConfig.schedulingStrategy = prevStrategy;
            RtsConfig.productionRecorderEnabled = prevRecorder;
            RtsConfig.orToolsServerUrl = prevUrl;
        }
    }

    @Test
    void orToolsSchedulerExecutesRemotePlanAndFallsBackCleanlyWhenOffline() throws Exception {
        ItemKey iron = ItemKey.of("minecraft:iron_ingot");
        ItemKey plate = ItemKey.of("gregtech:gt.metaitem.01:17032");
        ItemKey gear = ItemKey.of("gregtech:gt.metaitem.01:26032");

        RecipeStep hammer = new RecipeStep("hammer", RecipeStep.Kind.GT_MACHINE, "gt.recipe.hammer",
                1, -1, 40, List.of(IngredientSpec.consumed(iron, 3)), List.of(), false, plate, 2, List.of());
        RecipeStep craft = new RecipeStep("craft", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 20, List.of(IngredientSpec.consumed(plate, 2)), List.of(), false, gear, 1, List.of());

        WorldStation wsHammer = WorldStation.gtMachine(new BlockPos3(5, 64, 0), "gt.recipe.hammer", "Hammer", 1, 102, -1);
        WorldStation wsTable = WorldStation.craftingStation(new BlockPos3(2, 64, 0), "Table");
        ProductionPlan.PlannedStage s0 = new ProductionPlan.PlannedStage(0, hammer, wsHammer, 1, 2, Map.of(iron, 3), List.of());
        ProductionPlan.PlannedStage s1 = new ProductionPlan.PlannedStage(1, craft, wsTable, 1, 1, Map.of(plate, 2), List.of(), Set.of(0));
        ProductionPlan plan = ProductionPlan.ok(gear, 1, List.of(s0, s1), Map.of(), Map.of(), null);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/solve", exchange -> {
            String resp = "{\"status\":\"OPTIMAL\",\"solveMs\":12.5,\"makespanTicks\":100,"
                    + "\"actions\":["
                    + "{\"type\":\"LOAD\",\"stageIndex\":0},"
                    + "{\"type\":\"COLLECT\",\"stageIndex\":0},"
                    + "{\"type\":\"CRAFT\",\"stageIndex\":1}"
                    + "]}";
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/solve";
            OrToolsJobScheduler scheduler = new OrToolsJobScheduler(
                    url, new ConstraintSpacePlanner(), 500, 1000, true);

            // Step 1: 阶段 0 就绪 -> 按 OR-Tools 序列输出 ORTOOLS_LOAD
            SchedulingSnapshot.PendingStageView pv0 = new SchedulingSnapshot.PendingStageView(
                    0, s0, true, true, wsHammer, 1, true, false, true, false, "",
                    Map.of(), 40L, 60L, 40L, 0, 0, false, 0, 0.0, false);
            SchedulingSnapshot.PendingStageView pv1Blocked = new SchedulingSnapshot.PendingStageView(
                    1, s1, false, true, wsTable, 1, false, false, false, false, "",
                    Map.of(plate, 2), 20L, 20L, 0L, 0, 0, false, 1, 0.0, false);
            SchedulingSnapshot snap1 = new SchedulingSnapshot(
                    plan, 0L, new BlockPos3(0, 64, 0), 20, 0, 8, false, false, 0, 0, null, -1, -1, null, false,
                    Map.of(iron, 3), Map.of(iron, 3), Map.of(), List.of(), List.of(pv0, pv1Blocked));

            var unknownRule = com.gtnhrts.production.scheduling.DecisionTrace.simple(0, "CUSTOM");
            assertTrue(ActionAssembler.releasesOutput(new DispatchIntent.VisitMachine(0, wsHammer,
                    DispatchIntent.VisitMode.PRE_EMPTY, null, unknownRule), snap1));
            assertFalse(ActionAssembler.releasesOutput(new DispatchIntent.VisitMachine(0, wsHammer,
                    DispatchIntent.VisitMode.LOAD, null,
                    com.gtnhrts.production.scheduling.DecisionTrace.simple(0, "RELEASE_OUTPUT")), snap1));

            DispatchIntent i1 = scheduler.decide(snap1);
            DispatchIntent.VisitMachine load0 = assertInstanceOf(DispatchIntent.VisitMachine.class, i1);
            assertEquals(0, load0.stageIndex());
            assertEquals(DispatchIntent.VisitMode.LOAD, load0.mode());
            assertEquals("ORTOOLS_LOAD", load0.trace().selectedRule());

            // Step 2: 阶段 0 运行中未到期 -> 输出 ORTOOLS_WAIT_MACHINE
            SchedulingSnapshot.RunningMachineView r0Running = new SchedulingSnapshot.RunningMachineView(
                    0, s0, wsHammer, wsHammer.pos, true, false, false, false, false, false,
                    false, false, 1, 50L, 50L, 0L, false, false, 0, 0.0);
            SchedulingSnapshot snap2 = new SchedulingSnapshot(
                    plan, 10L, wsHammer.pos, 20, 1, 8, false, false, 0, 0, null, -1, -1, null, false,
                    Map.of(), Map.of(), Map.of(), List.of(r0Running), List.of(pv1Blocked));
            DispatchIntent i2 = scheduler.decide(snap2);
            DispatchIntent.WaitIdle wait = assertInstanceOf(DispatchIntent.WaitIdle.class, i2);
            assertEquals(50L, wait.wakeUpJobTick());
            assertEquals("ORTOOLS_WAIT_MACHINE", wait.waitReason());

            // Step 3: 阶段 0 到期 -> 输出 ORTOOLS_COLLECT
            SchedulingSnapshot.RunningMachineView r0Due = new SchedulingSnapshot.RunningMachineView(
                    0, s0, wsHammer, wsHammer.pos, false, true, true, true, false, false,
                    false, false, 0, 50L, 50L, 0L, false, false, 0, -400.0);
            SchedulingSnapshot snap3 = new SchedulingSnapshot(
                    plan, 50L, wsHammer.pos, 20, 1, 8, false, false, 0, 0, null, -1, -1, null, false,
                    Map.of(), Map.of(), Map.of(), List.of(r0Due), List.of(pv1Blocked));
            DispatchIntent i3 = scheduler.decide(snap3);
            DispatchIntent.VisitMachine coll0 = assertInstanceOf(DispatchIntent.VisitMachine.class, i3);
            assertEquals(0, coll0.stageIndex());
            assertEquals(DispatchIntent.VisitMode.COLLECT, coll0.mode());
            assertEquals("ORTOOLS_COLLECT", coll0.trace().selectedRule());

            // Step 4: 阶段 0 完成、阶段 1 齐料 -> 输出 ORTOOLS_CRAFT
            SchedulingSnapshot.PendingStageView pv1Ready = new SchedulingSnapshot.PendingStageView(
                    1, s1, true, true, wsTable, 1, true, false, true, false, "",
                    Map.of(), 20L, 20L, 0L, 0, 0, false, 1, 0.0, false);
            SchedulingSnapshot snap4 = new SchedulingSnapshot(
                    plan, 60L, wsHammer.pos, 20, 0, 8, false, false, 0, 0, null, -1, -1, null, false,
                    Map.of(plate, 2), Map.of(plate, 2), Map.of(), List.of(), List.of(pv1Ready));
            DispatchIntent i4 = scheduler.decide(snap4);
            DispatchIntent.CraftStage craft1 = assertInstanceOf(DispatchIntent.CraftStage.class, i4);
            assertEquals(1, craft1.stageIndex());
            assertEquals("ORTOOLS_CRAFT", craft1.trace().selectedRule());
        } finally {
            server.stop(0);
        }

        // Step 5: 服务关闭后不可达 -> 优雅回退至 ConstraintSpacePlanner，绝不抛异常
        OrToolsJobScheduler offlineScheduler = new OrToolsJobScheduler(
                "http://127.0.0.1:1/solve", new ConstraintSpacePlanner(), 80, 150, true);
        SchedulingSnapshot.PendingStageView pv0 = new SchedulingSnapshot.PendingStageView(
                0, s0, true, true, wsHammer, 1, true, false, true, false, "",
                Map.of(), 40L, 60L, 40L, 0, 0, false, 0, 0.0, false);
        SchedulingSnapshot snapOffline = new SchedulingSnapshot(
                plan, 0L, new BlockPos3(0, 64, 0), 20, 0, 8, false, false, 0, 0, null, -1, -1, null, false,
                Map.of(iron, 3), Map.of(iron, 3), Map.of(), List.of(), List.of(pv0));
        DispatchIntent fallbackIntent = offlineScheduler.decide(snapOffline);
        DispatchIntent.VisitMachine fallbackLoad = assertInstanceOf(DispatchIntent.VisitMachine.class, fallbackIntent);
        assertEquals(0, fallbackLoad.stageIndex());
        assertEquals("CONSTRAINT_LOAD", fallbackLoad.trace().selectedRule());
    }
}
