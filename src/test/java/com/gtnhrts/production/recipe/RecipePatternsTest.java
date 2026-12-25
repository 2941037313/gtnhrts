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
        for (String bad : List.of("{", "null", "{\"version\":100}", "{\"version\":2,\"local\":null}")) {
            Files.writeString(file, bad);
            var queue = open();
            assertFalse(queue.replaceNeiFavorites(Map.of(KEY, NEI)));
            assertFalse(queue.savePattern(GEAR, LOCAL));
            assertEquals(bad, Files.readString(file));
        }
    }
}
