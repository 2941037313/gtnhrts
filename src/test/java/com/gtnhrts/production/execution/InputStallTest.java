package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class InputStallTest {
    private static final ItemKey COPPER = ItemKey.of("gregtech:gt.metaitem.01", 2035);
    private static final ItemKey TIN = ItemKey.of("gregtech:gt.metaitem.01", 2057);
    private static final BlockPos3 A = new BlockPos3(1, 4, 3);
    private static final BlockPos3 B = new BlockPos3(2, 4, 3);

    private final Set<InputStall.Source> reviewed = new HashSet<>();

    private InputStall shortOfCopper(BlockPos3... sources) {
        InputStall stall = new InputStall();
        stall.recordStage(List.of(COPPER), false, Map.of(COPPER, Set.of(sources)));
        return stall;
    }

    @Test
    void bronzePipesCanRecoverFromTwoDifferentStaleChestsBeforeTheFirstSmelt() {
        assertTrue(shortOfCopper(A).shouldReplan(false, 0, reviewed)); // 58/66
        assertTrue(shortOfCopper(B).shouldReplan(false, 1, reviewed)); // 23/39
        assertFalse(shortOfCopper(A, B).shouldReplan(false, 2, reviewed));
        assertTrue(shortOfCopper(A).shouldReplan(false, 0, new HashSet<>()));
    }

    @Test
    void observationsFromASingleSweepAreConsumedTogether() {
        assertTrue(shortOfCopper(A, B).shouldReplan(true, 0, reviewed));
        assertFalse(shortOfCopper(B).shouldReplan(false, 1, reviewed));
        assertFalse(shortOfCopper(A).shouldReplan(false, 1, reviewed));
    }

    @Test
    void onlySourcesOfTheActualMissingMaterialCanTriggerARecheck() {
        InputStall stall = new InputStall();
        stall.recordStage(List.of(COPPER), false, Map.of(TIN, Set.of(A)));
        assertFalse(stall.shouldReplan(false, 0, reviewed));
        assertTrue(shortOfCopper(A).shouldReplan(false, 0, reviewed));
        InputStall tin = new InputStall();
        tin.recordStage(List.of(TIN), false, Map.of(TIN, Set.of(A)));
        assertTrue(tin.shouldReplan(false, 1, reviewed));
    }

    @Test
    void manganeseAndMoldCanBeRecheckedAfterExtractionButNotInAStationaryLoop() {
        ItemKey manganese = ItemKey.fluid("molten.manganese");
        InputStall stall = new InputStall();
        stall.recordStage(List.of(manganese), true, Map.of(manganese, Set.of(A)));
        assertTrue(stall.shouldReplan(true, 0, reviewed)); // 15984/16000 mB，模具也未就绪
        assertFalse(stall.shouldReplan(false, 1, reviewed));
    }

    @Test
    void toolAloneOrAnUnavailableStationCannotTriggerAMaterialRetry() {
        InputStall stall = new InputStall();
        assertFalse(stall.shouldReplan(true, 0, reviewed));
        stall.recordStage(List.of(), true, Map.of(COPPER, Set.of(A)));
        assertFalse(stall.shouldReplan(true, 0, reviewed));
    }

    @Test
    void newChestsAndCompletedWorkCannotBypassTheOrderLimit() {
        assertFalse(shortOfCopper(A).shouldReplan(false, 12, reviewed));
        assertFalse(shortOfCopper(B).shouldReplan(true, 12, reviewed));
    }
}
