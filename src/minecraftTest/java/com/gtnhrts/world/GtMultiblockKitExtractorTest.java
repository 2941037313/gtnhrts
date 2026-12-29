package com.gtnhrts.world;

import com.gtnewhorizon.structurelib.structure.StructureDefinition;
import com.gtnewhorizon.structurelib.structure.StructureUtility;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GtMultiblockKitExtractorTest {
    @Test void realStructureLibSkipsControllerNavigationAndAir() {
        var shape = (StructureDefinition<?>) StructureDefinition.builder()
                .addShape("furnace", new String[][] {
                        {"bbb", "b~b", "bbb"}, {"CCC", "C-C", "CCC"},
                        {"CCC", "C-C", "CCC"}, {"ttt", "tmt", "ttt"}})
                .addElement('b', StructureUtility.notAir()).addElement('C', StructureUtility.notAir())
                .addElement('t', StructureUtility.notAir()).addElement('m', StructureUtility.notAir()).build();
        var counts = GtMultiblockKitExtractor.symbols(shape, "furnace");
        assertEquals(4, counts.size());
        assertEquals(16, counts.get('C').count());
        assertEquals(16, counts.get('b').count() + counts.get('t').count());
        assertEquals(1, counts.get('m').count());
    }

    @Test void casingBoundUsesLocalizedNameAndNotTheFirstNumberInTooltip() {
        String[] lines = {"§616 §f线圈", "§68-22 §f机壳", "§61-4 §f输入仓"};
        assertEquals(8, GtMultiblockKitExtractor.minimum(lines, "机壳"));
        assertEquals(-1, GtMultiblockKitExtractor.minimum(lines, "unknown"));
        assertEquals(0, GtMultiblockKitExtractor.minimum(new String[]{"§60-12 §fHeat Proof"}, "Heat Proof"));
        assertEquals(14, GtMultiblockKitExtractor.minimum(new String[]{"1+ Input", "14+ Bronze"}, "Bronze"));
        assertEquals(16, GtMultiblockKitExtractor.minimum(new String[]{"1+ Input", "16-21 Casing"}, "localized"));
        assertNull(GtMultiblockKitExtractor.find(ItemKey.of("test:ordinary")));
    }
}
