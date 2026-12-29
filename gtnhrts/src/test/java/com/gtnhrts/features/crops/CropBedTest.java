package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsFarmBuilderPlanner.*;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.navigation.control.InputOverrideHandler.Input;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CropBedTest {
    private static final CropsFarmZone ZONE = new CropsFarmZone("north","北田",0,0,6,6,4,null);
    private static final ItemKey ROCK = ItemKey.of("minecraft:cobblestone",0,"圆石");
    private static final BlockPos3 CENTER = new BlockPos3(3,4,3);
    private static final FarmLayout AREA = new FarmLayout(ZONE,List.of(),
            List.of(CENTER.offset(-1,-1,0),CENTER.offset(1,-1,0),CENTER.offset(0,-1,0)),
            List.of(CENTER.offset(-1,0,0),CENTER.offset(1,0,0)),List.of(CENTER),1);

    private static class Patch implements BlockInspector {
        public FarmLayout layout(CropsFarmZone z) { return AREA; }
        public boolean isAirOrReplaceable(int x,int y,int z) { return y >= 4 && x > 0; }
        public boolean isProtectedContainer(int x,int y,int z) { return false; }
        public boolean isSolid(int x,int y,int z) { return y < 4; }
        public boolean isWaterSource(int x,int y,int z) { return false; }
        public boolean isDirtOrGrass(int x,int y,int z) { return y == 3; }
        public boolean isFarmland(int x,int y,int z) { return false; }
        public boolean isCropStick(int x,int y,int z) { return false; }
        public boolean hasPlantedCrop(int x,int y,int z) { return false; }
        public boolean matchesBlockKey(int x,int y,int z,ItemKey k) { return false; }
    }

    private static UnderSoilResolver stone(boolean alreadyPlaced) {
        return new UnderSoilResolver() {
            public boolean isExistingUnderSoilSatisfied(int x,int y,int z,String id,boolean cross) {
                return !cross || alreadyPlaced;
            }
            public ItemKey resolveDesiredUnderSoil(String id,boolean cross) { return cross ? ROCK : null; }
        };
    }

    private static MaterialRequirements materials(int rocks,boolean placed) {
        return CropsFarmBuilderPlanner.computeMissingMaterials(ZONE,new Patch(),List.of("a","b"),"stoneLily",
                id -> SoilSpec.DIRT, SoilSpec.custom(ROCK),stone(placed),0,0,false,0,0,
                Map.of(ROCK,rocks),Map.of(ROCK,rocks),Map.of("a",1,"b",1));
    }

    @Test void threePositionsUseFourSticksIncludingTheUpperLayer() {
        assertEquals(4,materials(2,false).cropSticksNeeded);
    }

    @Test void oneStoneCannotBeCountedOnBothLayers() {
        assertTrue(materials(1,false).underSoilBlocksNeeded.isEmpty());
        assertEquals(1,materials(1,false).extraSoilBlocksNeeded.get(ROCK));
        assertTrue(materials(2,false).extraSoilBlocksNeeded.isEmpty());
    }

    @Test void anExistingSubstrateDoesNotNeedASecondCopyInStorage() {
        var req = materials(0,true);
        assertTrue(req.underSoilBlocksNeeded.isEmpty());
        assertEquals(1,req.extraSoilBlocksNeeded.get(ROCK));
    }

    @Test void preservingAnExistingValidBedNeverClearsUnassignedColumns() {
        var steps = CropsFarmBuilderPlanner.planBuildSteps(ZONE,new Patch() {
            public boolean keepSoil(BlockPos3 pos,String id) { return true; }
        },List.of("a","b"),"c",id -> SoilSpec.FARMLAND,SoilSpec.custom(ROCK),stone(true));
        assertFalse(steps.isEmpty());
        assertTrue(steps.stream().allMatch(s -> AREA.parentCropPositions.contains(s.pos)
                || AREA.crossCropPositions.contains(s.pos)));
        assertTrue(steps.stream().noneMatch(s -> s.type == StepType.HOE_SOIL || s.type == StepType.DIG_UNDER_SOIL));
    }

    @Test void twoParentsAndCenterReceiveSeparateChecksAtTheirOwnCoordinates() {
        Map<BlockPos3,String> calls = new HashMap<>();
        var resolver = new UnderSoilResolver() {
            public boolean isExistingUnderSoilSatisfied(int x,int y,int z,String id,boolean cross) {
                calls.put(new BlockPos3(x,y,z), id+(cross?" center":" parent"));
                return true;
            }
            public ItemKey resolveDesiredUnderSoil(String id,boolean cross) {
                return fail("不能挖掉已符合条件的关键方块");
            }
        };
        CropsFarmBuilderPlanner.planBuildSteps(ZONE,new Patch(),List.of("stone","granite"),"iron",
                id -> SoilSpec.DIRT,SoilSpec.DIRT,resolver);
        assertEquals(Map.of(new BlockPos3(2,2,3),"stone parent",new BlockPos3(4,2,3),"granite parent",
                new BlockPos3(3,2,3),"iron center"),calls);
    }

    @Test void cropProtectionSurvivesDirectionChangesAndReleasesNormalMovement() {
        var input = new InputOverrideHandler();
        Input sprint = Input.SPRINT;
        Input sneak = Input.SNEAK;
        input.setCarefulWalk(true);
        input.clearAllKeys();
        input.setInput(sprint,true);
        assertTrue(input.isForced(sneak));
        assertFalse(input.isForced(sprint));
        input.setCarefulWalk(false);
        assertFalse(input.isForced(sneak));
        assertTrue(input.isForced(sprint));
        input.setCarefulWalk(true);
        input.finishPath(null);
        assertTrue(input.isForced(sneak));
        assertFalse(input.isForced(sprint));
        input.stopAll(null);
        assertFalse(input.isForced(sneak));
    }
}
