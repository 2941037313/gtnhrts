package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleRecipeInfo;
import com.gtnhrts.features.thaumcraft.AspectInventoryIndex.Source;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.AspectInfo;
import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.Material;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class Tc4AspectMaterialsTest {
    private static final ItemKey MIXED = ItemKey.of("sample:item", 0, "大地与生命");
    private static final ItemKey SEED = ItemKey.of("sample:item", 1, "种子");
    private static final UUID A = new UUID(123, 456);
    private static final UUID B = new UUID(123, 789);

    @Test
    void selectionsArePerAspectPerWorldAndPerPlayerAndSurviveRestart(@TempDir Path root) throws IOException {
        String world = "sp:我的存档一";
        AspectSelectionStore first = new AspectSelectionStore(root, world, A);
        assertTrue(first.selections().isEmpty());
        assertTrue(first.set("terra", MIXED, true));
        assertTrue(first.set("terra", SEED, true));
        assertTrue(first.set("victus", SEED, true));
        assertFalse(first.contains("victus", MIXED));
        assertFalse(first.set("terra", ItemKey.of(MIXED.registryId, ItemKey.WILDCARD_META), true));
        assertTrue(new AspectSelectionStore(root, world, B).selections().isEmpty());
        assertTrue(new AspectSelectionStore(root, "sp:我的存档二", A).selections().isEmpty());
        assertTrue(new AspectSelectionStore(root, "mp:我的存档一", A).selections().isEmpty());
        AspectSelectionStore again = new AspectSelectionStore(root, world, A);
        assertEquals(Map.of("terra", Set.of(MIXED, SEED), "victus", Set.of(SEED)), again.selections());
        assertEquals("种子", again.selections().get("victus").iterator().next().displayName);
        assertTrue(again.set("terra", SEED, false));
        assertTrue(again.set("terra", MIXED, false));
        assertEquals(Map.of("victus", Set.of(SEED)), new AspectSelectionStore(root, world, A).selections());
    }

    @Test
    void invalidMetadataIsNeverCoercedIntoAnAuthorizationForMetaZero(@TempDir Path root) throws IOException {
        var store = new AspectSelectionStore(root, "mp:example.net", A);
        assertTrue(store.set("terra", SEED, true));
        try (var files = Files.list(root)) {
            Files.writeString(files.findFirst().orElseThrow(), "terra|sample\\:item@bad=invalid\n");
        }
        assertTrue(new AspectSelectionStore(root, "mp:example.net", A).selections().isEmpty());
        Path bad = Files.createFile(root.resolve("not-a-directory"));
        assertThrows(IOException.class, () -> new AspectSelectionStore(bad, "mp:example.net", A)
                .set("terra", MIXED, true));
    }

    @Test
    void eachAspectSortsIndependentlyAndStaleSelectionsRemainRemovable() {
        var index = new AspectInventoryIndex();
        var selected = Map.of("terra", Set.of(MIXED), "removed", Set.of(SEED));
        var scans = new AtomicInteger();
        Function<ItemKey, Source> scanner = key -> {
            scans.incrementAndGet();
            return new Source(key, key.equals(MIXED) ? Map.of("terra", 10, "victus", 1)
                    : Map.of("terra", 3, "victus", 5), true);
        };
        assertTrue(index.replace(Map.of(MIXED, 2, SEED, 12, ItemKey.fluid("water"), 8000), selected));
        index.advance(scanner, 1, Long.MAX_VALUE);
        assertEquals(2, index.total());
        assertEquals(1, index.scanned());
        assertTrue(index.loading());
        index.advance(scanner, 1, Long.MAX_VALUE);
        assertFalse(index.loading());
        var rows = index.rows();
        assertEquals(List.of(MIXED, SEED), rows.get("terra").stream().map(Material::key).toList());
        assertEquals(List.of(SEED, MIXED), rows.get("victus").stream().map(Material::key).toList());
        Material lead = rows.get("terra").get(0);
        assertEquals(10, lead.amount());
        assertEquals(2, lead.stock());
        assertEquals(1, lead.aspects().get("victus"));
        assertTrue(lead.selected());
        assertFalse(rows.get("victus").get(1).selected());
        assertTrue(rows.get("removed").get(0).selected());
        assertFalse(rows.get("removed").get(0).eligible());
        assertTrue(index.replace(Map.of(SEED, 17), selected));
        index.advance(scanner, 8, Long.MAX_VALUE);
        assertEquals(2, scans.get(), "count-only updates must not re-query TC4");
        assertEquals(0, index.rows().get("terra").get(0).stock());
        assertEquals(17, index.rows().get("terra").get(1).stock());
        assertEquals(1, index.rows().get("victus").size(), "only checked rows remain when out of stock");
        assertEquals(2, lead.stock(), "a published snapshot is immutable");
        assertTrue(index.replace(Map.of(SEED, 17), Map.of()));
        assertEquals(List.of(SEED), index.rows().get("terra").stream().map(Material::key).toList());
        assertFalse(index.rows().containsKey("removed"));
        assertFalse(index.replace(Map.of(SEED, 17), Map.of()));
    }

    @Test
    void changingAuthorizationOrStockMidScanReplacesThePendingRowWithoutDuplicates() {
        var index = new AspectInventoryIndex();
        var stored = ItemKey.of(MIXED.registryId, MIXED.meta, "older name");
        index.replace(Map.of(MIXED, 10, SEED, 2), Map.of());
        assertTrue(index.replace(Map.of(MIXED, 10, SEED, 2), Map.of("terra", Set.of(stored)), Map.of(MIXED, 2)));
        assertEquals(1, index.rows().get("terra").size());
        index.advance(key -> new Source(MIXED, Map.of("terra", 4), true), 1, Long.MAX_VALUE);
        var first = index.rows().get("terra");
        assertEquals(1, first.size());
        assertEquals(8, first.get(0).stock());
        assertEquals(4, first.get(0).amount());
        assertTrue(index.replace(Map.of(MIXED, 10), Map.of(), Map.of(MIXED, 4)));
        assertFalse(index.loading());
        var after = index.rows().get("terra");
        assertEquals(1, after.size());
        assertEquals(6, after.get(0).stock());
        assertFalse(after.get(0).selected());
        assertTrue(first.get(0).selected());
        index.replace(Map.of(MIXED, 5), Map.of(), Map.of(MIXED, 5));
        assertTrue(index.rows().isEmpty());
    }

    @Test
    void plansOnlyCheckedStockAndAccountsForReservationsAndTheActualFurnaceLimits() {
        ItemKey unselected = ItemKey.of("test:rare");
        var stock = Map.of(MIXED, 3, SEED, 2, unselected, 100);
        var checked = Map.of("terra", Set.of(MIXED, SEED));
        var need = Map.of("terra", 6);
        var samples = new HashMap<>(Map.of(MIXED, Map.of("terra", 6, "ignis", 45), SEED, Map.of("terra", 3)));
        Function<ItemKey, Source> scanner = key -> {
            assertNotEquals(unselected, key);
            return new Source(key, samples.get(key), true);
        };
        assertEquals(List.of(SEED, SEED), Tc4AspectMaterials.choose(need, stock, checked,
                List.of(), null, Map.of(), null, scanner));
        assertTrue(Tc4AspectMaterials.choose(need, stock, checked, List.of(), null, Map.of(SEED, 1), null, scanner).isEmpty());
        samples.put(MIXED, Map.of("terra", 6, "ignis", 44));
        assertEquals(List.of(MIXED), Tc4AspectMaterials.choose(need, stock, checked,
                List.of(), null, Map.of(), null, scanner));
        assertEquals(List.of(SEED, SEED), Tc4AspectMaterials.choose(need, stock, checked,
                List.of(), null, Map.of(), y -> !y.containsKey("ignis"), scanner));
        assertEquals(List.of(SEED, SEED), Tc4AspectMaterials.choose(need, stock, checked,
                List.of(MIXED), null, Map.of(), null, scanner));
        assertTrue(Tc4AspectMaterials.choose(need, stock, checked, List.of(), null, Map.of(), null,
                key -> new Source(unselected, need, true)).isEmpty());
        assertTrue(Tc4AspectMaterials.choose(need, stock, checked, List.of(), null, Map.of(), null,
                key -> new Source(key, need, false)).isEmpty());
    }

    @Test
    void duplicationStillProtectsMetalAndCatalystAfterReloadingBareKeys() {
        ItemKey iron = new ItemKey("test:metal", 9, "铁锭", Set.of("ingotIron"));
        ItemKey catalyst = new ItemKey("test:catalyst", 1, "铁粒", Set.of("nuggetIron"));
        ItemKey equivalent = new ItemKey("test:other", 1, "铁粒", Set.of("nuggetIron"));
        ItemKey bare = ItemKey.fromCanonicalKey(iron.canonicalKey());
        var need = Map.of("metallum", 2);
        var recipe = new CrucibleRecipeInfo("trans", "TRANSIRON", List.of(catalyst), catalyst, 3, need, true);
        assertTrue(Tc4AspectMaterials.choose(need, Map.of(bare, 3, equivalent, 10),
                Map.of("metallum", Set.of(bare, equivalent)), List.of(catalyst), recipe, Map.of(), null,
                key -> new Source(key.equals(bare) ? iron : equivalent, need, true)).isEmpty());
    }

    public static class FakeAspect {
        public static final Map<String, Object> aspects = new LinkedHashMap<>();
        private final String tag;
        FakeAspect(String tag) { this.tag = tag; }
        public String getTag() { return tag; }
        public String getName() { return "Latin-" + tag; }
        public String getLocalizedDescription() { return "terra".equals(tag) ? "大地" : "tc.aspect." + tag; }
        public int getColor() { return 0x007F00; }
        public ResourceLocation getImage() { return new ResourceLocation("addon", tag); }
    }

    @Test
    void registryIncludesAddonsAndUsesLocalizedLabelsAndActualIcons() throws ReflectiveOperationException {
        FakeAspect.aspects.put("terra", new FakeAspect("terra"));
        FakeAspect.aspects.put("broken", new Object());
        FakeAspect.aspects.put("extra", new FakeAspect("extra"));
        var rows = Tc4AspectMaterials.readRegistry(FakeAspect.class);
        assertEquals(List.of("terra", "extra"), rows.stream().map(AspectInfo::tag).toList());
        assertEquals("大地", rows.get(0).name());
        assertEquals("Latin-extra", rows.get(1).name());
        assertEquals(0x007F00, rows.get(0).color());
        assertEquals(new ResourceLocation("addon", "extra"), rows.get(1).icon());
        assertTrue(Tc4AspectMaterials.get().snapshot(null).aspects().isEmpty());
        assertFalse(Tc4AspectMaterials.get().isSelected(null, "terra", MIXED));
    }
}
