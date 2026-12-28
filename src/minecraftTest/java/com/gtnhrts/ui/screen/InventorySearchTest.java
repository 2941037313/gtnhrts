package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.nei.NeiBridge;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InventorySearchTest {
    @Test void explicitClearSurvivesCloseAndReopenInBothRememberedModes() {
        String mode = RtsConfig.inventorySearchMode, query = RtsConfig.inventoryLastQuery;
        try (var nei = mockStatic(NeiBridge.class)) {
            for (String preset : new String[]{"NEI", "REMEMBER"}) {
                String[] remote = {"donglican"};
                nei.when(NeiBridge::inventoryQuery).thenAnswer(call -> remote[0]);
                nei.when(() -> NeiBridge.inventoryQuery(anyString())).thenAnswer(call -> remote[0] = call.getArgument(0));
                RtsConfig.inventorySearchMode = preset;
                RtsConfig.inventoryLastQuery = "donglican";
                var ui = new LiquidWidgets();
                var search = new InventorySearch();
                var input = ui.registerInput("inventory", "", "", 64);
                search.enter(ui, input);
                assertEquals("donglican", input.value);
                input.commitEdit(LiquidWidgets.TextEditPolicy.clear());
                assertEquals("", RtsConfig.inventoryLastQuery);
                search.leave();
                assertEquals(preset.equals("NEI") ? "" : "donglican", remote[0]);
                new InventorySearch().enter(ui, input);
                assertEquals("", input.value);
                ui.releaseImeFocus();
            }
        } finally {
            RtsConfig.inventorySearchMode = mode;
            RtsConfig.inventoryLastQuery = query;
        }
    }
}
