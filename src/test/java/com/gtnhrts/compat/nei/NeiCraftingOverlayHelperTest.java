package com.gtnhrts.compat.nei;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NeiCraftingOverlayHelperTest {
    // 模拟 NEI 在 GUI 初始化时附加的管理器，不加载客户端渲染类。
    static class Screen {
        Manager manager;
    }

    static final class Manager {
        public final Screen window;

        Manager(Screen window) { this.window = window; }
        public static Manager getManager(Screen gui) { return gui.manager; }
        public static Manager getManager() { throw new AssertionError("Queried the foreground screen"); }
    }

    @Test void hiddenWorkbenchWithoutNeiInitMustUseSlotFilling() throws Exception {
        Screen table = new Screen() {};
        assertFalse(NeiCraftingOverlayHelper.hasClickManager(Manager.class, Screen.class, table));
    }

    @Test void onlyTheManagerBoundToThisWorkbenchCanClick() throws Exception {
        Screen table = new Screen();
        table.manager = new Manager(new Screen());
        assertFalse(NeiCraftingOverlayHelper.hasClickManager(Manager.class, Screen.class, table));
        table.manager = new Manager(table);
        assertTrue(NeiCraftingOverlayHelper.hasClickManager(Manager.class, Screen.class, table));
    }
}
