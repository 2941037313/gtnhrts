package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineRecipeBridge;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ActionWorkAreaTest {
    @Test
    void residualDrainRechecksControllerAndDrainDuringTheSameAction(@TempDir Path dir) {
        StorageAccessConfig access = StorageAccessConfig.createIsolatedForTest(dir.resolve("access.properties").toFile());
        BlockPos3 controller = new BlockPos3(10, 64, 10);
        BlockPos3 drain = new BlockPos3(11, 64, 10);
        TinkersSmelteryAction action = TinkersSmelteryAction.createResidualDrainAction(controller, drain, "molten.zinc");
        access.setMachineMode(StorageAccessConfig.MachineMode.WHITELIST);
        assertFalse(action.canInteract(access));
        access.setMachineRule(controller, StorageAccessConfig.MachineRule.WHITELIST);
        assertTrue(action.canInteract(access), "排液口无需单独加白");
        access.setMachineRule(drain, StorageAccessConfig.MachineRule.BLACKLIST);
        assertFalse(action.canInteract(access));
        access.setMachineRule(drain, StorageAccessConfig.MachineRule.DEFAULT);
        access.addWorkArea("仅主机", StorageAccessConfig.AreaScope.MACHINES, controller, controller);
        assertFalse(action.canInteract(access), "排液口在工作区外");
        access.addWorkArea("排液口", StorageAccessConfig.AreaScope.MACHINES, drain, drain);
        assertTrue(action.canInteract(access));
    }

    @Test
    void disablingOneProductPortStopsOnlyItsOwnOrders() {
        ProductionLineStore lines = ProductionLineStore.get();
        PassiveBlacklistStore protection = PassiveBlacklistStore.get();
        StorageAccessConfig access = StorageAccessConfig.get();
        BlockPos3 targetPort = new BlockPos3(21, 64, 10);
        BlockPos3 otherPort = new BlockPos3(22, 64, 10);
        ItemKey iron = ItemKey.of("minecraft:iron_ingot");
        ItemKey coal = ItemKey.of("minecraft:coal");
        ProductionLine line = ProductionLine.passive("test_ports", "测试产线", null,
                List.of(ProductionLine.PortBinding.filtered(targetPort, ProductionLine.PortRole.OUTPUT_PORT,
                                Set.of(iron.canonicalKey()), "铁"),
                        ProductionLine.PortBinding.filtered(otherPort, ProductionLine.PortRole.OUTPUT_PORT,
                                Set.of(coal.canonicalKey()), "煤")), List.of(iron, coal));
        lines.clearAllInMemory();
        protection.clearAllInMemory();
        access.clearMemory();
        try {
            lines.putLine(line);
            RecipeStep recipe = ProductionLineRecipeBridge.findRecipesProducing(iron).get(0);
            var stage = new ProductionPlan.PlannedStage(0, recipe, WorldStation.productionLine(line),
                    1, 1, Map.of(), List.of());
            ProductionLineAction action = new ProductionLineAction(new ActiveMachineRun(stage, 0L), line,
                    ProductionLineAction.Mode.LOAD_ONLY);
            protection.addBlock(targetPort);
            assertTrue(access.isLinePermitted(line));
            assertTrue(ProductionLineRecipeBridge.canDeliver(line, coal));
            assertFalse(ProductionLineRecipeBridge.canDeliver(line, iron));
            // 已经生成的旧工序也要在读取世界或交互之前被拦下。
            assertEquals(IExecutionStep.Status.FAILED, action.tick(null));
            assertTrue(action.getFailureReason().contains(iron.displayName));
        } finally {
            lines.clearAllInMemory();
            protection.clearAllInMemory();
            access.clearMemory();
        }
    }
}
