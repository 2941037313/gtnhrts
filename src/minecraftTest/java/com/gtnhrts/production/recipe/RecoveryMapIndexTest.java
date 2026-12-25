package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecoveryMapIndexTest {
    @Test
    void indexingAndReachabilitySkipInstalledRecoveryMapsButKeepProduction() {
        for (String id : List.of("ic.recipe.recycler", "gtnr.recipe.disassembler", "otht.recipe.RCY")) {
            assertTrue(GtRecipeReader.skipsMap(id), id);
        }
        for (String id : List.of("gt.recipe.assembler", "gt.recipe.unpackager", "gt.recipe.macerator",
                "gtnr.recipe.modern_mixer")) {
            assertFalse(GtRecipeReader.skipsMap(id), id);
        }
    }
}
