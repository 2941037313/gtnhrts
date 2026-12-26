package com.gtnhrts.ui.screen;

import com.gtnhrts.features.thaumcraft.Tc4AspectMaterials.Material;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AspectMaterialsPageTest {
    private static Material dust(String id, int meta, String name, int count, boolean selected) {
        ItemKey key = new ItemKey(id, meta, name, Set.of("dustTin"));
        return new Material(key, count, 2, Map.of("metallum", 2), selected, true);
    }

    @Test
    void missingSelectedDustCanFindItsUnifiedReplacementWithoutEnablingIt() {
        var ic2 = dust("IC2:itemDust", 7, "锡粉", 0, true);
        var gt = dust("gregtech:gt.metaitem.01", 2057, "Tin Dust", 13, false);
        var iron = new Material(new ItemKey("minecraft:iron_ingot", 0, "铁锭", Set.of("ingotIron")),
                9, 4, Map.of("metallum", 4), false, true);
        var all = List.of(iron, gt, ic2);
        var found = AspectMaterialsPage.filterSources(all, " 锡粉 ", false);
        assertEquals(List.of(gt, ic2), found.rows());
        assertEquals(Set.of("Tin Dust", "锡粉"), found.showOrigin());
        assertFalse(found.rows().get(0).selected());
        assertEquals(List.of(ic2), AspectMaterialsPage.filterSources(all, "锡粉", true).rows());
        assertEquals(List.of(gt), AspectMaterialsPage.filterSources(all, "GregTECH", false).rows());
        assertEquals(List.of(gt, ic2), AspectMaterialsPage.filterSources(all, "DUSTtin", false).rows());
        assertEquals(List.of(ic2), AspectMaterialsPage.filterSources(all, "锡", false).rows());
    }

    @Test
    void duplicateNamesRemainDistinguishableWhenOnlySelectedSourcesAreVisible() {
        var ic2 = dust("IC2:itemDust", 7, "Tin Dust", 10, true);
        var gt = dust("gregtech:gt.metaitem.01", 2057, "Tin Dust", 17, false);
        var shown = AspectMaterialsPage.filterSources(List.of(gt, ic2), "", true);
        assertEquals(List.of(ic2), shown.rows());
        assertEquals(Set.of("Tin Dust"), shown.showOrigin());
    }

    @Test
    void aStockedSelectionDoesNotExpandAnOrdinaryNameSearch() {
        var ic2 = dust("IC2:itemDust", 7, "锡粉", 1, true);
        var gt = dust("gregtech:gt.metaitem.01", 2057, "Tin Dust", 13, false);
        var shown = AspectMaterialsPage.filterSources(List.of(gt, ic2), "锡粉", false);
        assertEquals(List.of(ic2), shown.rows());
        assertTrue(shown.showOrigin().isEmpty());
    }
}
