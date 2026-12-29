package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.*;
import com.gtnhrts.world.BlockPos3;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CropInheritanceTest {
    private final CropInheritance stock = new CropInheritance(new CropBreeding.StatGoal(31,31,31));
    private final CropRoute have = new CropRoute(List.of(),Set.of());

    @Test void betterParentsCanReplaceSlowLevelingButNotACompleteSeed() {
        stock.add("oak",new int[]{31,31,30},1);
        stock.add("pumpkin",new int[]{30,31,31},1);
        stock.add("spruce",new int[]{2,1,1},1);
        var edge = new CropMutationEdge("spruce",List.of("oak","pumpkin"));
        assertArrayEquals(new int[]{30,31,30},stock.predict(edge.parents));
        assertSame(edge,stock.prefer("spruce",List.of(edge),List.of(),id -> true,have));
        assertNull(stock.prefer("spruce",List.of(edge),List.of(),id -> !id.equals("oak"),have));
        stock.add("spruce",new int[]{31,31,31},1);
        assertNull(stock.prefer("spruce",List.of(edge),List.of(),id -> true,have));
    }

    @Test void highGrowthParentsCanSupplyMissingResistance() {
        var seeds = new CropInheritance(new CropBreeding.StatGoal(21,31,31));
        seeds.add("target",new int[]{21,31,27},1);
        seeds.add("a",new int[]{21,31,1},1);
        seeds.add("a",new int[]{31,31,31},1);
        seeds.add("b",new int[]{31,31,31},1);
        var edge = new CropMutationEdge("target",List.of("a","b"));
        assertArrayEquals(new int[]{31,31,31},seeds.predict(edge.parents));
        assertSame(edge,seeds.prefer("target",List.of(edge),List.of(),id -> true,have));
        seeds.add("target",new int[]{31,31,31},1);
        assertNull(seeds.prefer("target",List.of(edge),List.of(),id -> true,have));
    }

    @Test void poolMustNotConflictWithFixedRecipeOrUseMissingParents() {
        stock.add("a",new int[]{31,31,31},2);
        stock.add("b",new int[]{3,3,1},2);
        var pool = new MutationPoolDef("pool",List.of("a","b","unknown","target"));
        assertEquals(List.of("a","a"),stock.prefer("target",List.of(),List.of(pool),s->true,have).parents);
        var conflicts = List.of(new CropMutationEdge("other",List.of("a","a")),
                new CropMutationEdge("other",List.of("a","b")));
        var selected = stock.prefer("target",conflicts,List.of(pool),s->true,have);
        assertTrue(selected == null || selected.parents.equals(List.of("b","b")));
        assertNull(stock.predict(List.of("unknown","a")));
    }

    @Test void feedsLeastFertilizedParentEvenWhenMatureAndSkipsHealthySticksInCleanup() {
        var a = new CropPlotState(new BlockPos3(0,64,0),"a",1,1,1,true,false,false,true,52,false);
        var b = new CropPlotState(new BlockPos3(2,64,0),"b",1,1,1,true,false,false,true,3,false);
        var center = new CropPlotState(new BlockPos3(1,64,0),null,1,1,1,false,true,false);
        assertSame(b,CropCare.hungry(List.of(center,a,b),List.of(a.pos,b.pos),true,false,100,Map.of(),100));
        assertEquals(20,CropCare.threshold(true,true,30));
        assertFalse(CropCleanup.infected(center));
        assertFalse(CropCleanup.infected(a));
        assertTrue(CropCleanup.infected(new CropPlotState(b.pos,"b",1,1,1,false,false,false,false,3,true)));
    }
}
