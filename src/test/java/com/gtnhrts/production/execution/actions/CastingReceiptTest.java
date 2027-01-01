package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.production.execution.actions.CastingReceipt.Result.*;

class CastingReceiptTest {
    private final CastingReceipt receipt = new CastingReceipt();

    @Test void walkingToANewDropDoesNotSpendTheOnlyInventoryRefresh() {
        for (int i = 0; i < 50; ++i) assertEquals(WAIT, receipt.tick(10, 10, 1, false));
        assertEquals(REFRESH, receipt.tick(10, 10, 1, true));
        assertEquals(WAIT, receipt.tick(10, 10, 1, true));
        assertEquals(RECEIVED, receipt.tick(10, 11, 1, false));
        receipt.restart();
        assertEquals(WAIT, receipt.tick(11, 11, 1, true));
    }

    @Test void alreadyDeliveredNeedsNoRefresh() {
        assertEquals(RECEIVED, receipt.tick(2, 3, 1));
    }

    @Test void partialBatchRefreshesOnlyOnceAndAcceptsLateArrival() {
        int refresh = 0;
        for (int i = 0; i < 150; i++) {
            var result = receipt.tick(2, 3, 2);
            if (result == REFRESH) refresh++;
            else assertEquals(WAIT, result);
        }
        assertEquals(1, refresh);
        assertEquals(RECEIVED, receipt.tick(2, 4, 2));
    }

    @Test void missingMoldRequiresReviewThenRechecksOriginalCount() {
        for (int i = 1; i < 200; i++) receipt.tick(3, 2, 1);
        assertEquals(REVIEW, receipt.tick(3, 3, 1));
        receipt.restart();
        assertEquals(WAIT, receipt.tick(3, 3, 1));
        assertEquals(RECEIVED, receipt.tick(3, 4, 1));
    }
}
