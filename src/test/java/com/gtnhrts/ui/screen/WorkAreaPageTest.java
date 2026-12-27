package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Filter;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.ui.screen.StorageOptionsEditor.Directions;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkAreaPageTest {
    @Test void checkboxesRepresentAllFourStatesAndCanResumeOneDirection() {
        var both = Directions.common(List.of(TransferMode.DEFAULT));
        assertEquals(new Directions(true, true), both);
        var take = both.toggle(false, both);
        assertEquals(Directions.common(List.of(TransferMode.FETCH_ONLY)), take);
        var paused = take.toggle(true, both);
        assertEquals(Directions.common(List.of(TransferMode.DISABLED)), paused);
        var put = paused.toggle(false, both);
        assertEquals(Directions.common(List.of(TransferMode.DEPOSIT_ONLY)), put);
        assertEquals(both, put.toggle(true, both));
        assertEquals("暂停存取", StorageOptionsEditor.label(TransferMode.DISABLED));
    }

    @Test void mixedCheckboxCanReturnToOriginalWithoutChangingOtherBoxes() {
        var initial = Directions.common(List.of(TransferMode.DEFAULT, TransferMode.DEPOSIT_ONLY));
        assertEquals(new Directions(null, true), initial);
        assertEquals(new Directions(null, false), initial.toggle(false, initial).changesSince(initial));
        var all = initial.toggle(true, initial);
        assertEquals(new Directions(true, null), all.changesSince(initial));
        var none = all.toggle(true, initial);
        assertEquals(new Directions(false, null), none.changesSince(initial));
        assertEquals(initial, none.toggle(true, initial));
        assertEquals(new Directions(null, null), initial.changesSince(initial));
    }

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
        assertEquals(RtsI18n.zhEn("搜设备、流体或坐标", "Device, fluid or coordinates"), search.placeholder);
        page.switchTo(WorkAreaPage.Tab.AREAS);
        assertEquals(lineHint, search.placeholder);
    }

    @Test void fluidSearchFindsOnlyTheTankWithThatRecordedFluidAndDropsStaleResults() {
        var oil = com.gtnhrts.production.recipe.ItemKey.fluid("creosote", "杂酚油");
        var tank = WorldStation.storage(new BlockPos3(14, 64, 7), "Tank");
        var filled = new Device(tank, Category.TANK, Access.ALLOWED, true, true, null, null, State.READY, "",
                new StorageContents.FluidPreview(oil, "杂酚油", 301_272_350, false, false));
        var empty = new Device(tank, Category.TANK, Access.ALLOWED, true, true, null, null, State.READY, "");
        var browser = new DeviceBrowser(true, false);
        browser.prepare(List.of(filled), "杂酚油");
        assertSame(filled, browser.selection());
        browser.prepare(List.of(filled), "zafenyou");
        assertSame(filled, browser.selection());
        browser.prepare(List.of(empty), "杂酚油");
        assertTrue(browser.result().tiles().isEmpty());
        assertNull(browser.selection());
        browser.prepare(List.of(empty), "14,64,7");
        assertEquals(1, browser.result().count());
    }

    @Test void lineMenuOffersOnlyRelevantActionsForRunningPausedAndDeletedLines() {
        var page = new WorkAreaPage(new LiquidWidgets(), message -> fail(message), draft -> fail());
        var line = ProductionLine.singleMachineProxy("heat", "Heat", new BlockPos3(3, 64, 4), List.of(), List.of(), null);
        for (boolean enabled : new boolean[]{true, false}) {
            var current = line.withEnabled(enabled);
            var actions = page.lineActions(current, false);
            assertEquals(List.of(Icon.EDIT, enabled ? Icon.PAUSE : Icon.RESUME, Icon.TRASH),
                    actions.stream().map(a -> a.icon).toList());
            assertEquals(enabled ? RtsI18n.zhEn("暂停产线", "Pause line") : RtsI18n.zhEn("恢复产线", "Resume line"),
                    actions.get(1).label);
            assertEquals(RtsI18n.zhEn("删除产线", "Delete line"), actions.get(2).label);
            var deleted = page.lineActions(current, true);
            assertEquals(List.of(RtsI18n.zhEn("还原产线", "Restore line")), deleted.stream().map(a -> a.label).toList());
        }
    }

    @Test void automaticHighlightDoesNotCountAsTheFirstClickAndSwitchingTargetsStartsOver() {
        var stations = List.of(machine(1, "crusher", 200), machine(2, "crusher", 200), machine(3, "mixer", 100));
        var browser = new DeviceBrowser(false, false);
        browser.prepare(stations, "");
        var initial = browser.selection();
        var crushers = browser.result().containing(initial.station().pos);
        assertEquals(2, crushers.count());
        assertFalse(browser.drawer.open());
        browser.selectTile(crushers);
        assertTrue(browser.drawer.open());
        assertSame(crushers, browser.result().overview(browser.drawer.selected()));
        browser.selectTile(browser.result().containing(stations.get(2).station().pos));
        assertSame(stations.get(2), browser.selection());
        assertTrue(browser.drawer.open());
        browser.selectTile(crushers);
        assertSame(crushers, browser.result().overview(browser.drawer.selected()));
    }

    @Test void firstClickExpandsDetailsAndOnlyASecondClickEntersTheGroupAfterFiltering() {
        for (boolean storage : new boolean[]{false, true}) {
            for (boolean removed : new boolean[]{false, true}) {
                var machines = List.of(machine(1, "bender", 100), machine(2, "crusher", 200), machine(3, "crusher", 200));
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
                assertEquals(50, browser.summaryHeight(narrow));
                browser.selectTile(group);
                assertTrue(browser.drawer.open());
                assertEquals(group.first().station().pos, browser.drawer.selected());
                assertSame(group, browser.result().containing(browser.drawer.selected()));
                assertNull(browser.result().opened(), "first click should not drill down");
                assertEquals(0, browser.summaryHeight(wide), "expanded details replace the summary");
                browser.selectTile(group);
                browser.prepare(stations, "crusher");
                assertEquals(2, browser.result().tiles().size());
                assertTrue(browser.drawer.open());
                assertNull(browser.result().overview(browser.drawer.selected()));
                browser.drawer.hide();
                assertEquals(group.first().station().pos, browser.drawer.selected());
                browser.selectTile(browser.result().tiles().get(1));
                assertTrue(browser.drawer.open());
                assertEquals(group.members().get(1).station().pos, browser.drawer.selected());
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
