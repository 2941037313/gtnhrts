package com.gtnhrts.rts.test.autocore.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodec;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import com.gtnhrts.rts.autocore.recipe.favorite.RecipeSelectionSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FavoriteModelTest {

    @Test
    void snapshotCanonicalizesAlternativesAndEntryChecksumIsStable() {
        Recipe raw = FavoriteFixtures.recipeA();
        RecipeSelectionSnapshot snapshot = RecipeSelectionSnapshot.of(raw);
        Ingredient first = snapshot.recipe().inputs().get(0);
        assertEquals(FavoriteFixtures.COPPER, first.anyOfItems().get(0),
                "canonical snapshot sorts alternative items by canonical key");
        assertEquals(FavoriteFixtures.TIN, first.anyOfItems().get(1));

        Recipe reordered = withFirstAlternatives(raw, List.of(FavoriteFixtures.COPPER,
                FavoriteFixtures.TIN));
        assertNotEquals(raw.inputs().get(0).anyOfItems(), reordered.inputs().get(0).anyOfItems());
        RecipeSelectionSnapshot other = RecipeSelectionSnapshot.of(reordered);
        assertEquals(snapshot, other);
        assertEquals(snapshot.featureKey(), other.featureKey());

        FavoriteEntry entry = FavoriteFixtures.entry("circuit-a", "Copper circuit", raw,
                FavoriteSelectionMode.PINNED);
        FavoriteEntry fromReordered = FavoriteFixtures.entry("circuit-a", "Copper circuit",
                reordered, FavoriteSelectionMode.PINNED);
        assertEquals(entry, fromReordered);
        assertTrue(entry.checksum().matches("sha256:[0-9a-f]{64}"));
        assertEquals(FavoriteFixtures.CIRCUIT, entry.targetKey());
        assertEquals(FavoriteSelectionMode.PINNED, entry.selectionMode());
        assertEquals(List.of("circuit", "early-game"), entry.tags());
    }

    @Test
    void tamperedOrInvalidEntryIsRejected() {
        FavoriteEntry valid = FavoriteFixtures.entry("circuit-a", "Copper circuit",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteException tampered = assertThrows(FavoriteException.class, () ->
                new FavoriteEntry(valid.id(), valid.name(), valid.targetKey(), valid.recipeId(),
                        valid.selection(), valid.selectionMode(), valid.tags(), valid.formatVersion(),
                        "sha256:" + "0".repeat(64), valid.ownerScope()));
        assertEquals("RTS-FAV-004", tampered.code());

        FavoriteException wrongTarget = assertThrows(FavoriteException.class, () ->
                FavoriteEntry.create("bad-target", "Wire from circuit", FavoriteFixtures.WIRE,
                        valid.selection(), valid.selectionMode(), valid.tags(), "global"));
        assertEquals("RTS-FAV-001", wrongTarget.code());

        FavoriteException wrongRecipeId = assertThrows(FavoriteException.class, () ->
                new FavoriteEntry("bad-id", "Bad recipe id", valid.targetKey(),
                        FavoriteFixtures.recipeBEquivalent().id(), valid.selection(),
                        valid.selectionMode(), valid.tags(), valid.formatVersion(), valid.checksum(),
                        valid.ownerScope()));
        assertEquals("RTS-FAV-001", wrongRecipeId.code());

        assertThrows(FavoriteException.class, () -> FavoriteEntry.create("Bad ID", "Name",
                valid.targetKey(), valid.selection(), valid.selectionMode(), valid.tags(), "global"));
        assertThrows(FavoriteException.class, () -> FavoriteEntry.create("good-id", "Bad\nname",
                valid.targetKey(), valid.selection(), valid.selectionMode(), valid.tags(), "global"));
        assertThrows(FavoriteException.class, () -> FavoriteEntry.create("good-id", "Good",
                valid.targetKey(), valid.selection(), valid.selectionMode(), List.of("Bad Tag"),
                "global"));
        assertThrows(FavoriteException.class, () -> new RecipeSelectionSnapshot(
                FavoriteFixtures.recipeA(), "../branch"));
    }

    @Test
    void listCanonicalizesOrdersAndKeepsUniqueness() {
        FavoriteEntry first = FavoriteFixtures.entry("beta", "Beta",
                FavoriteFixtures.recipeWire(), FavoriteSelectionMode.PREFERRED);
        FavoriteEntry second = FavoriteFixtures.entry("alpha", "Alpha",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.MANUAL);
        FavoriteList list = new FavoriteList(1, 0L, List.of(first, second));
        assertEquals(List.of("alpha", "beta"), list.entries().stream().map(FavoriteEntry::id).toList());
        assertEquals("global", list.ownerScope());

        FavoriteList changed = list.withEntries(List.of(second));
        assertEquals(1L, changed.revision());
        assertEquals(1, changed.size());
        assertSame(list, list.withEntries(List.of(first, second)), "no-op keeps identity/revision");
        assertThrows(FavoriteException.class, () -> new FavoriteList(1, 0L, List.of(first, first)));

        FavoriteEntry sameName = FavoriteFixtures.entry("gamma", "Beta",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        assertThrows(FavoriteException.class, () -> new FavoriteList(1, 0L, List.of(first, sameName)));
    }

    @Test
    void codecRoundTripIsStrictAndReportsTooNew() {
        FavoriteEntry entry = FavoriteFixtures.entry("circuit-a", "Copper circuit",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry fluid = FavoriteFixtures.entry("steam-a", "Steam favorite",
                FavoriteFixtures.recipeFluid(), FavoriteSelectionMode.PREFERRED);
        FavoriteList list = new FavoriteList(1, 4L, List.of(entry, fluid));
        FavoriteCodec codec = new FavoriteCodec();
        EncodeContext encodeContext = new EncodeContext("recipe-favorite", "global");
        DecodeContext decodeContext = new DecodeContext("recipe-favorite", "global");
        Json.Obj payload = (Json.Obj) codec.encode(encodeContext, list);
        FavoriteList decoded = codec.decode(decodeContext, payload);
        assertEquals(list, decoded);
        assertEquals(4L, decoded.revision());
        assertEquals(FavoriteFixtures.recipeFluid(), decoded.findById("steam-a").orElseThrow()
                .selection().recipe());

        Map<String, Json> extraFields = new LinkedHashMap<>(payload.fields());
        extraFields.put("unexpected", new Json.Bool(true));
        Json.Obj extra = new Json.Obj(extraFields);
        assertThrows(DataCodecException.class, () -> codec.decode(decodeContext, extra));

        Map<String, Json> futureFields = new LinkedHashMap<>();
        futureFields.put("formatVersion", new Json.Num(java.math.BigDecimal.valueOf(2)));
        futureFields.put("revision", new Json.Num(java.math.BigDecimal.ZERO));
        futureFields.put("entries", new Json.Arr(List.of()));
        DataStoreException tooNew = assertThrows(DataStoreException.class, () ->
                codec.decode(decodeContext, new Json.Obj(futureFields)));
        assertEquals("RTS-DATA-002", tooNew.code());

        assertThrows(DataCodecException.class, () -> codec.encode(
                new EncodeContext("recipe-favorite", "global"),
                new FavoriteList(1, 1L, List.of(entry.withOwnerScope("other")))));
        assertEquals(FavoriteLimits.DEFAULT, new FavoriteLimits(1024, 64, 64, 32, 16, 1_048_576));
    }

    private static Recipe withFirstAlternatives(Recipe recipe, List<com.gtnhrts.rts.api.resource.ItemKey> items) {
        List<Ingredient> inputs = new ArrayList<>(recipe.inputs());
        Ingredient first = inputs.get(0);
        inputs.set(0, new Ingredient(items, first.anyOfFluids(), first.count(), first.use(),
                first.consumeChanceBp(), first.batchQuantum(), first.toolUsesPerBatch()));
        return new Recipe(recipe.id(), recipe.sourceId(), recipe.kind(), recipe.machineGroup(), inputs,
                recipe.outputs(), recipe.conditions(), recipe.fuel(), recipe.durationTicks(),
                recipe.flags());
    }
}
