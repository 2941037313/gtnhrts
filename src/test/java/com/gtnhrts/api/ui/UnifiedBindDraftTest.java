package com.gtnhrts.api.ui;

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
    @Test void noFlyBoxUsesTheGroundPointsAndOnlyMovesTheTop() {
        var chosen = new java.util.ArrayList<BlockPos3>();
        var draft = UnifiedBindDraft.selectFlightZone(null, points -> {
            chosen.addAll(points);
            return UiActionResult.ok("");
        });
        assertFalse(draft.adjustFlightHeight(1));
        assertTrue(draft.pick(null, new BlockPos3(9,70,4)).ok);
        assertFalse(draft.commit(null).ok);
        assertTrue(draft.pick(null, new BlockPos3(-2,69,8)).ok);
        assertTrue(draft.adjustFlightHeight(3));
        assertEquals(69,draft.area.getMinY());
        assertEquals(77,draft.area.getMaxY());
        assertTrue(draft.adjustFlightHeight(-500));
        assertEquals(70,draft.area.getMaxY());
        assertTrue(draft.adjustFlightHeight(500));
        assertEquals(255,draft.area.getMaxY());
        draft.undo();
        assertFalse(draft.commit(null).ok);
        draft.pick(null, new BlockPos3(-2,69,8));
        draft.adjustFlightHeight(-180);
        assertTrue(draft.commit(null).ok);
        assertEquals(List.of(new BlockPos3(-2,69,4),new BlockPos3(9,75,8)),chosen);
    }


    @Test
    void bindingOffersOnlyCurrentActionsAndDrafts() {
        assertEquals(java.util.Set.of(Mode.SELECT, Mode.REMOVE, Mode.RESTORE, Mode.IO_INPUT, Mode.IO_OUTPUT,
                Mode.IO_BUFFER, Mode.MB_CONTROLLERS, Mode.MB_PORTS), java.util.EnumSet.allOf(Mode.class));
        assertEquals(java.util.Set.of(RegionDrawDraft.TargetKind.WORK_AREA, RegionDrawDraft.TargetKind.PRODUCTION_LINE,
                RegionDrawDraft.TargetKind.CROP_FARM), java.util.EnumSet.allOf(RegionDrawDraft.TargetKind.class));
        var ports = UnifiedBindDraft.multiblock();
        assertEquals(List.of(Mode.MB_CONTROLLERS, Mode.MB_PORTS), ports.availableModes());
        ports.cycleWheel(-1);
        assertEquals(Mode.MB_PORTS, ports.mode());
        ports.cycleWheel(1);
        assertEquals(Mode.MB_CONTROLLERS, ports.mode());
    }

    @Test
    void workspaceSelectionDoesNotSwitchActionsOrOpenAnIoEditor() {
        var a = new BlockPos3(10, 64, 10);
        var b = new BlockPos3(11, 64, 10);
        for (var context : List.of(UnifiedBindDraft.Context.MACHINES, UnifiedBindDraft.Context.STORAGE)) {
            for (var mode : List.of(Mode.SELECT, Mode.REMOVE, Mode.RESTORE, Mode.IO_BUFFER)) {
                var selected = new java.util.ArrayList<BlockPos3>();
                var draft = UnifiedBindDraft.select(context, mode, "Choose", points -> {
                    selected.addAll(points);
                    return UiActionResult.ok("");
                });
                assertTrue(draft.pick(null, a).ok);
                draft.cycleWheel(120);
                draft.setMode(Mode.IO_OUTPUT);
                assertEquals(List.of(mode), draft.availableModes());
                assertTrue(draft.pick(null, b).ok);
                draft.undo();
                draft.cycleWheel(-120);
                assertEquals(mode, draft.mode());
                assertTrue(selected.isEmpty());
                assertTrue(draft.commit(null).ok);
                assertEquals(List.of(a), selected);
            }
        }
    }

    @Test
    void externalIoOnlySwitchesBetweenInputsAndOutputs() {
        BlockPos3 machine = new BlockPos3(10, 64, 10);
        UnifiedBindDraft draft = UnifiedBindDraft.externalIoForMachine(machine, "A");
        assertEquals(List.of(Mode.IO_INPUT, Mode.IO_OUTPUT), draft.availableModes());
        assertEquals(Mode.IO_INPUT, draft.mode());
        assertFalse(draft.commit(null).ok);
        assertFalse(draft.pickMachineEndpointForTest(machine, StationType.STORAGE, null, List.of()).ok);
        BlockPos3 in1 = new BlockPos3(10, 65, 10);
        BlockPos3 in2 = new BlockPos3(10, 66, 10);
        assertTrue(draft.pickMachineEndpointForTest(in1, StationType.STORAGE, null, List.of()).ok);
        assertTrue(draft.pickMachineEndpointForTest(in2, StationType.STORAGE, null, List.of()).ok);
        assertEquals(2, draft.ioInputs().size());
        assertTrue(draft.ioOutputs().isEmpty());
        assertTrue(draft.hasExternalIo());

        // 切到 +出料口，尝试选进料箱的双箱伴侣应拒绝，选独立箱子应成功
        draft.cycleWheel(-120);
        assertEquals(Mode.IO_OUTPUT, draft.mode());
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
    void fourInvertedFurnacesShareSixPhysicalPortsAndKeepTheirOwnAssignments() {
        var center = new BlockPos3(14, 68, 73);
        var input = new MultiblockBinding.Port(MultiblockBinding.Kind.ITEM_IN, 73);
        var output = new MultiblockBinding.Port(MultiblockBinding.Kind.ITEM_OUT, 83);
        var fluid = new MultiblockBinding.Port(MultiblockBinding.Kind.FLUID_IN, 53);
        var exhaust = new MultiblockBinding.Port(MultiblockBinding.Kind.FLUID_OUT, 63);
        var draft = UnifiedBindDraft.multiblock();
        for (int dx : List.of(-1, 1)) for (int dz : List.of(-2, 2)) {
            var ctrl = center.offset(dx, 0, dz);
            var ports = Map.of(center, input, center.offset(2 * dx, 0, 0), output,
                    center.offset(dx, 0, 0), fluid, center.down(3), exhaust);
            draft.addMultiblockController(ctrl, new GtMachineInspector.Controller("工业高炉", 1000, ports));
        }
        draft.cycleWheel(-1);
        assertEquals(Mode.MB_PORTS, draft.mode());
        assertTrue(draft.addMultiblockPort(center, input).ok);
        assertFalse(draft.addMultiblockPort(center.down(), output).ok);
        assertFalse(draft.addMultiblockPort(center.down(3), fluid).ok);
        assertFalse(draft.addMultiblockPort(center.offset(3,0,0), output).ok);
        assertTrue(draft.mbControllers().keySet().stream().noneMatch(draft::mbControllerReady));
        for (int dx : List.of(-1, 1)) {
            assertTrue(draft.addMultiblockPort(center.offset(dx, 0, 0), fluid).ok);
            assertTrue(draft.addMultiblockPort(center.offset(2 * dx, 0, 0), output).ok);
        }
        assertTrue(draft.addMultiblockPort(center.down(3), exhaust).ok);
        assertEquals(6, draft.mbPorts().size());
        draft.mbControllers().forEach((pos, ctrl) -> {
            assertTrue(draft.mbControllerReady(pos));
            assertEquals(ctrl.ports(), draft.assignedPortsFor(pos));
        });

        // Removing a controller must retain ports shared with any remaining controller.
        draft.pickMultiblockController(null, center.offset(1, 0, 2));
        assertEquals(6, draft.mbPorts().size());
        draft.pickMultiblockController(null, center.offset(1, 0, -2));
        assertEquals(4, draft.mbPorts().size());
        draft.undo();
        assertFalse(draft.mbPorts().containsKey(center.down(3)));
        draft.undo();
        assertFalse(draft.mbPorts().containsKey(center.offset(-2, 0, 0)));
        assertTrue(draft.mbControllers().keySet().stream().noneMatch(draft::mbControllerReady));
    }

    @Test
    void productionQueueSavesTreePatternsAsOneValidatedBatch(@TempDir Path dir) {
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

        assertFalse(queue.savePatterns(Map.of(gear, gearPin, ingot, "invalid")));
        assertTrue(queue.patterns().isEmpty());
        assertTrue(queue.savePatterns(Map.of(gear, gearPin, ingot, ingotPin)));
        assertEquals(gearPin, queue.patternFor(gear));
        assertEquals(ingotPin, queue.patternFor(ingot));
    }

    @Test void planarSelectionCommitsAdjustedHeightAndBottomForAllAreaModes() {
        for (var mode : List.of(Mode.SELECT, Mode.REMOVE, Mode.RESTORE)) {
            var selected = new java.util.ArrayList<BlockPos3>();
            var draft = UnifiedBindDraft.select(UnifiedBindDraft.Context.STORAGE, true, mode, "test", points -> {
                selected.addAll(points);
                return UiActionResult.ok("");
            });
            assertFalse(draft.setHeight("5"));
            draft.pick(null, new BlockPos3(6, 64, 5));
            draft.pick(null, new BlockPos3(1, 64, 2));
            assertTrue(draft.setHeight("5"));
            assertEquals(68, draft.area.getMaxY());
            assertTrue(draft.scrollHeight(-1, true, true));
            assertTrue(draft.scrollHeight(2, false, false));
            assertTrue(draft.commit(null).ok);
            assertEquals(List.of(new BlockPos3(1,60,2), new BlockPos3(6,70,5)), selected);
        }
    }

    @Test void heightClampsToTheWorldAndInvalidEditsLeaveThePreviewAlone() {
        var area = new com.gtnhrts.building.projection.AreaBoxSelection();
        area.setCornerA(0, 255, 0);
        area.setCornerB(4, 250, 3);
        assertEquals(6, area.getHeight());
        assertTrue(area.setHeight("99999999999999"));
        assertEquals(255, area.getMaxY());
        for (String bad : List.of("", "0", "-1", " 4", "4.1", "1e3")) assertFalse(area.setHeight(bad));
        assertEquals(6, area.getHeight());
        area.adjustHeight(Integer.MIN_VALUE, true);
        assertEquals(0, area.getMinY());
        assertTrue(area.setHeight("1"));
        area.adjustHeight(8, true);
        assertEquals(0, area.getMaxY());
        assertEquals(1, area.getHeight());
    }

    @Test void noFlyHeightCountsAirAndKeepsAtLeastOneBlockAboveFloor() {
        var draft = UnifiedBindDraft.selectFlightZone(null, points -> UiActionResult.ok(""));
        draft.pick(null, new BlockPos3(2, 64, 1));
        draft.pick(null, new BlockPos3(5, 64, 8));
        assertTrue(draft.setHeight("6"));
        assertEquals(70, draft.area.getMaxY());
        assertTrue(draft.scrollHeight(10, true, false));
        assertEquals(69, draft.area.getMinY());
        assertEquals(1, draft.height());
    }
}
