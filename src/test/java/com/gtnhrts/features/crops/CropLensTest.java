package com.gtnhrts.features.crops;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CropLensTest {
    @Test void waitsForUpdateAndBacksOffPerPlot() {
        CropLens lens = new CropLens();
        BlockPos3 a = new BlockPos3(1, 65, 1);
        assertTrue(lens.tryInspect(a, 0));
        assertFalse(lens.tryInspect(a, 100));
        assertTrue(lens.tryInspect(a, 600));
        assertFalse(lens.tryInspect(a, 1400));
        assertTrue(lens.tryInspect(a.offset(1, 0, 0), 1400));
        lens.clear(a);
        assertTrue(lens.tryInspect(a, 1500));
    }

    @Test void missingLensDoesNotSpamStorageOrChat() {
        CropLens lens = new CropLens();
        assertTrue(lens.canFetch(50));
        assertFalse(lens.canFetch(500));
        assertTrue(lens.canFetch(30100));
        assertTrue(lens.shouldWarn());
        assertFalse(lens.shouldWarn());
        lens.reset();
        assertTrue(lens.shouldWarn());
        assertTrue(lens.canFetch(30200));
    }
}
