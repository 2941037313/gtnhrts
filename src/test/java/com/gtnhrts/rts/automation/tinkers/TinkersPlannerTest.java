package com.gtnhrts.rts.automation.tinkers;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ToolOperation;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P075 pure planner: old tool first, minimal replacement, explicit new-build and shortage facts. */
final class TinkersPlannerTest {
    private static TinkersPlanner.Context ctx(TinkersStatus status, List<TinkersToolState> tools,
            List<TinkersStation> stations, TinkersStock stock, List<TinkersRecipe> recipes) {
        return new TinkersPlanner.Context(status, tools, stations, stock, recipes, 3L);
    }

    private static TinkersJobRequest replace(String toolId) {
        return new TinkersJobRequest(toolId, "pickaxe", ToolOperation.REPLACE_PART, "head", "diamond", "", false);
    }

    @Test
    void inspectIsReadOnlyAndUnavailableStatusIsExplicit() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersPlan inspect = TinkersPlanner.plan(
                new TinkersJobRequest("pick-1", "", ToolOperation.INSPECT, "", "", "", false),
                ctx(TinkersStatus.AVAILABLE, List.of(tool), TinkersTestSupport.allStations(),
                        TinkersTestSupport.fullStock(), List.of(TinkersTestSupport.multiStepReplaceRecipe())));
        assertEquals(TinkersPlan.Status.READY, inspect.status());
        assertTrue(inspect.steps().isEmpty());
        assertEquals("rts.automation.tinkers.reason.inspectOnly", inspect.reasonKey());
        assertEquals("pick-1", inspect.targetToolId());

