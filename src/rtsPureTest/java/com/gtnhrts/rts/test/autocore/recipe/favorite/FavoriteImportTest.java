package com.gtnhrts.rts.test.autocore.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteAction;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportItem;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportOptions;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImportPlan;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteImporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteMatchStatus;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import com.gtnhrts.rts.autocore.recipe.favorite.RecipeSelectionSnapshot;
import com.gtnhrts.rts.api.recipe.Recipe;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FavoriteImportTest {

    private static byte[] export(FavoriteEntry... entries) {
        return FavoriteExporter.preview(List.of(entries)).bytes();
    }

    private static FavoriteEntry favoriteA(String id, String name) {
        return FavoriteFixtures.entry(id, name, FavoriteFixtures.recipeA(),
                FavoriteSelectionMode.PINNED);
    }

    private static Recipe canonical(Recipe recipe) {
        return RecipeSelectionSnapshot.of(recipe).recipe();
    }

    private static FavoriteImportPlan plan(FavoriteList existing, byte[] data,
            FavoriteImportOptions options, com.gtnhrts.rts.api.recipe.RecipeCatalog catalog) {
        return FavoriteImporter.plan(existing, catalog, data, options, "global");
    }

    @Test
    void newExactFavoriteIsImportedOnceAndReimportDeduplicates() {
        FavoriteEntry exported = favoriteA("fav-a", "Circuit A");
        byte[] data = export(exported);
        byte[] original = data.clone();
        FavoriteList empty = FavoriteList.empty();
        FavoriteImportPlan first = plan(empty, data, FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA()));
        assertEquals(1, first.report().accepted());
        assertEquals(1, first.report().total());
        assertEquals(0, first.report().skipped());
        FavoriteImportItem item = first.report().items().get(0);
        assertEquals(FavoriteMatchStatus.NEW, item.matchStatus());
        assertTrue(item.applied());
        assertEquals("fav-a", item.assignedId());
        assertEquals("Circuit A", item.assignedName());
        assertTrue(first.needsWrite());
        assertEquals(0, first.before().size());
        assertTrue(first.after().entries().get(0).ownerScope().equals("global"));
        assertEquals(canonical(FavoriteFixtures.recipeA()),
                first.after().entries().get(0).selection().recipe());
        assertEquals(1L, first.after().revision());
        assertTrue(empty.isEmpty(), "input list is immutable and unchanged");
        assertTrue(java.util.Arrays.equals(original, data), "source export bytes are untouched");

        FavoriteImportPlan second = plan(first.after(), data, FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA()));
        assertEquals(0, second.report().accepted());
        assertEquals(1, second.report().skipped());
        assertEquals(FavoriteMatchStatus.EXACT, second.report().items().get(0).matchStatus());
        assertFalse(second.needsWrite());
        assertSame(first.after(), second.after());
    }

    @Test
    void displayNameOnlyDifferenceMatchesExistingWithoutChangingRecipe() {
        FavoriteEntry existingEntry = FavoriteFixtures.entry("fav-a", "My Circuit",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteList existing = new FavoriteList(1, 3L, List.of(existingEntry));
        byte[] data = export(favoriteA("fav-a", "Old exported name"));
        FavoriteImportPlan result = plan(existing, data, FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA()));
        assertEquals(1, result.report().skipped());
        assertEquals(0, result.report().accepted());
        FavoriteImportItem item = result.report().items().get(0);
        assertEquals(FavoriteMatchStatus.NAME_ONLY, item.matchStatus());
        assertFalse(item.applied());
        assertTrue(item.actions().contains(FavoriteAction.SKIP));
        assertTrue(item.diff().stream().anyMatch(diff -> diff.field().equals("name")));
        assertFalse(result.needsWrite());
        assertSame(existing, result.after());
        assertEquals("My Circuit", result.after().findById("fav-a").orElseThrow().name());
        assertEquals(canonical(FavoriteFixtures.recipeA()),
                result.after().findById("fav-a").orElseThrow().selection().recipe());
    }

    @Test
    void sameNameDifferentContentKeepsBothWithNumberedName() {
        FavoriteList existing = new FavoriteList(1, 2L, List.of(favoriteA("fav-one", "Best")));
        FavoriteEntry incoming = FavoriteFixtures.entry("fav-two", "Best",
                FavoriteFixtures.recipeBEquivalent(), FavoriteSelectionMode.PINNED);
        FavoriteImportPlan result = plan(existing, export(incoming), FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                        FavoriteFixtures.recipeBEquivalent()));
        assertEquals(1, result.report().accepted());
        FavoriteImportItem item = result.report().items().get(0);
        assertEquals(FavoriteMatchStatus.SAME_NAME_CONFLICT, item.matchStatus());
        assertTrue(item.applied());
        assertEquals("fav-two", item.assignedId());
        assertEquals("Best (2)", item.assignedName());
        assertTrue(item.actions().contains(FavoriteAction.KEEP_BOTH));
        assertEquals(2, result.after().size());
        assertEquals("Best", result.after().findById("fav-one").orElseThrow().name());
        assertEquals("Best (2)", result.after().findById("fav-two").orElseThrow().name());
        assertEquals(FavoriteFixtures.recipeA().id(),
                result.after().findById("fav-one").orElseThrow().recipeId());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(),
                result.after().findById("fav-two").orElseThrow().recipeId());
    }

    @Test
    void sameIdDifferentContentKeepsBothWithNumberedId() {
        FavoriteEntry old = FavoriteFixtures.entry("fav-one", "Old",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry incoming = FavoriteFixtures.entry("fav-one", "New",
                FavoriteFixtures.recipeBEquivalent(), FavoriteSelectionMode.PINNED);
        FavoriteList existing = new FavoriteList(1, 2L, List.of(old));
        FavoriteImportPlan result = plan(existing, export(incoming), FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                        FavoriteFixtures.recipeBEquivalent()));
        FavoriteImportItem item = result.report().items().get(0);
        assertEquals(FavoriteMatchStatus.SAME_ID_CONFLICT, item.matchStatus());
        assertEquals("fav-one-2", item.assignedId());
        assertEquals("New", item.assignedName());
        assertEquals(2, result.after().size());
        assertEquals("Old", result.after().findById("fav-one").orElseThrow().name());
        assertEquals("New", result.after().findById("fav-one-2").orElseThrow().name());
        assertEquals(FavoriteFixtures.recipeA().id(),
                result.after().findById("fav-one").orElseThrow().recipeId());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(),
                result.after().findById("fav-one-2").orElseThrow().recipeId());
    }

    @Test
    void uniqueEquivalentRebindRequiresPerRowConfirmation() {
        byte[] data = export(favoriteA("fav-a", "Circuit A"));
        var catalog = FavoriteFixtures.catalog(FavoriteFixtures.recipeBEquivalent());
        FavoriteList empty = FavoriteList.empty();
        FavoriteImportPlan pending = plan(empty, data, FavoriteImportOptions.NONE, catalog);
        assertEquals(0, pending.report().accepted());
        assertEquals(0, pending.report().rebound());
        assertEquals(1, pending.report().needsRepair());
        assertFalse(pending.needsWrite());
        FavoriteImportItem pendingItem = pending.report().items().get(0);
        assertEquals(FavoriteMatchStatus.EQUIVALENT_REBIND, pendingItem.matchStatus());
        assertFalse(pendingItem.applied());
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(), pendingItem.resolvedRecipe().id());
        assertTrue(pendingItem.actions().contains(FavoriteAction.CONFIRM_REBIND));
        assertTrue(pendingItem.diff().stream().anyMatch(diff -> diff.field().equals("recipe.id")
                && diff.before().equals("gt:assembler/circuit_a")
                && diff.after().equals("gt:assembler/circuit_b")));

        FavoriteImportPlan confirmed = plan(empty, data,
                FavoriteImportOptions.confirmRebind(0), catalog);
        assertEquals(1, confirmed.report().accepted());
        assertEquals(1, confirmed.report().rebound());
        assertEquals(0, confirmed.report().needsRepair());
        FavoriteImportItem item = confirmed.report().items().get(0);
        assertTrue(item.applied());
        assertEquals(FavoriteMatchStatus.EQUIVALENT_REBIND, item.matchStatus());
        assertTrue(item.actions().contains(FavoriteAction.IMPORT));
        FavoriteEntry imported = confirmed.after().findById("fav-a").orElseThrow();
        assertEquals(FavoriteFixtures.recipeBEquivalent().id(), imported.recipeId());
        assertEquals(canonical(FavoriteFixtures.recipeBEquivalent()), imported.selection().recipe());
        assertEquals("global", imported.ownerScope());
    }

    @Test
    void changedRecipeFieldsRequirePerRowConfirmation() {
        byte[] data = export(favoriteA("fav-a", "Circuit A"));
        var catalog = FavoriteFixtures.catalog(FavoriteFixtures.recipeAChance());
        FavoriteList empty = FavoriteList.empty();
        FavoriteImportPlan pending = plan(empty, data, FavoriteImportOptions.NONE, catalog);
        assertEquals(1, pending.report().needsRepair());
        FavoriteImportItem pendingItem = pending.report().items().get(0);
        assertEquals(FavoriteMatchStatus.FIELD_CHANGED, pendingItem.matchStatus());
        assertFalse(pendingItem.applied());
        assertEquals("gt:assembler/circuit_a", pendingItem.resolvedRecipe().id().canonical());
        assertTrue(pendingItem.actions().contains(FavoriteAction.CONFIRM_FIELD_CHANGE));
        assertTrue(pendingItem.diff().stream().anyMatch(diff ->
                diff.field().equals("recipe.outputs[0].chanceBp")
                        && diff.before().equals("10000") && diff.after().equals("8000")));

        FavoriteImportPlan confirmed = plan(empty, data,
                FavoriteImportOptions.confirmFieldChange(0), catalog);
        assertEquals(1, confirmed.report().accepted());
        assertEquals(0, confirmed.report().rebound());
        FavoriteImportItem item = confirmed.report().items().get(0);
        assertTrue(item.applied());
        assertEquals(FavoriteMatchStatus.FIELD_CHANGED, item.matchStatus());
        FavoriteEntry imported = confirmed.after().findById("fav-a").orElseThrow();
        assertEquals(canonical(FavoriteFixtures.recipeAChance()), imported.selection().recipe());
        assertTrue(confirmed.report().diffs().stream().anyMatch(diff ->
                diff.field().equals("recipe.outputs[0].chanceBp")));

        // A confirmation for a different row index never confirms this row.
        FavoriteImportPlan wrongRow = plan(empty, data,
                new FavoriteImportOptions(Set.of(), Set.of(1)), catalog);
        assertEquals(1, wrongRow.report().needsRepair());
        assertFalse(wrongRow.needsWrite());
    }

    @Test
    void ambiguousOrUnavailableRecipesStayPendingEvenWithConfirmation() {
        byte[] data = export(favoriteA("fav-a", "Circuit A"));
        FavoriteList empty = FavoriteList.empty();
        FavoriteImportOptions allConfirmed = new FavoriteImportOptions(Set.of(0), Set.of(0));
        FavoriteImportPlan multiple = plan(empty, data, allConfirmed,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeBEquivalent(),
                        FavoriteFixtures.recipeCEquivalent()));
        assertEquals(1, multiple.report().needsRepair());
        FavoriteImportItem multiItem = multiple.report().items().get(0);
        assertEquals(FavoriteMatchStatus.MULTIPLE_CANDIDATES, multiItem.matchStatus());
        assertFalse(multiItem.applied());
        assertNull(multiItem.resolvedRecipe());
        assertEquals(List.of(FavoriteFixtures.recipeBEquivalent().id(),
                FavoriteFixtures.recipeCEquivalent().id()), multiItem.candidateRecipeIds());
        assertTrue(multiItem.actions().contains(FavoriteAction.REPAIR));

        FavoriteImportPlan unavailable = plan(empty, data, allConfirmed,
                FavoriteFixtures.catalog());
        assertEquals(1, unavailable.report().needsRepair());
        FavoriteImportItem missingItem = unavailable.report().items().get(0);
        assertEquals(FavoriteMatchStatus.RECIPE_UNAVAILABLE, missingItem.matchStatus());
        assertFalse(missingItem.applied());
        assertNull(missingItem.resolvedRecipe());
        assertFalse(unavailable.needsWrite());
    }

    @Test
    void wholeFileTooNewCorruptLegacyOrOverLimitIsRejectedWithoutWrites() {
        FavoriteEntry existingEntry = favoriteA("fav-a", "Circuit A");
        FavoriteList existing = new FavoriteList(1, 1L, List.of(existingEntry));
        var catalog = FavoriteFixtures.catalog(FavoriteFixtures.recipeA());
        String tooNew = "{\"formatVersion\":2,\"generator\":\"gtnhrts-rts2/favorites\","
                + "\"entries\":[],\"checksum\":\"sha256:" + "0".repeat(64) + "\"}";
        FavoriteImportPlan planTooNew = plan(existing, tooNew.getBytes(StandardCharsets.UTF_8),
                FavoriteImportOptions.NONE, catalog);
        assertEquals(1, planTooNew.report().rejected());
        assertEquals("RTS-FAV-003", planTooNew.report().code());
        assertEquals(FavoriteMatchStatus.FORMAT_TOO_NEW,
                planTooNew.report().items().get(0).matchStatus());
        assertEquals(-1, planTooNew.report().items().get(0).sourceIndex());
        assertFalse(planTooNew.needsWrite());

        String legacy = "{\"formatVersion\":0,\"generator\":\"legacy\",\"entries\":[]}";
        FavoriteImportPlan planLegacy = plan(existing, legacy.getBytes(StandardCharsets.UTF_8),
                FavoriteImportOptions.NONE, catalog);
        assertEquals("RTS-FAV-002", planLegacy.report().code());
        assertEquals(FavoriteMatchStatus.FORMAT_UNSUPPORTED,
                planLegacy.report().items().get(0).matchStatus());

        FavoriteImportPlan corrupt = plan(existing, "{not json".getBytes(StandardCharsets.UTF_8),
                FavoriteImportOptions.NONE, catalog);
        assertEquals("RTS-FAV-004", corrupt.report().code());
        assertEquals(FavoriteMatchStatus.CORRUPT, corrupt.report().items().get(0).matchStatus());

        byte[] bom = new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf, '{', '}'};
        FavoriteImportPlan planBom = plan(existing, bom, FavoriteImportOptions.NONE, catalog);
        assertEquals("RTS-FAV-004", planBom.report().code());

        byte[] tooLarge = new byte[5000];
        java.util.Arrays.fill(tooLarge, (byte) ' ');
        FavoriteImportPlan planLarge = FavoriteImporter.plan(existing, catalog, tooLarge,
                FavoriteImportOptions.NONE, "global",
                new FavoriteLimits(64, 64, 64, 32, 16, 4096));
        assertEquals(1, planLarge.report().rejected());
        assertEquals("RTS-FAV-005", planLarge.report().code());
        assertEquals(FavoriteMatchStatus.LIMIT_EXCEEDED,
                planLarge.report().items().get(0).matchStatus());

        byte[] valid = export(favoriteA("fav-a", "Circuit A"));
        String tampered = new String(valid, StandardCharsets.UTF_8)
                .replace("\"name\":\"Circuit A\"", "\"name\":\"Tampered A\"");
        FavoriteImportPlan planTampered = plan(existing,
                tampered.getBytes(StandardCharsets.UTF_8), FavoriteImportOptions.NONE, catalog);
        assertEquals("RTS-FAV-004", planTampered.report().code());
        assertFalse(planTampered.needsWrite());
        assertSame(existing, planTampered.after());
        assertEquals(1, existing.size());
        assertEquals("Circuit A", existing.findById("fav-a").orElseThrow().name());
        assertEquals("RTS-FAV-001", FavoriteImporter.reject(existing,
                FavoriteMatchStatus.INVALID).report().code());
        assertEquals("RTS-FAV-004", FavoriteImporter.reject(existing,
                FavoriteMatchStatus.CORRUPT).report().code());
    }

    @Test
    void mixedBatchReportsDisjointCountsAndLeavesExistingIntact() {
        FavoriteEntry existingEntry = favoriteA("fav-existing", "Existing");
        FavoriteList existing = new FavoriteList(1, 5L, List.of(existingEntry));
        FavoriteEntry duplicate = favoriteA("fav-existing", "Existing");
        FavoriteEntry fresh = FavoriteFixtures.entry("fav-new", "Fresh wire",
                FavoriteFixtures.recipeWire(), FavoriteSelectionMode.MANUAL);
        byte[] data = export(duplicate, fresh);
        FavoriteImportPlan result = plan(existing, data, FavoriteImportOptions.NONE,
                FavoriteFixtures.catalog(FavoriteFixtures.recipeA(),
                        FavoriteFixtures.recipeWire()));
        assertEquals(1, result.report().accepted());
        assertEquals(1, result.report().skipped());
        assertEquals(0, result.report().rebound());
        assertEquals(0, result.report().needsRepair());
        assertEquals(0, result.report().rejected());
        assertEquals(result.report().total(), result.report().accepted()
                + result.report().skipped() + result.report().needsRepair()
                + result.report().rejected());
        assertEquals(FavoriteMatchStatus.EXACT, result.report().items().get(0).matchStatus());
        assertEquals(FavoriteMatchStatus.NEW, result.report().items().get(1).matchStatus());
        assertEquals(2, result.after().size());
        assertEquals(6L, result.after().revision());
        assertEquals(5L, existing.revision());
        assertEquals("Fresh wire", result.after().findById("fav-new").orElseThrow().name());
        assertNotNull(result.after().findById("fav-existing"));
        assertTrue(result.after().findById("fav-new").orElseThrow().ownerScope().equals("global"));
    }
}
