package com.gtnhrts.production.execution.gui;

import com.gtnhrts.interaction.click.ClickReceipts;
import org.junit.jupiter.api.Test;
import static com.gtnhrts.interaction.click.ClickReceipts.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

class NeiFillReceiptTest {
    private final Object link = new Object(), table = new Object();
    private final ClickReceipts batch = new ClickReceipts();

    @Test void nativeFillWaitsForEveryTransactionAndIgnoresLaterUnrelatedClicks() {
        batch.beginOverlay(link, table, 3);
        batch.sent(link, 3, 14, 0, 0, (short) 42);
        batch.sent(link, 3, 1, 1, 0, (short) 43);
        batch.sent(link, 3, 14, 0, 0, (short) 44);
        assertTrue(batch.endOverlay());
        batch.sent(link, 3, 1, 1, 0, (short) 45);
        batch.confirmed(link, 3, (short) 42, true);
        batch.confirmed(link, 3, (short) 44, true);
        assertEquals(PENDING, batch.poll(link, table, 3));
        batch.confirmed(link, 3, (short) 43, true);
        assertEquals(CONFIRMED, batch.poll(link, table, 3));
    }

    @Test void customPacketsDoNotInventAnUnconfirmableVanillaTransaction() {
        batch.beginOverlay(link, table, 3);
        assertFalse(batch.endOverlay());
        assertEquals(NOT_SENT, batch.poll(link, table, 3));
        assertFalse(batch.owns(table));
    }

    @Test void rejectedOrForeignBurstsNeverPermitFallbackToManualFilling() {
        batch.beginOverlay(link, table, 3);
        batch.sent(link, 3, 14, 0, 0, (short) 42);
        assertTrue(batch.endOverlay());
        batch.confirmed(link, 3, (short) 42, false);
        assertEquals(REJECTED, batch.poll(link, table, 3));
        assertThrows(ClickReceipts.Hold.class, () -> batch.beginOverlay(link, table, 3));
        batch.reset();
        batch.beginOverlay(link, table, 3);
        batch.sent(link, 4, 14, 0, 0, (short) 43);
        assertThrows(ClickReceipts.Hold.class, batch::endOverlay);
        assertEquals(UNKNOWN, batch.poll(link, table, 3));
    }
}
