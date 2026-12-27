package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Filter;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkAreaPageTest {
    private static Device machine(int x, String type, int meta) {
        var station = WorldStation.gtMachine(new BlockPos3(x, 64, 7), type, type, 2, meta, -1);
        return new Device(station, Category.SINGLE, Access.ALLOWED, false, false, null, null, State.READY, "");
    }

    @Test void jumpFromSearchClearsTheOldFilterWithoutWritingAnAddressIntoTheField() {
        var ui = new LiquidWidgets();
        var page = new WorkAreaPage(ui, message -> fail(message), draft -> fail());
        page.registerInputs();
        var search = ui.registerInput("wa_search", "", "", 60);
        page.open("faults");
        search.value = "mixer";
        page.locate(machine(12, "crusher", 200).station());
        assertEquals("", search.value);
        search.value = "crusher";
        page.locate(WorldStation.storage(new BlockPos3(15, 71, 28), "Chest"));
        assertEquals("", search.value);
        assertEquals(WorkAreaPage.Tab.STORAGE, page.selectedTab());
    }

    @Test void jumpLeavesOldGroupAndShowsTheRequestedMachineAlongsideItsPeers() {
        var target = machine(4, "crusher", 200);
        var stations = List.of(machine(1, "mixer", 100), machine(2, "mixer", 100),
                machine(3, "crusher", 200), target);
        var browser = new DeviceBrowser(false, false);
        browser.filter(new Filter(Category.SINGLE, "mixer", "", "mixer"));
        browser.prepare(stations, "mixer");
        browser.open(browser.result().tiles().get(0));
        browser.prepare(stations, "mixer");
        browser.locate(target.station().pos);
        assertEquals(Filter.ALL, browser.filter());
        browser.prepare(stations, "");
        assertSame(target, browser.selection());
        assertTrue(browser.drawer.open());
        assertEquals(2, browser.result().tiles().size());
        assertNull(browser.result().overview(target.station().pos));
        assertTrue(browser.back());
        browser.prepare(stations, "");
        assertEquals(4, browser.result().count());
        assertSame(target, browser.selection());
        assertNotNull(browser.result().overview(target.station().pos), "a jump must not keep reopening the group");
    }
}
