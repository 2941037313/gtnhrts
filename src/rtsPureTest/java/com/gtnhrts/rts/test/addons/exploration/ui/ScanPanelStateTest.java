package com.gtnhrts.rts.test.addons.exploration.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P026 API state oracle only; production ScanPanelView mapping is covered in r2Test. */
final class ScanPanelStateTest {
    @Test
    void completeApiResultRequiresFullBudgetAndNoSkippedOrUnloaded() {
        ScanScope box = ScanScope.of(0, 64, 0, 1, 64, 0);
        ScanResult done = new ScanResult("scope", 0, box, 10L, 4L, 2, 2, 2, 0, 0, false, true,
                List.of(), List.of());
        assertTrue(done.isCompleteCoverage());
        assertTrue(done.coversFully(box));
        ScanResult partial = new ScanResult("scope", 0, ScanScope.of(0, 64, 0, 3, 64, 0), 10L, 4L, 1, 1, 1, 0, 0,
                true, false, List.of(), List.of(ScanResult.DIAG_BUDGET_EXHAUSTED));
        assertFalse(partial.isCompleteCoverage());
        assertFalse(partial.coversFully(box));
        assertTrue(partial.budgetExhausted());
        assertEquals(1, partial.consideredBlocks());
    }
}
