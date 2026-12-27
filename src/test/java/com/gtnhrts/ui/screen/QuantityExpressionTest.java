package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QuantityExpressionTest {
    private ProductionQueue.QueueEntry tree;
    private final LiquidOverlays picker = new LiquidOverlays(draft -> tree = draft);
    private final LiquidWidgets ui = new LiquidWidgets();

    @Test
    void respectsPrecedenceAndOnlyRequiresTheFinalQuantityToBeIntegral() {
        assertEquals(128, amount("64 + 8 * (10 - 2)"));
        assertEquals(64, amount("（３２＋１６）×４÷３"));
        assertEquals(3, amount("1/3*9"));
        assertEquals(4, amount("64/4/4"));
        assertEquals(128, amount("64x2"));
        assertEquals(2, amount("-(-2)"));
        assertEquals(9, amount("999999999999999999999999 * 9 / 999999999999999999999999"));
        assertEquals(1_000_000, QuantityExpression.evaluate("1000*1000", 1_000_000).amount());
    }

    private int amount(String raw) {
        return QuantityExpression.evaluate(raw, 9999).amount();
    }

    @Test
    void rejectsInvalidQuantitiesWithoutTurningThemIntoOtherOrders() {
        for (String raw : new String[]{"", " ", "2a3", "2 3", "3.5", "(3", "3)", "2(3)", "2+", "1/0",
                "1/(2-2)", "0", "1-2", "7/2", "100*100", "0".repeat(64) + "1"}) {
            assertFalse(QuantityExpression.evaluate(raw, 9999).valid(), raw);
        }
        assertFalse(QuantityExpression.evaluate("1000000+1", 1_000_000).valid());
    }

    private void key(char c, int code, boolean shift, boolean ctrl) {
        assertTrue(picker.handleKeyTyped(ui, c, code, shift, ctrl, null));
    }

    @Test
    void neiModifierPrefillsWithoutSubmittingOrLeavingAnUnsavedEdit() {
        int before = ProductionQueue.get().size();
        picker.openQuantityPickerHeadless(ui, ItemKey.of("minecraft:paper"), null);
        picker.prefillQuantity(64);
        assertEquals("64", picker.getQuantityInputValue());
        assertTrue(picker.isQuantityPickerOpen());
        key('\0', 1, false, false);
        assertFalse(picker.isOpen());
        assertNull(tree);
        assertEquals(before, ProductionQueue.get().size());
    }

    @Test
    void shiftedKeysAndNumpadCalculateBeforeOpeningTheTree() {
        ProductionQueue queue = ProductionQueue.get();
        queue.clear();
        try {
            picker.openQuantityPickerHeadless(ui, ItemKey.of("minecraft:paper"), null);
            key('(', 10, true, false);
            key('8', 9, false, false);
            key('\0', 78, false, false);
            key('4', 5, false, false);
            key(')', 11, true, false);
            key('*', 9, true, false);
            key('3', 4, false, false);
            key('-', 12, false, false);
            key('4', 5, false, false);
            assertEquals("(8+4)*3-4", picker.getQuantityInputValue());
            key('\r', 28, false, false);
            assertFalse(picker.isQuantityPickerOpen());
            assertEquals(32, tree.getCount());
            assertTrue(queue.getEntries().isEmpty());
        } finally {
            queue.clear();
        }
    }

    @Test
    void fastStepsStartAtTenOrSixtyFourButPreserveAnEditedQuantity() {
        picker.openQuantityPickerHeadless(ui, ItemKey.of("minecraft:chest"), null);
        picker.scroll(120, false, true);
        assertEquals("64", picker.getQuantityInputValue());
        key('\0', 200, false, true); // Ctrl + Up
        assertEquals("128", picker.getQuantityInputValue());
        picker.scroll(-240, false, true);
        assertEquals("1", picker.getQuantityInputValue());
        key('\0', 200, true, false);
        assertEquals("10", picker.getQuantityInputValue());
        picker.scroll(120, true, false);
        assertEquals("20", picker.getQuantityInputValue());

        picker.openQuantityPickerHeadless(ui, ItemKey.of("minecraft:chest"), null);
        picker.scroll(240, false, true);
        assertEquals("128", picker.getQuantityInputValue());
        picker.openQuantityPickerHeadless(ui, ItemKey.of("minecraft:chest"), null);
        for (char c : "2+3".toCharArray()) key(c, 0, false, false);
        picker.scroll(120, false, true);
        assertEquals("69", picker.getQuantityInputValue());
        picker.scroll(-120, false, true);
        assertEquals("5", picker.getQuantityInputValue());
    }

    @Test
    void bucketStepsReturnToOneBucketAndAllowExactLitres() {
        picker.openQuantityPickerHeadless(ui, ItemKey.fluid("water"), null);
        picker.scroll(120, false, true);
        assertEquals("64000", picker.getQuantityInputValue());
        picker.scroll(-120, false, true);
        assertEquals("1000", picker.getQuantityInputValue());
        picker.scroll(120, true, false);
        assertEquals("10000", picker.getQuantityInputValue());
        picker.openQuantityPickerHeadless(ui, ItemKey.fluid("water"), null);
        for (char c : "18".toCharArray()) key(c, 0, false, false);
        picker.scroll(120, true, false);
        assertEquals("10018", picker.getQuantityInputValue());
    }

    @Test
    void invalidFormulaKeepsDialogOpenAndStepsApplyToTheCorrectedValue() {
        picker.openQuantityPickerHeadless(ui, ItemKey.fluid("water", "Water"), null);
        for (char c : "16000/0".toCharArray()) key(c, 0, false, false);
        key('\r', 28, false, false);
        key('\r', 28, true, false);
        key('\r', 28, false, true);
        picker.scroll(120, false, false);
        assertTrue(picker.isQuantityPickerOpen());
        assertEquals("16000/0", picker.getQuantityInputValue());
        key('\b', 14, false, false);
        key('2', 3, false, false);
        picker.scroll(120, false, false);
        assertEquals("9000", picker.getQuantityInputValue());
    }
}
