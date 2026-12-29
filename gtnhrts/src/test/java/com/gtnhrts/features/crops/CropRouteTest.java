package com.gtnhrts.features.crops;

import com.gtnhrts.features.crops.CropsNhPlanner.CropMutationEdge;
import com.gtnhrts.features.crops.CropsNhPlanner.MutationPoolDef;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 不需要启动 Minecraft。用含重叠亲本的真实作物关系约束选路。 */
class CropRouteTest {
    private static CropMutationEdge edge(String output,String... parents) {
        return new CropMutationEdge(output,List.of(parents));
    }

    private static final List<CropMutationEdge> TREES = List.of(
            edge("rubber","jungle","spruce"),edge("spruce","oak","pumpkin"),
            edge("jungle","oak","vine"),edge("oak","wheat","mushroom"));

    @Test void completeFixedChainBeatsAOneStepGambleAndDeduplicatesSharedCrops() {
        var plan = CropRoute.find("rubber",Set.of("wheat","mushroom","vine","pumpkin"),TREES,
                List.of(new MutationPoolDef("trees",List.of("vine","rubber"))),null,id -> true);
        assertTrue(plan.missing().isEmpty());
        assertEquals(4,plan.steps().size());
        assertEquals("oak",plan.steps().get(0).outputCrop);
        assertEquals("rubber",plan.steps().get(3).outputCrop);
        assertFalse(plan.steps().stream().anyMatch(e -> e.poolMutation));
    }

    @Test void anIndependentBranchIsKeptWhenOneRootIsMissing() {
        var route = CropRoute.find("rubber",Set.of("cropsnh:oak","pumpkin"),TREES,List.of(),null,id -> true);
        assertEquals(Set.of("vine"),route.missing());
        assertTrue(route.steps().stream().anyMatch(e -> e.outputCrop.equals("spruce")));
    }

    @Test void onlyDistinctSpeciesCanTriggerFixedMutationsButTwoOfOnePoolMemberWork() {
        List<CropMutationEdge> invalid = List.of(edge("sticky","cane","cropsnh:cane"));
        assertFalse(CropRoute.find("sticky",Set.of("cane"),invalid,List.of(),null,id -> true).missing().isEmpty());
        var p = CropRoute.find("sticky",Set.of("cane"),invalid,
                List.of(new MutationPoolDef("reed",List.of("cane","sticky"))),null,id -> true);
        assertTrue(p.missing().isEmpty());
        assertTrue(p.steps().get(0).poolMutation);
        assertEquals(List.of("cane","cane"),p.steps().get(0).parents);
    }

    @Test void poolParentsMustAvoidAnUnrelatedFixedRecipe() {
        var conflict = List.of(edge("other","a","b"));
        var pool = new MutationPoolDef("any",List.of("a","b","wanted"));
        var pair = CropsNhRegistryBridge.chooseBestPoolParents("wanted",pool,List.of("a","b"),conflict,null);
        assertEquals(2,pair.size());
        assertEquals(pair.get(0),pair.get(1));
    }

    @Test void growableAlternativeWinsAndUnavailableMaterialsDoNotEraseTheOnlyRoute() {
        List<CropMutationEdge> fixed = List.of(edge("ore","silver","rock"),edge("ore","iron","rock"));
        var known = Set.of("iron","silver","rock");
        var viable = CropRoute.find("ore",known,fixed,List.of(),null,id -> !"silver".equals(id));
        assertEquals(List.of("iron","rock"),viable.steps().get(0).parents);
        var missingBlock = CropRoute.find("ore",known,fixed,List.of(),null,id -> !"ore".equals(id));
        assertFalse(missingBlock.steps().isEmpty());
    }

    @Test void cycleDoesNotInventACropOrReportItAsAlreadyOwned() {
        var route = CropRoute.find("a",Set.of("wheat"),
                List.of(edge("a","b","wheat"),edge("b","wheat","a")),List.of(),null,id -> true);
        assertTrue(route.steps().isEmpty());
        assertFalse(route.missing().isEmpty());
    }

    @Test void sharedIntermediateMayAlreadyExist() {
        var route = CropRoute.find("rubber",Set.of("jungle","spruce"),TREES,List.of(),null,id -> true);
        assertEquals(List.of(TREES.get(0)),route.steps());
    }

    @Test void unavailableParentsWithOrdinarySeedsAreReportedEvenIfOtherRecipesFormCycles() {
        var fixed = List.of(edge("spruce","oak","pumpkin"),edge("oak","spruce","pumpkin"),
                edge("pumpkin","spruce","oak"));
        var route = CropRoute.find("spruce",Set.of(),fixed,List.of(),null,id -> true,id -> true);
        assertEquals(Set.of("oak","pumpkin"),route.missing());
        assertEquals(List.of(fixed.get(0)),route.steps());
    }

    @Test void realParentsBeatAnUncollectedSaplingWhenTheOtherBranchIsMissing() {
        var route = CropRoute.find("rubber",Set.of("wheat","mushroom","vine"),TREES,List.of(),
                null,id -> true,id -> id.equals("oak"));
        assertEquals(Set.of("pumpkin"),route.missing());
        assertTrue(route.steps().stream().anyMatch(e -> e.outputCrop.equals("oak")));
    }

    @Test void missingSoilDoesNotHideFixedRecipeFromThePoolConflictCheck() {
        var fixed = List.of(edge("other","cropsnh:a","b"));
        var pool = new MutationPoolDef("mixed",List.of("a","b","wanted"));
        var route = CropRoute.find("wanted",Set.of("a","b"),fixed,List.of(pool),
                (out,p,known,recipes) -> List.of("b","a"),id -> !"other".equals(id));
        assertEquals(1,route.steps().size());
        var pair = route.steps().get(0).parents;
        assertEquals(2,pair.size());
        assertEquals(pair.get(0),pair.get(1));
    }

    @Test void explicitParentsMustMatchARealFieldRecipe() {
        var pool = new MutationPoolDef("reed",List.of("cane","sticky","jungle"));
        var fixed = List.of(edge("spruce","cane","jungle"));
        var pools = List.of(pool);
        assertSame(fixed.get(0),CropRoute.explicitRecipe("spruce",List.of("jungle","cropsnh:cane"),fixed,pools));
        assertTrue(CropRoute.explicitRecipe("sticky",List.of("cane","cane"),fixed,pools).poolMutation);
        assertNull(CropRoute.explicitRecipe("sticky",List.of("jungle","cane"),fixed,pools));
        assertNull(CropRoute.explicitRecipe("sticky",List.of("a","b"),fixed,pools));
    }
}
