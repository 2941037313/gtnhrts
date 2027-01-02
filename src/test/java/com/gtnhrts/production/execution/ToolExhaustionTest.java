package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.recipe.GtCraftToolsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolExhaustionTest {
    @Test void aReplacementInTheBagMustFitTheSameRecipeSlotAndStillWork() {
        var stage = plan(64, Map.of(HAMMER.withCraftUses(64), 1, BLANK, 64), Map.of()).stages.get(0);
        assertTrue(StageSupplies.deficits(Map.of(JACK.withCraftUses(1), 1), Map.of(), stage).isEmpty());
        assertEquals(Map.of(HAMMER, 1), StageSupplies.deficits(Map.of(JACK.withCraftUses(0), 1), Map.of(), stage));
        assertEquals(Map.of(HAMMER, 1), StageSupplies.deficits(Map.of(GtCraftTools.Role.MORTAR.key(), 1), Map.of(), stage));
    }

    @Test void finishOldHammerThenRecoverExactlyThirtyTwoAfterSelection(@TempDir Path dir) {
        var stock = Map.of(HAMMER.withCraftUses(32), 1, BLANK, 64, IRON, 6);
        var first = plan(64, stock, Map.of());
        assertTrue(first.success, first.summary);
        var stage = first.stages.get(0);
        assertTrue(StageSupplies.deficits(stock, stage.consumedInputs, stage).isEmpty());
        assertEquals(Map.of(HAMMER, 1), StageSupplies.deficits(Map.of(HAMMER.withCraftUses(0), 1), Map.of(), stage));
        var job = new ProductionJob(first);
        job.recordCraftReceipt(0, 32);
        assertFalse(job.replanForMissingTool(0, IngredientSpec.tool(List.of(JACK), "preview")));
        assertTrue(job.replanForMissingTool(0, IngredientSpec.tool(List.of(HAMMER), "actual")));
        assertTrue(job.needsToolReplan());
        var snap = new JobRecoveryManager.RecoverySnapshot(OUT, 64, 0, true, List.of(), 1L,
                Map.of(), Map.of()).bind("hammer").checkpointJob(null, true, job);
        assertEquals(32, snap.computeRemaining(32));
        assertEquals(32, snap.computeRemaining(0));
        var stockNow = Map.of(BLANK, 32, IRON, 6, OUT, 32);
        var proposal = plan(snap.computeRemaining(32), stockNow, Map.of());
        assertTrue(proposal.success, proposal.summary);
        assertEquals(GtCraftTools.Role.HARD_HAMMER, GtCraftTools.AUTO.firstChoice(proposal, Map.of()));
        var file = dir.resolve("pause.properties").toFile();
        JobRecoveryManager.writeSnapshot(file, snap);
        var paused = JobRecoveryManager.readSnapshot(file);
        assertNotNull(paused);
        var queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(dir.resolve("test.json").toFile());
        assertTrue(queue.setToolPreference(GtCraftTools.Role.HARD_HAMMER, "Iron"));
        var pins = queue.toolPreferences().planningInput(paused.recipePins);
        var resumed = plan(paused.computeRemaining(32), stockNow, pins);
        assertTrue(resumed.success, resumed.summary);
        assertNull(queue.toolPreferences().firstChoice(resumed, pins));
        assertEquals(2, resumed.stages.size());
        assertEquals(1, resumed.stages.get(0).batches);
        assertEquals(HAMMER, resumed.stages.get(0).recipe.primaryOutput);
        assertEquals(32, resumed.stages.get(1).batches);
        var completion = new ProductionJob(resumed);
        completion.recordCraftReceipt(1, 32);
        assertEquals(0, paused.checkpointJob(null, true, completion).computeRemaining(64));
    }
}
