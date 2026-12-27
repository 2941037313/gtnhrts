package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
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
    @Test void typedPriorityAcceptsSignedValuesAndNeverWrapsAtTheLimits() {
        assertEquals(0, StorageOptionsEditor.parse("0"));
        assertEquals(-27, StorageOptionsEditor.parse(" −27 "));
        assertEquals(135, StorageOptionsEditor.parse("+135"));
        assertNull(StorageOptionsEditor.parse("2147483648"));
        assertNull(StorageOptionsEditor.parse("1.0"));
        assertNull(StorageOptionsEditor.parse(""));
        assertEquals(Integer.MIN_VALUE, StorageOptionsEditor.step(Integer.MIN_VALUE, -1));
        assertEquals(Integer.MAX_VALUE, StorageOptionsEditor.step(Integer.MAX_VALUE, 1));
        assertEquals(-1, StorageOptionsEditor.step(0, -1));
    }

    private static Device machine(int x, String type, int meta) {
        var station = WorldStation.gtMachine(new BlockPos3(x, 64, 7), type, type, 2, meta, -1);
        return new Device(station, Category.SINGLE, Access.ALLOWED, false, false, null, null, State.READY, "");
    }

    @Test void restoringLinesBeforeInitAndRefreshingInputsKeepTheLineHintAndQuery() {
        var ui = new LiquidWidgets();
        var page = new WorkAreaPage(ui, message -> fail(message), draft -> fail());
        var search = ui.registerInput("wa_search", "", "", 60);
        page.switchTo(WorkAreaPage.Tab.AREAS);
        page.registerInputs();
        String lineHint = RtsI18n.zhEn("搜产线名 / 拼音 / 坐标", "Line / pinyin / position");
        String deviceHint = RtsI18n.zhEn("搜设备或坐标", "Device or coordinates");
        assertEquals(lineHint, search.placeholder);
        search.value = "heat";
        page.registerInputs();
        assertEquals(lineHint, search.placeholder);
        assertEquals("heat", search.value);
        page.switchTo(WorkAreaPage.Tab.MACHINES);
        assertEquals(deviceHint, search.placeholder);
        page.switchTo(WorkAreaPage.Tab.STORAGE);
        page.registerInputs();
        assertEquals(deviceHint, search.placeholder);
        page.switchTo(WorkAreaPage.Tab.AREAS);
        assertEquals(lineHint, search.placeholder);
    }

    @Test void filteringOutTheSelectionKeepsTheGroupUnderTheCursorForBothClicks() {
        for (boolean storage : new boolean[]{false, true}) {
            for (boolean removed : new boolean[]{false, true}) {
                var machines = List.of(machine(1, "mixer", 100), machine(2, "crusher", 200), machine(3, "crusher", 200));
                var stations = machines.stream().map(d -> new Device(
                        storage ? WorldStation.storage(d.station().pos, d.name()) : d.station(),
                        storage ? Category.ME : d.category(), Access.ALLOWED, storage, storage, null,
                        storage ? new BlockPos3(d.station().metaTileId, 64, 1) : null,
                        removed ? State.REMOVED : State.READY, "")).toList();
                var browser = new DeviceBrowser(storage, removed);
                browser.prepare(stations, "");
                assertSame(stations.get(0), browser.selection());
                browser.prepare(stations, "crusher");
                assertNull(browser.selection(), "a filter must not silently target another device");
                assertFalse(browser.drawer.open());
                var group = browser.result().tiles().get(0);
                assertEquals(2, group.count());
                var narrow = new CommanderBounds(8, 72, 448, 305);
                var wide = new CommanderBounds(8, 72, 812, 512);
                var beforeNarrow = DeviceBrowser.gridArea(narrow.below(browser.summaryHeight(narrow)), !storage);
                var beforeWide = DeviceBrowser.gridArea(wide.below(browser.summaryHeight(wide)), !storage);
                assertEquals(50, browser.summaryHeight(narrow));
                assertFalse(browser.selectAgain(group, browser.drawer.selected()));
                browser.drawer.select(group.first().station().pos);
                assertFalse(browser.drawer.open());
                assertEquals(beforeNarrow, DeviceBrowser.gridArea(narrow.below(browser.summaryHeight(narrow)), !storage));
                assertEquals(beforeWide, DeviceBrowser.gridArea(wide.below(browser.summaryHeight(wide)), !storage));
                assertTrue(browser.selectAgain(group, browser.drawer.selected()));
                browser.open(group);
                browser.prepare(stations, "crusher");
                assertEquals(2, browser.result().tiles().size());
                browser.drawer.expand(group.first().station().pos);
                assertEquals(0, browser.summaryHeight(wide), "expanded details replace the summary");
                browser.drawer.hide();
                assertEquals(0, browser.summaryHeight(narrow.top(100)), "short windows need grid space");
                browser.prepare(stations, "missing");
                assertNull(browser.selection());
                assertEquals(0, browser.summaryHeight(wide), "no extra panel above the empty state");
            }
        }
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
