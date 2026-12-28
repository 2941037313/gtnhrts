package com.gtnhrts.ui.screen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LiquidWidgetsFocusTest {
    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidWidgets.TextInput search = ui.registerInput("settings_search", "", "", 64);

    // 模拟输入框绘制时登记的可见性和候选框位置，省去字体、纹理及 OpenGL 上下文。
    private void show(LiquidWidgets.TextInput field) {
        field.visibleThisFrame = true;
        field.blockedByModal = false;
        if (field.id.equals(ui.getFocusedInputId())) ui.compositionAnchor(field, 20, 20, 150, 16);
    }

    @Test void clearButtonUsesHostBoundsAndCommitsExactlyOnce() {
        show(search);
        search.value = "donglican";
        search.lastX = 112;
        search.lastY = 48;
        search.lastW = 160;
        search.lastH = 22;
        search.clearButtonVisible = true;
        int[] changes = {0};
        search.onChange = () -> changes[0]++;
        assertFalse(search.containsClearButton(247, 59));
        assertFalse(search.containsClearButton(272, 59));
        assertTrue(ui.handleMouseClicked(260, 59, 0));
        assertEquals("", search.value);
        assertEquals(1, changes[0]);
        search.value = "wire";
        assertTrue(ui.handleMouseClicked(120, 59, 1));
        assertEquals("", search.value);
        assertEquals(2, changes[0]);
        ui.releaseImeFocus();
    }

    @Test void backspaceAndSelectAllDeletionUseTheSameEditCallback() {
        int[] changes = {0};
        search.onChange = () -> changes[0]++;
        for (String value : new String[]{"x", "donglican"}) {
            search.value = value;
            var state = new LiquidWidgets.TextEditPolicy.EditState(value, value.length(), false);
            if (value.length() > 1) state = LiquidWidgets.TextEditPolicy.applyKey(
                    state, 'a', LiquidWidgets.TextEditPolicy.KEY_A, true, 64);
            search.commitEdit(LiquidWidgets.TextEditPolicy.applyKey(
                    state, (char) 8, LiquidWidgets.TextEditPolicy.KEY_BACK, false, 64));
            assertEquals("", search.value);
        }
        assertEquals(2, changes[0]);
    }

    private void finishFrame() {
        ui.renderPopups(640, 480, 0, 0);
    }

    @Test void modalSearchKeepsTheImeAcrossFramesUntilTextIsCommitted() {
        ui.beginFrame();
        ui.beginModalLayer();
        show(search);
        finishFrame();
        ui.setFocusedInputId(search.id);
        for (int frame = 0; frame < 20; frame++) {
            ui.beginFrame();
            ui.beginModalLayer();
            assertTrue(ui.hasImeFocus(), "Re-registering the same field must not end composition");
            show(search);
            finishFrame();
            assertEquals(search.id, ui.getFocusedInputId());
            assertTrue(ui.hasImeFocus());
        }
        assertTrue(ui.handleKeyTyped('合', 0, false, true));
        assertTrue(ui.handleKeyTyped('成', 0, false, true));
        assertEquals("合成", search.value);
        ui.releaseImeFocus();
        assertFalse(ui.hasImeFocus());
    }

    @Test void coveringAFieldReleasesItBeforeTheNextKeyAndReturningDoesNotStealFocus() {
        ui.beginFrame();
        show(search);
        ui.setFocusedInputId(search.id);
        assertTrue(ui.hasImeFocus());
        ui.beginModalLayer();
        finishFrame();
        assertFalse(ui.hasImeFocus());
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.handleKeyTyped('甲', 0, false, true));
        assertEquals("", search.value);

        ui.beginFrame();
        show(search);
        finishFrame();
        assertFalse(ui.hasImeFocus());
        ui.setFocusedInputId(search.id);
        assertTrue(ui.hasImeFocus());
        assertTrue(ui.handleKeyTyped('乙', 0, false, true));
        assertEquals("乙", search.value);
        ui.beginFrame();
        finishFrame();
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus(), "A hidden input must release the IME in the same frame");
    }

    @Test void switchingToANumericDialogDoesNotReenableTheBackgroundIme() {
        var quantity = ui.registerInput("quantity", "1", "", 10);
        quantity.imeEnabled = false;
        ui.beginFrame();
        show(search);
        ui.setFocusedInputId(search.id);
        ui.beginModalLayer();
        ui.setFocusedInputId(quantity.id);
        show(quantity);
        finishFrame();
        assertEquals(quantity.id, ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus());
        ui.beginFrame();
        show(search);
        finishFrame();
        assertNull(ui.getFocusedInputId());
        assertFalse(ui.hasImeFocus());
    }
}
