package com.gtnhrts.production.recipe;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RecipePatternsTest {
    private static final ItemKey GEAR = ItemKey.of("test:gear", 3);
    private static final ItemKey PLATE = ItemKey.of("test:plate");
    private static final String KEY = GEAR.canonicalKey();
    private static final String LOCAL = choice("press", GEAR);
    private static final String OLD = choice("bend", GEAR);
    private static final String NEI = choice("cast", GEAR);

    @TempDir Path dir;

    private static String choice(String id, ItemKey output) {
        return PinnedRecipeSpec.encodeIndexedChoice(new RecipeStep(id, RecipeStep.Kind.GT_MACHINE,
                id, 1, -1, 10, List.of(), List.of(), false, output, 1, List.of()));
    }

    private ProductionQueue open() {
        ProductionQueue queue = new ProductionQueue();
        queue.useSuccessfulRecipeWorld(dir.resolve("world.json").toFile());
        return queue;
    }

    @Test void reloadKeepsCurrentPatternsWhenTheFileIsUnreadableAndRecoversAfterRepair() throws Exception {
        var queue = open();
        assertTrue(queue.saveEditedPattern(GEAR, LOCAL, null));
        Path file = queue.patternsFile().toPath();
        String original = Files.readString(file);
        var other = open();
        assertTrue(other.saveEditedPattern(GEAR, OLD, null));
        assertEquals(OLD, queue.reloadPatterns(false).get("+" + KEY));
        assertEquals(OLD, queue.patternFor(GEAR));
        Files.writeString(file, "{broken");
        assertThrows(IllegalStateException.class, () -> queue.reloadPatterns(false));
        assertEquals(OLD, queue.patternFor(GEAR));
        assertFalse(queue.saveEditedPattern(GEAR, NEI, null));
        assertEquals("{broken", Files.readString(file));
        Files.writeString(file, original);
        assertEquals(LOCAL, queue.reloadPatterns(false).get("+" + KEY));
        assertEquals(LOCAL, queue.patternFor(GEAR));
        assertTrue(queue.reloadPatterns(false).isEmpty());
    }

    @Test void movingOnePatternPreservesOtherMethodsAndTheOriginalPauseState() {
        var queue = open();
        var plate = choice("press", PLATE);
        var alternate = choice("bend", PLATE);
        assertTrue(queue.saveEditedPattern(GEAR, OLD, null));
        assertTrue(queue.saveEditedPattern(GEAR, LOCAL, null));
        assertTrue(queue.saveEditedPattern(PLATE, alternate, null));
        var selected = queue.patternChoices().stream().filter(p -> LOCAL.equals(p.pin())).findFirst().orElseThrow();
        assertTrue(queue.setPatternPaused(selected, true));
        var paused = queue.patternChoices().stream().filter(ProductionQueue.Pattern::paused).findFirst().orElseThrow();
        assertTrue(queue.saveEditedPattern(PLATE, plate, paused));
        assertFalse(queue.saveEditedPattern(PLATE, alternate, paused));
        var reloaded = open();
        assertEquals(OLD, reloaded.patternFor(GEAR));
        assertNull(reloaded.patternFor(PLATE));
        assertEquals(3, reloaded.patternChoices().size());
        assertTrue(reloaded.patternChoices().stream().anyMatch(p -> p.pin().equals(plate) && p.paused()));
        assertTrue(reloaded.patternChoices().stream().anyMatch(p -> p.pin().equals(alternate) && !p.paused()));
    }

    @Test void gridEditsOnlyTheChosenPatternAndPromotesTheMostRecentSave() {
        var queue = open();
        assertTrue(queue.saveEditedPattern(GEAR, LOCAL, null));
        assertTrue(queue.saveEditedPattern(GEAR, OLD, null));
        assertTrue(queue.saveEditedPattern(GEAR, NEI, null));
        assertTrue(queue.saveEditedPattern(GEAR, NEI, null));
        assertEquals(List.of(NEI, OLD, LOCAL), queue.patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
        assertEquals(Map.of(KEY, NEI), queue.patterns());
        var old = queue.patternChoices().get(1);
        var modified = choice("hammer", GEAR);
        assertTrue(queue.saveEditedPattern(GEAR, modified, old));
        assertFalse(queue.saveEditedPattern(GEAR, OLD, old), "A stale edit must not resurrect the replaced pattern");
        var reloaded = open();
        assertEquals(List.of(modified, NEI, LOCAL), reloaded.patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
        assertEquals(1, reloaded.patternChoices().stream().filter(ProductionQueue.Pattern::preferred).count());
        assertEquals(modified, reloaded.patternFor(GEAR));
        assertTrue(reloaded.removePattern(KEY, NEI));
        assertFalse(reloaded.removePattern(KEY, OLD));
        assertEquals(modified, reloaded.patternFor(GEAR));
        assertTrue(reloaded.removePattern(KEY, modified));
        assertEquals(LOCAL, open().patternFor(GEAR));
    }

    @Test void movingAFavoriteToAnAlreadySavedProductStillRemovesTheOldGridEntryOnReload() {
        var queue = open();
        var plate = choice("press", PLATE);
        assertTrue(queue.saveEditedPattern(PLATE, plate, null));
        assertTrue(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
        var old = queue.patternChoices().stream().filter(ProductionQueue.Pattern::fromNei).findFirst().orElseThrow();
        assertTrue(queue.saveEditedPattern(PLATE, plate, old));
        var reloaded = open();
        assertTrue(reloaded.replaceNeiFavorites(Map.of(KEY, NEI)));
        assertEquals(1, reloaded.patternChoices().size());
        assertEquals(plate, reloaded.patternFor(PLATE));
        assertNull(reloaded.patternFor(GEAR));
        assertTrue(reloaded.replaceNeiFavorites(Map.of()));
        assertTrue(reloaded.replaceNeiFavorites(Map.of(KEY, NEI)));
        assertEquals(NEI, reloaded.patternFor(GEAR));
    }

    @Test void savingAFavoriteMakesALocalCopyWithoutDroppingOtherMethods() {
        var queue = open();
        assertTrue(queue.saveEditedPattern(GEAR, LOCAL, null));
        assertTrue(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
        var favorite = queue.patternChoices().get(1);
        assertTrue(favorite.fromNei());
        assertTrue(queue.saveEditedPattern(GEAR, NEI, favorite));
        assertFalse(queue.saveEditedPattern(GEAR, OLD, favorite));
        assertEquals(2, queue.patternChoices().size());
        assertTrue(queue.replaceNeiFavorites(Map.of()));
        var reloaded = open();
        assertEquals(List.of(NEI, LOCAL), reloaded.patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
        assertTrue(reloaded.replaceNeiFavorites(Map.of(KEY, LOCAL)));
        assertEquals(2, reloaded.patternChoices().size());
        assertTrue(reloaded.removePattern(KEY, LOCAL));
        assertEquals(1, open().patternChoices().size(), "Removing a saved copy must keep its duplicate favorite hidden");
    }

    @Test void upgradingV2KeepsLocalAlternativeAndFavoriteInOneAtomicFile() throws Exception {
        var file = dir.resolve("world.json.patterns.json");
        var v2 = new Gson().toJson(Map.of("version", 2, "local", Map.of(KEY, LOCAL),
                "alternatives", Map.of(KEY, OLD), "nei", Map.of(KEY, NEI)));
        Files.writeString(file, v2);
        var queue = open();
        assertEquals(v2, Files.readString(file));
        assertEquals(List.of(LOCAL, OLD, NEI), queue.patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
        var newest = choice("hammer", GEAR);
        assertTrue(queue.saveEditedPattern(GEAR, newest, null));
        assertEquals(List.of(newest, LOCAL, OLD, NEI), open().patternChoices().stream().map(ProductionQueue.Pattern::pin).toList());
    }

    @Test void migratesOncePreservingDistinctChoicesAndLeavingOriginalFavoritesIntact() throws Exception {
        String plate = choice("hammer", PLATE);
        String backup = new Gson().toJson(Map.of(KEY, OLD, PLATE.canonicalKey(), plate));
        Path pins = dir.resolve("world.json.pins.json");
        Files.writeString(pins, backup);
        Files.writeString(dir.resolve("world.json.patterns.json"), new Gson().toJson(Map.of(KEY, LOCAL)));
        var queue = open();
        assertEquals(LOCAL, queue.patternFor(GEAR));
        assertEquals(plate, queue.patternFor(PLATE));
        assertEquals(3, queue.patternChoices().size());
        assertTrue(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
        assertEquals(List.of(LOCAL, OLD, NEI), queue.patternChoices().stream()
                .filter(p -> p.key().equals(KEY)).map(ProductionQueue.Pattern::pin).toList());
        assertEquals(1, queue.patternChoices().stream().filter(p -> p.key().equals(KEY) && p.preferred()).count());
        assertTrue(queue.savePattern(GEAR, OLD));
        assertEquals(OLD, queue.patternFor(GEAR));
        assertTrue(queue.removePattern(KEY, OLD));
        assertEquals(LOCAL, queue.patternFor(GEAR));
        assertTrue(queue.removePattern(KEY, LOCAL));
        assertTrue(queue.removePattern(PLATE.canonicalKey(), plate));
        assertEquals(Map.of(KEY, NEI), open().patterns());
        assertEquals(backup, Files.readString(pins));
    }

    @Test void matchesAreDeduplicatedAndManualSavesSurviveUnfavoriting() throws Exception {
        Files.writeString(dir.resolve("world.json.pins.json"), new Gson().toJson(Map.of(KEY, LOCAL)));
        Files.writeString(dir.resolve("world.json.patterns.json"), new Gson().toJson(Map.of(KEY, LOCAL)));
        var queue = open();
        assertTrue(queue.replaceNeiFavorites(Map.of(KEY, LOCAL)));
        assertEquals(1, queue.patternChoices().size());
        assertFalse(queue.patternChoices().get(0).fromNei());
        queue.replaceNeiFavorites(Map.of());
        assertEquals(LOCAL, queue.patternFor(GEAR));
        assertTrue(queue.removePattern(KEY, LOCAL));
        queue.replaceNeiFavorites(Map.of(KEY, NEI));
        assertTrue(queue.patternChoices().get(0).fromNei());
        assertTrue(queue.savePattern(GEAR, NEI));
        assertFalse(queue.patternChoices().get(0).fromNei());
        queue.replaceNeiFavorites(Map.of());
        assertEquals(NEI, open().patternFor(GEAR));
    }

    @Test void dismissingAGeneratedPatternDoesNotRegenerateItUntilTheHeartChanges() {
        var queue = open();
        queue.replaceNeiFavorites(Map.of(KEY, NEI));
        long revision = queue.manualPinsRevision();
        assertTrue(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
        assertEquals(revision, queue.manualPinsRevision());
        assertFalse(queue.removePattern(KEY, LOCAL));
        assertTrue(queue.removePattern(KEY, NEI));
        var next = open();
        next.replaceNeiFavorites(Map.of(KEY, NEI));
        assertTrue(next.patternChoices().isEmpty());
        next.replaceNeiFavorites(Map.of(KEY, OLD));
        assertEquals(OLD, next.patternFor(GEAR));
        next.replaceNeiFavorites(Map.of());
        assertNull(next.patternFor(GEAR));
        next.replaceNeiFavorites(Map.of(KEY, NEI));
        assertEquals(NEI, next.patternFor(GEAR));
        next.useSuccessfulRecipeWorld(dir.resolve("another.json").toFile());
        assertTrue(next.patternChoices().isEmpty());
    }

    @Test void unresolvableCardsCannotBlockPlanningOrOverwriteLocalChoices() {
        var queue = open();
        assertTrue(queue.savePattern(GEAR, LOCAL));
        queue.replaceNeiFavorites(Map.of(KEY, NEI, PLATE.canonicalKey(), "nei:unavailable_favorite"));
        assertEquals(Map.of(KEY, LOCAL), queue.patterns());
        assertEquals(2, queue.patternChoices().size());
        queue.replaceNeiFavorites(Map.of());
        assertEquals(Map.of(KEY, LOCAL), queue.patterns());
        assertEquals(1, queue.patternChoices().size());
    }

    @Test void brokenFavoritesDoNotHideAlreadySavedLocalPatternsOrPreventMigrationAfterRepair() throws Exception {
        var file = dir.resolve("world.json.patterns.json");
        String local = new Gson().toJson(Map.of(KEY, LOCAL));
        Files.writeString(file, local);
        var old = dir.resolve("world.json.pins.json");
        Files.writeString(old, "{");
        var queue = open();
        assertEquals(LOCAL, queue.patternFor(GEAR));
        assertFalse(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
        assertEquals(local, Files.readString(file));
        assertEquals("{", Files.readString(old));
        Files.writeString(old, new Gson().toJson(Map.of(KEY, OLD)));
        assertEquals(List.of(LOCAL, OLD), open().patternChoices().stream()
                .map(ProductionQueue.Pattern::pin).toList());
    }

    @Test void migrationAndAutoSyncDoNotOverwriteUnreadableOrFutureFiles() throws Exception {
        var file = dir.resolve("world.json.patterns.json");
        Files.writeString(dir.resolve("world.json.pins.json"), new Gson().toJson(Map.of(KEY, LOCAL)));
        for (String bad : List.of("{", "null", "{\"version\":100}", "{\"version\":2,\"local\":null}",
                "{\"version\":2,\"alternatives\":null}", "{\"version\":3,\"alternatives\":{\"key\":[null]}}")) {
            Files.writeString(file, bad);
            var queue = open();
            assertFalse(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
            assertFalse(queue.savePattern(GEAR, LOCAL));
            assertFalse(queue.saveEditedPattern(GEAR, LOCAL, null));
            assertEquals(bad, Files.readString(file));
        }
    }
}
