package com.gtnhrts.rts.test.autocore.recipe.favorite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteEntry;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteException;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExportPreview;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteExporter;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteLimits;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteList;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteSelectionMode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FavoriteExportTest {

    @Test
    void previewSanitizesOwnerScopeAndIsDeterministic() {
        String playerOwner = ScopeId.solo("Test World")
                .player(UUID.fromString("12345678-1234-5678-9abc-def012345678")).toString();
        FavoriteEntry circuit = FavoriteFixtures.entry("circuit-a", "Copper circuit",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED, playerOwner);
        FavoriteEntry steam = FavoriteFixtures.entry("steam-a", "Steam favorite",
                FavoriteFixtures.recipeFluid(), FavoriteSelectionMode.PREFERRED, playerOwner);
        FavoriteExportPreview preview = FavoriteExporter.preview(List.of(circuit, steam));
        assertEquals(2, preview.entryCount());
        for (FavoriteEntry exported : preview.entries()) {
            assertEquals("export", exported.ownerScope());
        }
        String json = preview.json();
        assertTrue(json.contains("\"formatVersion\":1"));
        assertTrue(json.contains("\"generator\":\"gtnhrts-rts2/favorites\""));
        assertTrue(json.contains("\"checksum\":\"sha256:"));
        assertTrue(json.contains("\"recipeId\":\"gt:assembler/circuit_a\""));
        assertTrue(json.contains("\"tag\"") == false);
        assertTrue(json.contains("\"tags\":[\"circuit\",\"early-game\"]"));
        assertFalse(json.contains(playerOwner));
        assertFalse(json.contains("12345678-1234-5678-9abc-def012345678"));
        assertFalse(json.contains("players/"));
        assertFalse(json.contains("machinePos"));
        assertFalse(json.contains("serverAddress"));
        assertTrue(preview.checksum().matches("sha256:[0-9a-f]{64}"));
        assertEquals(preview.byteLength(), preview.bytes().length);

        FavoriteExportPreview again = FavoriteExporter.preview(List.of(circuit, steam));
        assertEquals(preview.checksum(), again.checksum());
        assertEquals(preview.json(), again.json());
        byte[] bytes = preview.bytes();
        bytes[0] = 'x';
        assertEquals('{', preview.bytes()[0], "preview bytes are defensively copied");
    }

    @Test
    void multiSelectionIsExplicitOrderedAndBounded() {
        FavoriteEntry circuit = FavoriteFixtures.entry("circuit-a", "Copper circuit",
                FavoriteFixtures.recipeA(), FavoriteSelectionMode.PINNED);
        FavoriteEntry wire = FavoriteFixtures.entry("wire-a", "Copper wire",
                FavoriteFixtures.recipeWire(), FavoriteSelectionMode.MANUAL);
        FavoriteList list = new FavoriteList(1, 1L, List.of(circuit, wire));
        List<FavoriteEntry> selected = FavoriteExporter.select(list, List.of("wire-a", "circuit-a"));
        assertEquals(List.of("wire-a", "circuit-a"), selected.stream().map(FavoriteEntry::id).toList());
        FavoriteException missing = assertThrows(FavoriteException.class, () ->
                FavoriteExporter.select(list, List.of("missing")));
        assertEquals("RTS-FAV-009", missing.code());
        assertThrows(FavoriteException.class, () ->
                FavoriteExporter.select(list, List.of("wire-a", "wire-a")));
        assertThrows(FavoriteException.class, () -> FavoriteExporter.preview(List.of()));

        FavoriteException tooMany = assertThrows(FavoriteException.class, () ->
                FavoriteExporter.preview(List.of(circuit, wire),
                        new FavoriteLimits(1, 64, 64, 32, 16, 1_048_576)));
        assertEquals("RTS-FAV-005", tooMany.code());
    }

    @Test
    void exportedSizeCapRejectsInsteadOfTruncating() {
        Recipe base = FavoriteFixtures.recipeA();
        ItemKey hugeController = ItemKey.of("controller", 0, "x".repeat(6000));
        RecipeConditions conditions = base.conditions();
        Recipe huge = new Recipe(base.id(), base.sourceId(), base.kind(), base.machineGroup(),
                base.inputs(), base.outputs(), new RecipeConditions(conditions.minTier(),
                        conditions.requiredHeatK(), conditions.cleanroom(), conditions.requiredCircuit(),
                        List.of(hugeController), conditions.allowedMachineIds(),
                        conditions.requireFormedStructure(), conditions.requireMaintenance()),
                base.fuel(), base.durationTicks(), base.flags());
        FavoriteEntry entry = FavoriteFixtures.entry("huge-a", "Huge controller",
                huge, FavoriteSelectionMode.PREFERRED);
        FavoriteLimits small = new FavoriteLimits(64, 64, 64, 32, 16, 4096);
        FavoriteException limit = assertThrows(FavoriteException.class, () ->
                FavoriteExporter.preview(List.of(entry), small));
        assertEquals("RTS-FAV-005", limit.code());

        FavoriteExportPreview normal = FavoriteExporter.preview(List.of(entry));
        assertTrue(normal.byteLength() > 4096);
        assertTrue(normal.checksum().matches("sha256:[0-9a-f]{64}"));
    }
}
