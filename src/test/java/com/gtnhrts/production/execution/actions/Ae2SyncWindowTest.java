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

    @Test void stableIntervalBelongsToOneWindowAndOneNumber() {
        Ae2SyncWindow w = new Ae2SyncWindow();
        Object first = new Object();
        Object second = new Object();
        for (int i = 1; i < 25; i++) assertFalse(w.observe(i, first, 3, 2, 91));
        assertTrue(w.observe(25, first, 3, 2, 91));
        assertTrue(w.observe(26, first, 3, 2, 91));
        for (int i = 27; i < 51; i++) assertFalse(w.observe(i, second, 3, 2, 91));
        assertTrue(w.observe(51, second, 3, 2, 91));
        assertFalse(w.observe(52, second, 4, 2, 91));
        for (int i = 0; i < 100; i++) assertFalse(w.observe(52, second, 4, 2, 91));
        assertFalse(w.observe(53, second, 0, 2, 91));
        assertFalse(w.observe(54, second, 4, 2, 91));
    }

    @Test void firstEmptyFragmentMustWaitForLaterItemRows() {
        Ae2SyncWindow w = new Ae2SyncWindow();
        Object window = new Object();
        for (int i = 1; i <= 24; i++) assertFalse(w.observe(i, window, 1, 0, 0));
        for (int i = 25; i < 41; i++) assertFalse(w.observe(i, window, 1, 4, 1));
        assertTrue(w.observe(41, window, 1, 4, 1));
        for (int i = 42; i < 58; i++) assertFalse(w.observe(i, window, 1, 0, 0));
        assertTrue(w.observe(58, window, 1, 0, 0));
        assertFalse(w.observe(59, null, 1, 0, 0));
        assertFalse(w.observe(60, window, 1, 0, 0));
    }
}