        TinkersPlan unavailable = TinkersPlanner.plan(
                new TinkersJobRequest("pick-1", "", ToolOperation.INSPECT, "", "", "", false),
                ctx(TinkersStatus.ABSENT, List.of(tool), TinkersTestSupport.allStations(),
                        TinkersTestSupport.fullStock(), List.of()));
        assertEquals(TinkersPlan.Status.UNAVAILABLE, unavailable.status());
        assertTrue(unavailable.steps().isEmpty());
        assertFalse(unavailable.missing().isEmpty());
        assertEquals("rts.automation.tinkers.reason.unavailable", unavailable.reasonKey());
    }

    @Test
    void replacePartUsesExistingToolAndKeepsOrderedWorkshopStations() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersPlan plan = TinkersPlanner.plan(replace("pick-1"),
                ctx(TinkersStatus.AVAILABLE, List.of(tool), TinkersTestSupport.allStations(),
                        TinkersTestSupport.fullStock(), List.of(TinkersTestSupport.multiStepReplaceRecipe())));
        assertEquals(TinkersPlan.Status.READY, plan.status());
        assertEquals(ToolOperation.REPLACE_PART, plan.operation(), "replacing a part never becomes BUILD_NEW");
        assertEquals("pick-1", plan.targetToolId());
        assertEquals(List.of("make-part", "fit-part"),
                plan.steps().stream().map(TinkersStep::stepId).toList());
        assertEquals(TinkersStationType.PART_BUILDER, plan.steps().get(0).stationType());
        assertEquals(TinkersStationType.TOOL_STATION, plan.steps().get(1).stationType());
        assertEquals(List.of("make-part"), plan.steps().get(1).dependsOn());
        assertEquals(1, plan.neededItems().get(TinkersTestSupport.DIAMOND));
        assertEquals(1, plan.neededItems().get(TinkersTestSupport.MOLD), "reusable mold is still a needed item");
        assertEquals("rts.automation.tinkers.reason.replaceReady", plan.reasonKey());
        assertTrue(plan.missing().isEmpty());
    }

    @Test
    void missingSinglePartMaterialIsReportedAndNeverBecomesNewBuild() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersStock onlyMold = new TinkersStock(Map.of(TinkersTestSupport.MOLD, 1), Map.of());
        TinkersPlan plan = TinkersPlanner.plan(replace("pick-1"),
                ctx(TinkersStatus.AVAILABLE, List.of(tool), TinkersTestSupport.allStations(), onlyMold,
                        List.of(TinkersTestSupport.multiStepReplaceRecipe())));
        assertEquals(TinkersPlan.Status.MISSING_MATERIALS, plan.status());
        assertTrue(plan.steps().isEmpty());
        assertEquals(ToolOperation.REPLACE_PART, plan.operation());
        TinkersPlan.Gap gap = plan.missing().stream().filter(g -> g.kind().equals("ITEM")).findFirst().orElseThrow();
        assertEquals(TinkersTestSupport.DIAMOND.canonical(), gap.key());
        assertEquals(1, gap.amount());
        assertEquals("rts.automation.tinkers.reason.missingMaterial", plan.reasonKey());
        assertEquals(1, plan.neededItems().get(TinkersTestSupport.DIAMOND));
    }

    @Test
    void missingFluidIsReportedWithMillibucketAmount() {
        TinkersRecipe smeltStep = new TinkersRecipe("tinkers:cast-part", ToolOperation.REPLACE_PART, "pickaxe",
                "head", "diamond", "", List.of(new TinkersStep("cast", ToolOperation.REPLACE_PART,
                TinkersStationType.CASTING_TABLE, "rts.automation.tinkers.step.operateStation", "head", "diamond", "",
                Map.of(), Map.of(TinkersTestSupport.MANYULI, 144), Map.of(TinkersTestSupport.MOLD, 1), Map.of(),
                List.of(), 0, com.gtnhrts.rts.api.interact.ClickKind.PICKUP, 0, 1)));
        TinkersStock stock = new TinkersStock(Map.of(TinkersTestSupport.MOLD, 1), Map.of(TinkersTestSupport.LAVA, 1000));
        TinkersPlan plan = TinkersPlanner.plan(replace("pick-1"), ctx(TinkersStatus.AVAILABLE,
                List.of(TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40)), TinkersTestSupport.allStations(),
                stock, List.of(smeltStep)));
        assertEquals(TinkersPlan.Status.MISSING_MATERIALS, plan.status());
        TinkersPlan.Gap gap = plan.missing().stream().filter(g -> g.kind().equals("FLUID")).findFirst().orElseThrow();
        assertEquals(144, gap.amount());
        assertTrue(gap.key().contains("manyullyn"));
        assertEquals(144, plan.neededFluids().get(FluidKey.of("manyullyn", "")));
    }

    @Test
    void newBuildRequiresExplicitPlayerConfirmationAndNoOldToolIsNotRebuilt() {
        TinkersJobRequest denied = new TinkersJobRequest("", "pickaxe", ToolOperation.BUILD_NEW,
                "", "", "", false);
        TinkersPlan needsConfirm = TinkersPlanner.plan(denied, ctx(TinkersStatus.AVAILABLE, List.of(),
                TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepNewBuildRecipe())));
        assertEquals(TinkersPlan.Status.NEEDS_CONFIRMATION, needsConfirm.status());
        assertTrue(needsConfirm.steps().isEmpty());
        assertEquals("rts.automation.tinkers.reason.newBuildNeedsConfirmation", needsConfirm.reasonKey());

        TinkersJobRequest confirmed = new TinkersJobRequest("", "pickaxe", ToolOperation.BUILD_NEW,
                "", "", "", true);
        TinkersPlan ready = TinkersPlanner.plan(confirmed, ctx(TinkersStatus.AVAILABLE, List.of(),
                TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepNewBuildRecipe())));
        assertEquals(TinkersPlan.Status.READY, ready.status());
        assertEquals(ToolOperation.BUILD_NEW, ready.operation());
        assertEquals(1, ready.steps().size());
        assertEquals(2, ready.neededItems().get(TinkersTestSupport.IRON));
        assertEquals(1, ready.neededItems().get(TinkersTestSupport.DIAMOND));

        TinkersPlan missingOld = TinkersPlanner.plan(replace("gone-tool"), ctx(TinkersStatus.AVAILABLE,
                List.of(), TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepNewBuildRecipe(), TinkersTestSupport.singleStepReplaceRecipe())));
        assertEquals(TinkersPlan.Status.NEEDS_SELECTION, missingOld.status());
        assertTrue(missingOld.steps().isEmpty(), "a lost old tool stops for re-selection; it never auto-builds");
        assertEquals(ToolOperation.REPLACE_PART, missingOld.operation());
        assertEquals("rts.automation.tinkers.reason.toolMissing", missingOld.reasonKey());
    }

    @Test
    void unsafeToolNoChangeAndFullUpgradeSlotAreDistinctOutcomes() {
        List<TinkersRecipe> recipes = List.of(TinkersTestSupport.singleStepReplaceRecipe(),
                TinkersTestSupport.upgradeRecipe());
        TinkersPlan unsafe = TinkersPlanner.plan(replace("pick-1"), ctx(TinkersStatus.AVAILABLE,
                List.of(TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 0)), TinkersTestSupport.allStations(),
                TinkersTestSupport.fullStock(), recipes));
        assertEquals(TinkersPlan.Status.UNSAFE_TOOL, unsafe.status());
        assertEquals("rts.automation.tinkers.reason.toolUnsafe", unsafe.reasonKey());
        assertTrue(unsafe.steps().isEmpty());

        TinkersPlan unchanged = TinkersPlanner.plan(replace("pick-1"), ctx(TinkersStatus.AVAILABLE,
                List.of(TinkersTestSupport.tool("pick-1", "pickaxe", "diamond", 40)),
                TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(), recipes));
        assertEquals(TinkersPlan.Status.UNCHANGED, unchanged.status());
        assertTrue(unchanged.steps().isEmpty());

        TinkersToolState full = new TinkersToolState("pick-full", TinkersTestSupport.tool("pick-full", "pickaxe",
                "iron", 40).itemKey(), TinkersTestSupport.SLOT, "pickaxe",
                TinkersTestSupport.tool("pick-full", "pickaxe", "iron", 40).parts(), 40, 100, List.of(), 0,
                "hotbar", 10L, 1L);
        TinkersPlan slotFull = TinkersPlanner.plan(new TinkersJobRequest("pick-full", "pickaxe",
                ToolOperation.REPLACE_PART, "", "", "diamond", false),
                ctx(TinkersStatus.AVAILABLE, List.of(full), TinkersTestSupport.allStations(),
                        TinkersTestSupport.fullStock(), recipes));
        assertEquals(TinkersPlan.Status.BLOCKED, slotFull.status());
        assertEquals("rts.automation.tinkers.reason.upgradeSlotFull", slotFull.reasonKey());
        assertTrue(slotFull.steps().isEmpty());
    }

    @Test
    void upgradeMapsToExistingReplacePartAndMissingStationOrRecipeIsExplicit() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersJobRequest upgrade = new TinkersJobRequest("pick-1", "pickaxe", ToolOperation.REPLACE_PART,
                "", "", "diamond", false);
        TinkersPlan noStation = TinkersPlanner.plan(upgrade, ctx(TinkersStatus.AVAILABLE, List.of(tool),
                List.of(), TinkersTestSupport.fullStock(), List.of(TinkersTestSupport.upgradeRecipe())));
        assertEquals(TinkersPlan.Status.MISSING_STATION, noStation.status());
        assertEquals("STATION", noStation.missing().get(0).kind());
        assertEquals("TOOL_STATION", noStation.missing().get(0).key());

        TinkersPlan ready = TinkersPlanner.plan(upgrade, ctx(TinkersStatus.AVAILABLE, List.of(tool),
                TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.upgradeRecipe())));
        assertEquals(TinkersPlan.Status.READY, ready.status());
        assertEquals(ToolOperation.REPLACE_PART, ready.operation());
        assertEquals(1, ready.neededItems().get(TinkersTestSupport.UPGRADE));
        assertEquals("rts.automation.tinkers.reason.upgradeReady", ready.reasonKey());
        assertEquals(ToolOperation.REPLACE_PART, ready.steps().get(0).operation());

        TinkersPlan noRecipe = TinkersPlanner.plan(replace("pick-1"), ctx(TinkersStatus.AVAILABLE,
                List.of(tool), TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(), List.of()));
        assertEquals(TinkersPlan.Status.BLOCKED, noRecipe.status());
        assertEquals("rts.automation.tinkers.reason.noRecipe", noRecipe.reasonKey());
        assertEquals("RECIPE", noRecipe.missing().get(0).kind());
    }

    @Test
    void jobRequestParametersRoundTripAndUnknownKeysAreRejected() {
        TinkersJobRequest request = new TinkersJobRequest("pick-1", "pickaxe", ToolOperation.REPLACE_PART,
                "head", "diamond", "", false);
        assertEquals(request, TinkersJobRequest.parseParams(request.toParams()));
        TinkersJobRequest upgrade = new TinkersJobRequest("pick-1", "pickaxe", ToolOperation.REPLACE_PART,
                "", "", "diamond", false);
        assertEquals(upgrade, TinkersJobRequest.parseParams(upgrade.toParams()));
        TinkersJobRequest build = new TinkersJobRequest("", "pickaxe", ToolOperation.BUILD_NEW,
                "", "", "", true);
        assertEquals(build, TinkersJobRequest.parseParams(build.toParams()));
        assertThrows(IllegalArgumentException.class, () -> TinkersJobRequest.parseParams(
                Map.of("operation", "INSPECT", "toolId", "pick-1", "unknown", "x")));
        assertThrows(IllegalArgumentException.class, () -> TinkersJobRequest.parseParams(
                Map.of("operation", "UPGRADE", "toolId", "pick-1")));
        assertThrows(IllegalArgumentException.class, () -> new TinkersJobRequest("pick-1", "pickaxe",
                ToolOperation.REPLACE_PART, "head", "diamond", "diamond", false));
    }
}
