package com.gtnhrts.production.execution.gui;

import com.gtnhrts.production.execution.gui.FluidGuiHelper.DrainFit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DrainSupplySelectionTest {
    @Test
    void keepTheOnlyPartialCellForTheLastFraction() {
        var cell = new DrainFit(null, null, 1000, 2);
        var bucket = new DrainFit(null, null, 1000, 1);
        var universal = new DrainFit(null, null, 1000, 1);
        var last = new DrainFit(null, null, 200, 1);
        assertSame(cell, FluidGuiHelper.selectDrainFit(1200, false, false, null, null, universal, cell, bucket));
        assertSame(bucket, FluidGuiHelper.selectDrainFit(1200, false, true, null, null, universal, null, bucket));
        assertSame(last, FluidGuiHelper.selectDrainFit(200, false, false, null, null, last, null, null));
        assertNull(FluidGuiHelper.selectDrainFit(200, false, false, null, null, null, null, null));
    }

    @Test
    void useTheFixedCellWhenItFitsAnExactIngotVolume() {
        var fixed = new DrainFit(null, null, 144, 4);
        var partial = new DrainFit(null, null, 576, 1);
        assertSame(fixed, FluidGuiHelper.selectDrainFit(576, false, false, null, null, partial, fixed, null));
        assertSame(partial, FluidGuiHelper.selectDrainFit(580, false, false, null, null, partial, fixed, null));
    }

    @Test
    void doNotOverrideRefillsBulkCarriersOrOvenBucketPreference() {
        var refill = new DrainFit(null, null, 150, 1);
        var bulk = new DrainFit(null, null, 1200, 1);
        var universal = new DrainFit(null, null, 1000, 1);
        var bucket = new DrainFit(null, null, 1000, 1);
        assertSame(refill, FluidGuiHelper.selectDrainFit(1200, false, true, refill, bulk, universal, null, bucket));
        assertSame(bulk, FluidGuiHelper.selectDrainFit(1200, false, true, null, bulk, universal, null, bucket));
        assertSame(bucket, FluidGuiHelper.selectDrainFit(1000, true, false, null, null, universal, null, bucket));
        assertSame(universal, FluidGuiHelper.selectDrainFit(1000, false, false, null, null, universal, null, bucket));
    }
}
