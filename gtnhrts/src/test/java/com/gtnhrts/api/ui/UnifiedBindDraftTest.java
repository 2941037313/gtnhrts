package com.gtnhrts.api.ui;

import com.gtnhrts.api.ui.UnifiedBindDraft.MbController;
import com.gtnhrts.api.ui.UnifiedBindDraft.Mode;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.StationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UnifiedBindDraftTest {

    @Test
    void machineModeUnlocksSingleSidedAndMultiPortExternalIoOnlyForSingleMachine() {
        UnifiedBindDraft draft = UnifiedBindDraft.machines();
        // 未选机器前仅白/黑名单
        assertEquals(List.of(Mode.MACHINE_WHITELIST, Mode.MACHINE_BLACKLIST), draft.availableModes());

        BlockPos3 m1 = new BlockPos3(10, 64, 10);
        BlockPos3 m2 = new BlockPos3(11, 64, 10);
        assertTrue(draft.pickMachineEndpointForTest(m1, StationType.GT_SINGLEBLOCK, null, List.of()).ok);
        // 选中 1 台机器时，滚轮解锁 +进料口 / +出料口
        assertTrue(draft.availableModes().contains(Mode.IO_INPUT));
        assertTrue(draft.availableModes().contains(Mode.IO_OUTPUT));

        // 选中第 2 台机器后回到批量模式，隐藏外置 IO
        assertTrue(draft.pickMachineEndpointForTest(m2, StationType.GT_SINGLEBLOCK, null, List.of()).ok);
        assertEquals(2, draft.selectedMachines().size());
        assertFalse(draft.availableModes().contains(Mode.IO_INPUT));

        // 右键撤销回 1 台机器，重新解锁外置 IO
        draft.undo();
        assertEquals(1, draft.selectedMachines().size());
        assertTrue(draft.availableModes().contains(Mode.IO_INPUT));

        // 切到 +进料口，绑定 2 个进料箱（单边无出料口也合法）
        draft.setMode(Mode.IO_INPUT);
        BlockPos3 in1 = new BlockPos3(10, 65, 10);
        BlockPos3 in2 = new BlockPos3(10, 66, 10);
        assertTrue(draft.pickMachineEndpointForTest(in1, StationType.STORAGE, null, List.of()).ok);
        assertTrue(draft.pickMachineEndpointForTest(in2, StationType.STORAGE, null, List.of()).ok);
        assertEquals(2, draft.ioInputs().size());
        assertTrue(draft.ioOutputs().isEmpty());
        assertTrue(draft.hasExternalIo());

        // 切到 +出料口，尝试选进料箱的双箱伴侣应拒绝，选独立箱子应成功
        draft.setMode(Mode.IO_OUTPUT);
        BlockPos3 in1Partner = new BlockPos3(11, 65, 10);
        assertFalse(draft.pickMachineEndpointForTest(in1Partner, StationType.STORAGE, in1, List.of()).ok);
        BlockPos3 out1 = new BlockPos3(10, 63, 10);
        BlockPos3 out2 = new BlockPos3(9, 63, 10);
        assertTrue(draft.pickMachineEndpointForTest(out1, StationType.STORAGE, null, List.of()).ok);
        assertTrue(draft.pickMachineEndpointForTest(out2, StationType.STORAGE, null, List.of()).ok);
        assertEquals(2, draft.ioOutputs().size());

        // 再次左键同一个出料口可取消该口
        assertTrue(draft.pickMachineEndpointForTest(out2, StationType.STORAGE, null, List.of()).ok);
        assertEquals(1, draft.ioOutputs().size());
    }

    @Test
    void twelveLinkedEbfControllersAutoMatchSharedBusesAndTopBottomHatches() {
        // 工业高炉（EBF）底座 dy == 0 允许各类仓室，顶层 dy == 3 允许流体输出仓；线圈层 dy == 1, 2 不允许
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(0, false));
        assertTrue(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(3, true));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(3, false));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(1, false));
        assertFalse(GtMachineInspector.MultiblockEnvelopePolicy.blastPortLayer(2, true));

        // 模拟两台相邻共墙的高炉控制器（间距 2 格：x=0 和 x=2，包络 [minX, maxX, minY, maxY, minZ, maxZ] 在 x=1 共墙）
        BlockPos3 c1 = new BlockPos3(0, 64, 0);
        BlockPos3 c2 = new BlockPos3(2, 64, 0);
        int[] env1 = {-1, 1, 64, 67, -2, 0};
        int[] env2 = {1, 3, 64, 67, -2, 0};

        UnifiedBindDraft draft = UnifiedBindDraft.multiblock();
        assertTrue(draft.addMultiblockController(new MbController(c1, 1000, "工业高炉", env1)).ok);
        assertTrue(draft.addMultiblockController(new MbController(c2, 1000, "工业高炉", env2)).ok);
        assertFalse(draft.mbControllerReady(c1));
        assertFalse(draft.mbControllerReady(c2));

        // 切到选仓室：共墙处底层 (1, 64, -1) 放输入总线，共墙处顶层 (1, 67, -1) 放流体输入仓，底部 (1, 64, 0) 放输出总线
        draft.cycleWheel(-1);
        assertEquals(Mode.MB_PORTS, draft.mode());

        BlockPos3 sharedItemIn = new BlockPos3(1, 64, -1);
        BlockPos3 sharedFluidInTop = new BlockPos3(1, 67, -1);
        BlockPos3 sharedItemOut = new BlockPos3(1, 64, 0);
        BlockPos3 farAway = new BlockPos3(20, 64, 20);

        assertTrue(draft.addMultiblockPort(sharedItemIn, new MultiblockBinding.Port(MultiblockBinding.Kind.ITEM_IN, 1)).ok);
        assertTrue(draft.addMultiblockPort(sharedFluidInTop, new MultiblockBinding.Port(MultiblockBinding.Kind.FLUID_IN, 2)).ok);
        // 只有输入没有输出时，仍未就绪
        assertFalse(draft.mbControllerReady(c1));
        assertFalse(draft.mbControllerReady(c2));

        // 包络之外的仓室应被拒绝
        assertFalse(draft.addMultiblockPort(farAway, new MultiblockBinding.Port(MultiblockBinding.Kind.ITEM_OUT, 3)).ok);

        // 选中共享输出总线后，两台共墙控制器同时自动归属并变为就绪！
        assertTrue(draft.addMultiblockPort(sharedItemOut, new MultiblockBinding.Port(MultiblockBinding.Kind.ITEM_OUT, 3)).ok);
        assertTrue(draft.mbControllerReady(c1));
        assertTrue(draft.mbControllerReady(c2));
        assertEquals(3, draft.assignedPortsFor(c1).size());
        assertEquals(3, draft.assignedPortsFor(c2).size());
    }

    @Test
    void productionQueueBatchSavesFavoritesSeparatelyFromPatterns(@TempDir Path dir) {
        ProductionQueue queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        ItemKey gear = ItemKey.of("gregtech:gt.metaitem.02", 31306);
        ItemKey ingot = ItemKey.of("gregtech:gt.metaitem.01", 11306);
        RecipeStep gearStep = new RecipeStep("extrude_gear", RecipeStep.Kind.GT_MACHINE, "gt.recipe.extruder",
                120, 0, 20, List.of(), List.of(), false, gear, 1, List.of());
        RecipeStep ingotStep = new RecipeStep("ebf_ingot", RecipeStep.Kind.GT_MACHINE, "gt.recipe.blastfurnace",
                120, 1800, 100, List.of(), List.of(), false, ingot, 1, List.of());
        String gearPin = PinnedRecipeSpec.encodeIndexedChoice(gearStep);
        String ingotPin = PinnedRecipeSpec.encodeIndexedChoice(ingotStep);

        queue.saveFavorites(Map.of(gear, gearPin));
        // 收藏不占用样板列表（不污染下单终端），但 favoriteFor 可查到
        assertEquals(gearPin, queue.favoriteFor(gear));
        assertNull(queue.patternFor(gear));

        assertTrue(queue.savePatterns(Map.of(ingot, ingotPin)));
        assertEquals(ingotPin, queue.patternFor(ingot));
    }
}
