package com.gtnhrts.production.execution.actions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class Ae2SyncWindowTest {
    @Test void neitherTimeoutNorEmptyRepoConfirmsAnEmptyNetwork() {
        Ae2SyncWindow w = new Ae2SyncWindow();
        for (int tick = 1; tick <= Ae2SyncWindow.MAX_TICKS; tick++) assertFalse(w.ready(tick, 0, 0));
        assertFalse(w.ready(Ae2SyncWindow.MAX_TICKS, 5, 2));
    }

    @Test void fragmentsResetSettlingEvenWhenTheNumberOfEntriesIsUnchanged() {
        Ae2SyncWindow w = new Ae2SyncWindow();
        for (int i = 1; i <= 20; i++) assertFalse(w.ready(i, 4, 123));
        for (int i = 21; i <= 35; i++) assertFalse(w.ready(i, 8, 234));
        for (int i = 36; i < 52; i++) assertFalse(w.ready(i, 8, 345));
        assertTrue(w.ready(52, 8, 345));
        w.reset();
        assertFalse(w.ready(53, 8, 345));
    }
}
