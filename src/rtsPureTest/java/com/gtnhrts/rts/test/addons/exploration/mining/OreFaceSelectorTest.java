package com.gtnhrts.rts.test.addons.exploration.mining;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.test.addons.exploration.mining.fakes.PureMiningBasics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pure-classpath contract fixtures for measured-or-exposed selection. Production P117-backed
 * selection is covered in r2Test's MiningModuleSmokeTest (OreFaceSelectorTest inner class).
 */
final class OreFaceSelectorTest {
    @Test
    void measuredTargetRequiresLoadedNonAirPassableAccessAndStableOrdering() {
        for (EvidenceGrade grade : EvidenceGrade.values()) {
            assertEquals(grade == EvidenceGrade.MEASURED, grade.mayTarget(), grade.name());
        }
        BlockPos ore = new BlockPos(0, 65, 0);
        BlockPos player = new BlockPos(0, 65, 1);
        LinkedHashMap<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        blocks.put(ore, PureMiningBasics.block(ore, "mod:ore", true, false, false, true));
        blocks.put(player, PureMiningBasics.block(player, "minecraft:air", true, true, false, false));
        blocks.put(PureMiningBasics.offset(ore, BlockFace.UP),
                PureMiningBasics.block(PureMiningBasics.offset(ore, BlockFace.UP), "minecraft:air", true, true,
                        false, false));
        List<PureMiningBasics.FaceChoice> choices = PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks);
        assertEquals(2, choices.size());
        assertEquals(BlockFace.SOUTH, choices.get(0).face());
        assertEquals(0L, choices.get(0).distance());
        assertEquals(choices, PureMiningBasics.exposedChoices(ore, "mod:ore", player, new LinkedHashMap<>(blocks)));
        assertTrue(PureMiningBasics.exposedChoices(ore, "mod:other", player, blocks).isEmpty());
    }

    @Test
    void hiddenUnloadedHazardOrAirFacesNeverEnterCandidateList() {
        BlockPos ore = new BlockPos(0, 65, 0);
        BlockPos player = new BlockPos(0, 65, 1);
        LinkedHashMap<BlockPos, BlockView> blocks = new LinkedHashMap<>();
        blocks.put(ore, PureMiningBasics.block(ore, "mod:ore", true, false, false, true));
        assertTrue(PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks).isEmpty(),
                "an opaque/missing neighbour is not exposure");
        blocks.put(player, PureMiningBasics.block(player, "minecraft:lava", true, true, false, false, "rts:hazard"));
        assertTrue(PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks).isEmpty());
        blocks.put(player, PureMiningBasics.block(player, "minecraft:air", false, true, false, false));
        assertTrue(PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks).isEmpty(),
                "unloaded is never air");
        blocks.put(player, PureMiningBasics.block(player, "minecraft:air", true, true, false, false));
        assertFalse(PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks).isEmpty());
        blocks.put(ore, PureMiningBasics.block(ore, "minecraft:air", true, true, false, false));
        assertTrue(PureMiningBasics.exposedChoices(ore, "mod:ore", player, blocks).isEmpty());
    }
}
