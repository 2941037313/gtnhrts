package com.gtnhrts.rts.test.autocore.recipe;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.autocore.recipe.model.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class RecipeCatalogBuildOrderTest {
    @Test
    void duplicateSameRecipeKeySameContentMergesWithoutConflictDiagnostics() {
        Recipe a = RecipeCatalogModelTest.Fixtures.recipe("test:same");
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder("cat", 1L, RecipeModelLimits.standard());
        RecipeModelResult first = builder.add(a);
        RecipeModelResult second = builder.add(a);
        assertTrue(first.accepted());
        assertTrue(second.accepted());
        RecipeCatalog catalog = builder.build();
        assertEquals(1, catalog.recipes().size());
        assertEquals(a.id(), catalog.byId(a.id()).orElseThrow().id());
        assertTrue(catalog.diagnostics().isEmpty());
        assertEquals(1, catalog.byOutput(com.gtnhrts.rts.api.resource.ItemKey.of("test:output", 0, "")).size());
        assertEquals(catalog, builder.build());
    }

    @Test
    void conflictingContentOrSourceUnderSameRecipeKeyRejectsWholeGroupDeterministically() {
        Recipe a1 = RecipeCatalogModelTest.Fixtures.recipe("test:dup");
        Recipe a2 = RecipeCatalogModelTest.Fixtures.variant("test:dup", "source", 900);
        Recipe other = RecipeCatalogModelTest.Fixtures.recipe("test:other");
        RecipeCatalogBuilder first = new RecipeCatalogBuilder("cat", 2L, RecipeModelLimits.standard());
        first.add(a1); first.add(other); first.add(a2);
        RecipeCatalog c1 = first.build();
        RecipeCatalogBuilder second = new RecipeCatalogBuilder("cat", 2L, RecipeModelLimits.standard());
        second.add(a2); second.add(other); second.add(a1);
        RecipeCatalog c2 = second.build();
        assertEquals(c1, c2);
        assertEquals(RecipeStableKeys.catalogKey(c1), RecipeStableKeys.catalogKey(c2));
        assertTrue(c1.byId(a1.id()).isEmpty());
        assertEquals(1, c1.recipes().size());
        assertEquals(other.id(), c1.recipes().get(0).id());
        assertTrue(c1.diagnostics().size() == 1);
        PlanDiagnostic conflict = c1.diagnostics().get(0);
        assertEquals("RTS-PLAN-002", conflict.code());
        assertEquals(PlanSeverity.ERROR, conflict.severity());
        assertEquals("rts.automation.recipe.model.diag.duplicate_conflict", conflict.messageKey());
        assertEquals("test:dup", conflict.nodeKey());
        assertEquals("test:dup", conflict.args().get("recipeId"));
        assertEquals(2, conflict.args().get("count"));
        assertEquals(-1, conflict.stageIndex());
        // same id but identical normalized content is not a conflict.
        RecipeCatalogBuilder identical = new RecipeCatalogBuilder("cat", 2L, RecipeModelLimits.standard());
        identical.add(a1); identical.add(RecipeCatalogModelTest.Fixtures.recipe("test:dup"));
        assertEquals(1, identical.build().recipes().size());
        assertTrue(identical.build().diagnostics().isEmpty());
    }

    @Test
    void insertionOrderDoesNotChangeRecipesDiagnosticsOrCatalogKey() {
        Recipe a = RecipeCatalogModelTest.Fixtures.recipe("test:a");
        Recipe b = RecipeCatalogModelTest.Fixtures.variant("test:b", "source", 55);
        Recipe c = RecipeCatalogModelTest.Fixtures.variant("test:c", "source", 77);
        RecipeCatalogBuilder b1 = new RecipeCatalogBuilder("catalog-x", 7L, RecipeModelLimits.standard());
        b1.add(a); b1.add(b); b1.add(c);
        RecipeCatalogBuilder b2 = new RecipeCatalogBuilder("catalog-x", 7L, RecipeModelLimits.standard());
        b2.add(c); b2.add(a); b2.add(b);
        RecipeCatalog c1 = b1.build();
        RecipeCatalog c2 = b2.build();
        assertEquals(List.of(a.id(), b.id(), c.id()), c1.recipes().stream().map(Recipe::id).toList());
        assertEquals(c1.recipes(), c2.recipes());
        assertEquals(c1.diagnostics(), c2.diagnostics());
        assertEquals(RecipeStableKeys.catalogKey(c1), RecipeStableKeys.catalogKey(c2));
        assertEquals(RecipeStableKeys.catalogKey(c1), RecipeStableKeys.catalogKey(b1.build()));
    }

    @Test
    void maxRecipesKeepsSortedPrefixAndReportsLimitExceededError() {
        Recipe a = RecipeCatalogModelTest.Fixtures.recipe("test:a");
        Recipe b = RecipeCatalogModelTest.Fixtures.variant("test:b", "source", 55);
        RecipeModelLimits limits = new RecipeModelLimits(1, 16, 16, 64, 64, 128);
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder("cat-limit", 0L, limits);
        builder.add(b);
        builder.add(a);
        RecipeCatalog catalog = builder.build();
        assertEquals(1, catalog.recipes().size());
        assertEquals(a.id(), catalog.recipes().get(0).id());
        assertEquals(1, catalog.diagnostics().size());
        PlanDiagnostic limit = catalog.diagnostics().get(0);
        assertEquals("RTS-PLAN-002", limit.code());
        assertEquals(PlanSeverity.ERROR, limit.severity());
        assertEquals("rts.automation.recipe.model.diag.limit_exceeded", limit.messageKey());
        assertEquals("cat-limit", limit.nodeKey());
        assertEquals(1, limit.args().get("maxRecipes"));
        assertEquals(2, limit.args().get("received"));
        assertEquals(catalog, builder.build());
        assertTrue(RecipeStableKeys.catalogKey(catalog).startsWith("cat-limit@0#"));
    }

    @Test
    void addCatalogPreservesSourceDiagnosticsAndInvalidAddsAreWarnedAndSorted() {
        Recipe validA = RecipeCatalogModelTest.Fixtures.recipe("test:za");
        Recipe validB = RecipeCatalogModelTest.Fixtures.variant("test:aa", "source", 44);
        PlanDiagnostic sourceDiag = RecipeModelDiagnostics.diagnostic("RTS-PLAN-002", PlanSeverity.WARN,
                "source_invalid", "test:zz", Map.of("source", "reader"));
        RecipeCatalog source = new RecipeCatalog("source", 1L, List.of(validA, validB), List.of(sourceDiag));
        Recipe invalid = new Recipe(RecipeId.parse("test:bad"), "source", RecipeKind.CRAFTING, "group",
                List.of(), validA.outputs(), validA.conditions(), null, 10, Set.of());
        RecipeCatalogBuilder builder = new RecipeCatalogBuilder("merged", 1L, RecipeModelLimits.standard());
        builder.addCatalog(source);
        RecipeModelResult rejected = builder.add(invalid);
        assertFalse(rejected.accepted());
        RecipeCatalog catalog = builder.build();
        assertEquals(List.of("test:aa", "test:za"), catalog.recipes().stream()
                .map(r -> r.id().canonical()).toList());
        assertEquals(2, catalog.diagnostics().size());
        assertEquals("test:bad", catalog.diagnostics().get(0).nodeKey());
        assertEquals("rts.automation.recipe.model.diag.inputs_invalid", catalog.diagnostics().get(0).messageKey());
        assertEquals("test:zz", catalog.diagnostics().get(1).nodeKey());
        assertEquals("rts.automation.recipe.model.diag.source_invalid", catalog.diagnostics().get(1).messageKey());
        assertEquals(RecipeModelDiagnostics.sorted(catalog.diagnostics()), catalog.diagnostics());
        assertEquals(catalog, builder.build());
    }
}
