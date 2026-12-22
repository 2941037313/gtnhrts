package com.gtnhrts.compat;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class LpSupplierLabelsTest {
    @Test void modeRefreshAndOtherControls() {
        String[] modes = {"Partial", "Full", "Bulk50", "Bulk100", "Infinite"};
        String[] labels = {"部分补货", "整批补齐", "半量补货", "用完再补", "持续补货"};
        for (int i = 0; i < modes.length; i++) {
            assertEquals(labels[i], LpSupplierLabels.label(0, modes[i]));
            assertEquals(labels[i], LpSupplierLabels.label(0, labels[i]));
        }
        assertEquals("设", LpSupplierLabels.label(10, "Set"));
        assertEquals("限量", LpSupplierLabels.label(1, "Limited"));
        assertEquals("不限量", LpSupplierLabels.label(1, "Unlimited"));
        assertEquals("Bulk50", LpSupplierLabels.label(1, "Bulk50"));
        assertEquals("Other", LpSupplierLabels.label(0, "Other"));
    }
}
