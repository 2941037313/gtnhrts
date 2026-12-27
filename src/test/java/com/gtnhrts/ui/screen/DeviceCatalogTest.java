package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Filter;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DeviceCatalogTest {
    private static final BlockPos3 BASE = new BlockPos3(-12, 68, 86);

    @Test void storageGroupsLikeModelsTogetherWithoutMergingOrLettingContentsAndAliasesMoveThem() {
        String[] names = {"量子缸 I", "箱子", "木桶 [煤]", "流体抽屉", "木桶 [铁]", "箱子", "量子缸 I", "超级缸 II"};
        var devices = new ArrayList<Device>();
        for (int i = 0; i < names.length; i++) {
            var station = WorldStation.storage(BASE.up(i), names[i]);
            boolean paused = i == 5;
            devices.add(new Device(station, DeviceIcons.category(station, null, null, null),
                    paused ? Access.TRANSFER_DISABLED : Access.ALLOWED, !paused, !paused, null, null,
                    paused ? State.RESTRICTED : State.READY, i == 6 ? "主油箱" : "", null, DeviceIcons.model(station, null), paused));
        }
        var view = DeviceCatalog.group(devices, true, false, Filter.ALL, null);
        assertEquals(8, view.tiles().size());
        assertEquals(List.of(Category.CHEST, Category.CHEST, Category.BARREL, Category.BARREL,
                        Category.TANK, Category.TANK, Category.TANK, Category.TANK),
                view.tiles().stream().map(g -> g.first().category()).toList());
        assertEquals(1, view.containing(BASE.up(5)).pausedCount());
        assertSame(devices.get(5), view.find(BASE.up(5)));
        assertSame(devices.get(1), view.tiles().get(0).first());
        assertEquals(1, Math.abs(view.tiles().indexOf(view.containing(BASE)) - view.tiles().indexOf(view.containing(BASE.up(6)))));
        assertEquals(DeviceIcons.model(devices.get(2).station(), null), DeviceIcons.model(devices.get(4).station(), null));
        assertEquals(BASE, devices.get(0).station().pos, "display order must not change scan order");
    }

    @Test void machineVariantsStayAdjacentInTierOrderAndKeepTheirOwnGroupMembers() {
        var hv = machine(WorldStation.gtMachine(BASE, "gt.recipe.mixer", "搅拌机", 3, 135, -1), State.READY);
        var other = machine(WorldStation.gtMachine(BASE.up(), "gt.recipe.lathe", "车床", 2, 88, -1), State.READY);
        var mv = machine(WorldStation.gtMachine(BASE.up(2), "gt.recipe.mixer", "搅拌机", 2, 134, -1), State.READY);
        var mv2 = machine(WorldStation.gtMachine(BASE.up(3), "gt.recipe.mixer", "搅拌机", 2, 134, -1), State.FAULT);
        var view = DeviceCatalog.group(List.of(hv, other, mv, mv2), false, false, Filter.ALL, null);
        assertEquals(3, view.tiles().size());
        int i = view.tiles().indexOf(view.containing(mv.station().pos));
        assertSame(hv, view.tiles().get(i + 1).first());
        assertEquals(List.of(mv2, mv), view.tiles().get(i).members());
        assertSame(mv2, view.initial(null));
    }

    @Test void escapePassesThroughToCloseTheWindowEvenWhenADeviceDrawerIsOpen() {
        var page = new WorkAreaPage(new LiquidWidgets(), message -> fail(message), draft -> fail());
        page.registerInputs();
        page.locate(WorldStation.storage(BASE, "抽屉"));
        assertFalse(page.back());
        page.locate(WorldStation.gtMachine(BASE.up(), "gt.recipe.mixer", "搅拌机", 2, 998, -1));
        assertFalse(page.back());
        page.open("lists");
        assertTrue(page.back());
        assertFalse(page.back());
    }

    private static Device machine(WorldStation station, State state) {
        return new Device(station, Category.machine(station), Access.ALLOWED, false, false,
                null, null, state, "");
    }

    private static Device storage(BlockPos3 pos, BlockPos3 partner, BlockPos3 network, boolean fetch) {
        return new Device(WorldStation.storage(pos, "仓库"), network == null ? Category.CHEST : Category.ME,
                fetch ? Access.ALLOWED : Access.NOT_LISTED, fetch, fetch, partner, network,
                fetch ? State.READY : State.RESTRICTED, "");
    }

    @Test void groupsByMachineAndTierEvenDuringSearchAndDrillsDownToExactPosition() {
        var devices = new ArrayList<Device>();
        for (int i = 0; i < 500; i++) {
            var mixer = WorldStation.gtMachine(BASE.offset(0,0,i), "gt.recipe.mixer", "搅拌机", 2, 998, i % 5);
            devices.add(machine(mixer, i == 249 ? State.RUNNING : State.READY));
        }
        devices.add(machine(WorldStation.gtMachine(BASE.up(), "gt.recipe.mixer", "搅拌机", 3, 999, -1), State.FAULT));
        devices.add(machine(WorldStation.gtMachine(BASE.up(2), "gt.recipe.mixer", "其他机型", 2, 1001, -1), State.READY));
        devices.add(machine(WorldStation.gtMachine(BASE.up(3), "gt.recipe.mixer", "搅拌机", 2, 998, -1), State.REMOVED));
        var all = DeviceCatalog.group(devices, false, false, Filter.ALL, null);
        assertEquals(502, all.count());
        assertEquals(1, all.removedCount());
        assertEquals(List.of(500,1,1), all.tiles().stream().map(Group::count).toList());
        var filter = new Filter(Category.SINGLE, "gt.recipe.mixer", "MV", "");
        var browser = new DeviceBrowser(false, false);
        browser.filter(filter);
        browser.prepare(devices, "Jbj");
        assertEquals(1, browser.result().tiles().size());
        var tile = browser.result().tiles().get(0);
        assertEquals(500, tile.count());
        browser.open(tile);
        browser.prepare(devices, "Jbj");
        var address = BASE.offset(0,0,249);
        assertEquals(500, browser.result().tiles().size());
        assertSame(devices.get(249), browser.result().find(address));
        assertEquals(State.RUNNING, browser.result().find(address).state());
        assertTrue(browser.back());
        browser.prepare(devices, "Jbj");
        assertEquals(filter.search("Jbj"), browser.filter());
        assertEquals(tile, browser.result().tiles().get(0));
        assertEquals(501, DeviceCatalog.group(devices, false, false, Filter.ALL.search("jiaobanji"), null).count());
        for (var q : List.of("-12 68 335", "(-12, 68, 335)", "-12，68，335"))
            assertSame(devices.get(249), DeviceCatalog.group(devices, false, false, filter.search(q), null).find(address));
        assertEquals(1, DeviceCatalog.group(devices, false, true, filter, null).count());
        assertEquals(0, DeviceCatalog.group(devices, false, false, new Filter(null,"gt.recipe.lathe","",""), null).count());
    }

    @Test void summaryKeepsColumnsAndOnlyFullDetailsReserveDrawerWidth() {
        for (int width : new int[]{600, 800, 830, 1230}) {
            var body = new CommanderBounds(0, 0, width, 600);
            var whole = WorkAreaPage.deviceList(body, false);
            var left = WorkAreaPage.deviceList(body, true);
            int expected = Math.max(304, Math.min(386, Math.round(width * .43f)));
            assertEquals(expected, body.w() - left.w() - CommanderBounds.GAP);
            var grid = DeviceBrowser.gridArea(whole.above(30), true);
            var summaryGrid = DeviceBrowser.gridArea(whole.above(30).below(50), true);
            assertEquals(DeviceGrid.layout(grid).columns(), DeviceGrid.layout(summaryGrid).columns());
            assertEquals(UiDensity.current().station, DeviceGrid.layout(summaryGrid).pitch());
            assertEquals(0, summaryGrid.h() % DeviceGrid.layout(summaryGrid).pitch());
            assertEquals(32, DeviceBrowser.gridArea(whole.left(480), true).y() - whole.y());
            assertEquals(62, DeviceBrowser.gridArea(whole.left(479), true).y() - whole.y());
        }
    }

    @Test void detailsFollowSelectionAndHidingKeepsTheCurrentMemberEvenAcrossRefresh() {
        var a = machine(WorldStation.gtMachine(BASE, "gt.recipe.mixer", "搅拌机", 2, 100, -1), State.READY);
        var b = machine(WorldStation.gtMachine(BASE.up(), "gt.recipe.mixer", "搅拌机", 2, 100, -1), State.READY);
        var browser = new DeviceBrowser(false, false);
        browser.prepare(List.of(a,b), "");
        assertSame(a, browser.selection());
        assertFalse(browser.drawer.open());
        browser.drawer.expand(BASE);
        browser.drawer.select(BASE.up());
        assertTrue(browser.drawer.open());
        assertSame(b, browser.selection());
        browser.drawer.hide();
        browser.prepare(List.of(b,a), "");
        assertSame(b, browser.selection());
        assertFalse(browser.drawer.open());
        browser.drawer.select(BASE);
        assertFalse(browser.drawer.open());
        browser.drawer.expand(BASE);
        browser.prepare(List.of(b), "");
        assertNull(browser.selection(), "never silently target another device after a refresh");
        assertFalse(browser.drawer.open());
        browser.drawer.select(BASE.up());
        assertTrue(browser.drawer.open(), "the user never hid the expanded details");
    }

    @Test void lineAndArchiveStartCollapsedAndKeepSeparateSelections() {
        var active = new DeviceDrawer<String>();
        var removed = new DeviceDrawer<String>();
        assertFalse(active.open());
        active.select("line-1");
        assertFalse(active.open());
        active.expand("line-1");
        active.select("line-2");
        assertTrue(active.open());
        removed.select("line-3");
        assertFalse(removed.open());
        active.hide();
        assertEquals("line-2", active.selected());
        assertEquals("line-3", removed.selected());
        assertFalse(active.open());
    }

    @Test void selectingAgainFollowsGroupIdentityAcrossRefreshButNeverReusesAnotherSelection() {
        var a = machine(WorldStation.gtMachine(BASE, "gt.recipe.mixer", "搅拌机", 2, 100, -1), State.READY);
        var b = machine(WorldStation.gtMachine(BASE.up(), "gt.recipe.mixer", "搅拌机", 2, 100, -1), State.READY);
        var c = machine(WorldStation.gtMachine(BASE.up(2), "gt.recipe.mixer", "搅拌机", 3, 110, -1), State.READY);
        var d = machine(WorldStation.gtMachine(BASE.up(3), "gt.recipe.mixer", "搅拌机", 3, 110, -1), State.READY);
        var browser = new DeviceBrowser(false, false);
        browser.prepare(List.of(a,b,c,d), "");
        var mv = browser.result().tiles().get(0);
        var hv = browser.result().tiles().get(1);
        assertFalse(browser.selectAgain(mv, BASE), "an initial summary does not count as a click");
        var earlier = machine(WorldStation.gtMachine(BASE.up(4), "gt.recipe.bender", "卷板机", 2, 120, -1), State.READY);
        browser.prepare(List.of(d,c,b,a,earlier), "");
        assertSame(earlier, browser.result().tiles().get(0).first());
        assertTrue(browser.selectAgain(browser.result().tiles().get(1), BASE), "no time limit, no grid index identity");
        assertFalse(browser.selectAgain(mv, BASE));
        assertFalse(browser.selectAgain(hv, BASE));
        assertFalse(browser.selectAgain(mv, BASE.up(2)));
        browser.filter(Filter.ALL.search("mixer"));
        assertFalse(browser.selectAgain(mv, BASE));
        var single = new Group(a.key(), List.of(a));
        assertFalse(browser.selectAgain(single, BASE));
        assertFalse(browser.selectAgain(single, BASE));
        assertFalse(browser.selectAgain(mv, BASE));
        browser.clearGesture();
        assertFalse(browser.selectAgain(mv, BASE), "right click or batch mode clears the drill-down gesture");
    }

    @Test void selectingAThreeUnitGroupPlusOneCountsFourAndRetainsOnlyCurrentTargets() {
        var list = new ArrayList<Device>();
        for (int i = 0; i < 4; i++) list.add(machine(WorldStation.gtMachine(BASE.up(i),
                "gt.recipe.mixer", "搅拌机", 2, i == 0 ? 99 : 100, -1), State.REMOVED));
        var result = DeviceCatalog.group(list, false, true, Filter.ALL, null);
        var checked = new DeviceSelection();
        var three = result.tiles().get(1);
        checked.toggle(three);
        assertTrue(checked.checked(three));
        assertEquals(3, checked.size());
        checked.toggle(result.tiles().get(0));
        assertEquals(4, checked.size());
        checked.toggle(three);
        assertFalse(checked.checked(three));
        assertEquals(1, checked.size());
        checked.selectDevices(result.tiles());
        assertEquals(4, checked.size());
        var members = DeviceCatalog.group(list, false, true, Filter.ALL, three.key());
        checked.retainDevices(members.tiles());
        assertEquals(3, checked.size());
        checked.toggle(members.tiles().get(0));
        assertEquals(2, checked.size());
        assertEquals(2, checked.selectedCount(three), "show partial group selection after going back");
        assertFalse(checked.checked(three));
        var replacement = machine(WorldStation.gtMachine(BASE.up(2), "gt.recipe.mixer", "搅拌机", 2, 212, -1), State.REMOVED);
        list.set(2, replacement);
        checked.retainDevices(DeviceCatalog.group(list, false, true, Filter.ALL, null).tiles());
        assertEquals(List.of(list.get(3)), checked.devices(), "a replacement must be selected again");
    }

    @Test void batchLinesUseStableIdsAndNeverConfirmAnEditedConfiguration() {
        var first = com.gtnhrts.production.lines.ProductionLine.singleMachineProxy(
                "a", "搅拌机 " + BASE, BASE, List.of(), List.of(), null);
        var second = com.gtnhrts.production.lines.ProductionLine.singleMachineProxy(
                "b", "二号线", BASE.up(), List.of(), List.of(), null);
        var replacement = com.gtnhrts.production.lines.ProductionLine.singleMachineProxy(
                "a", "重配", BASE, List.of(), List.of(), null);
        assertEquals("搅拌机", WorkAreaPage.lineTitle(first));
        assertEquals("二号线", WorkAreaPage.lineTitle(second));
        var selection = new DeviceSelection();
        selection.selectLines(List.of(first, second, first));
        assertEquals(2, selection.size());
        assertTrue(selection.checked(first));
        selection.retainLines(List.of(second));
        assertFalse(selection.checked(first), "a hidden line cannot be confirmed");
        selection.retainLines(List.of(first, second));
        assertEquals(1, selection.size(), "clearing the filter does not restore hidden selections");
        selection.toggle(first);
        selection.retainLines(List.of(replacement, second));
        assertEquals(List.of(second), selection.lines());
        selection.toggle(second);
        assertEquals(0, selection.size());
        selection.toggle(replacement);
        assertTrue(selection.checked(replacement));
        selection.retainLines(List.of());
        assertEquals(0, selection.size());
    }

    @Test void modelOverviewCountsSharedPortsOnceBeforeDrillingDownToInvertedFurnaces() {
        var hub = new BlockPos3(14, 68, 73);
        var devices = new ArrayList<Device>();
        for (int x : List.of(-1, 1)) for (int z : List.of(-2, 2)) {
            var furnace = WorldStation.gtMultiblock(hub.offset(x, 0, z), "gt.recipe.blastfurnace",
                    "工业高炉", 3, 1000, 2801, false, List.of(), List.of(hub), List.of(hub.offset(2 * x, 0, 0)),
                    List.of(hub.offset(x, 0, 0)), List.of(hub.down(3)));
            devices.add(machine(furnace, x < 0 ? State.READY : State.FAULT));
        }
        var b = new DeviceBrowser(false, false);
        b.prepare(devices, "");
        var pos = devices.get(0).station().pos;
        var group = b.result().overview(pos);
        assertEquals(4, group.count());
        assertEquals(List.of(hub), group.ports(s -> s.inputBuses));
        assertEquals(2, group.ports(s -> s.outputBuses).size());
        assertEquals(2, group.ports(s -> s.inputHatches).size());
        assertEquals(List.of(hub.down(3)), group.ports(s -> s.outputHatches));
        assertFalse(b.selectAgain(group, pos));
        assertTrue(b.selectAgain(group, pos));
        b.open(group);
        b.prepare(devices, "");
        assertNull(b.result().overview(pos));
        assertEquals(4, b.result().tiles().size());
        assertEquals(1, b.result().find(pos).station().outputBuses.size());
        assertEquals(1, b.result().find(pos).station().inputHatches.size());
        assertTrue(b.back());
        b.prepare(devices, "");
        assertEquals(4, b.result().overview(pos).count());
        b.filter(b.filter().toggleIssues());
        b.prepare(devices, "");
        var filtered = b.result().overview(devices.get(3).station().pos);
        assertEquals(2, filtered.count());
        assertEquals(1, filtered.ports(s -> s.outputBuses).size());
        assertNull(b.result().overview(pos));
    }

    @Test void furnaceGroupKeepsTheFaultFirstAndStepsByPositionInsideTheFilteredGroup() {
        var devices = new ArrayList<Device>();
        for (int i = 0; i < 100; i++) {
            var furnace = WorldStation.gtMultiblock(BASE.offset(i, 0, 0), "gt.recipe.blastfurnace",
                    "工业高炉", 3, 1000, 0, false, List.of(), List.of(), List.of(), List.of(), List.of());
            devices.add(machine(furnace, i == 96 ? State.FAULT : i == 8 ? State.RESTRICTED : State.READY));
        }
        var b = new DeviceBrowser(false, false);
        b.prepare(devices, "");
        var group = b.result().tiles().get(0);
        assertEquals(100, group.count());
        assertSame(devices.get(96), b.result().initial(null));
        assertSame(devices.get(8), b.result().initial(devices.get(8).station().pos));
        assertSame(devices.get(96), b.result().find(devices.get(96).station().pos));
        assertSame(devices.get(8), b.result().neighbor(devices.get(96).station().pos, 1));
        assertNull(b.result().neighbor(devices.get(96).station().pos, -1));
        assertNull(b.result().opened());
        b.open(group);
        b.prepare(devices, "");
        var fault = devices.get(96);
        var restricted = devices.get(8);
        var from = fault.station().pos;
        assertSame(fault, b.result().tiles().get(0).first());
        assertSame(restricted, b.result().neighbor(from, 1));
        assertSame(fault, b.result().neighbor(restricted.station().pos, -1));
        assertNull(b.result().neighbor(from, -1));
        assertSame(devices.get(0), b.result().neighbor(restricted.station().pos, 1));
        b.filter(b.filter().toggleIssues());
        b.prepare(devices, "");
        assertEquals(2, b.result().count());
        assertNotNull(b.result().opened());
        assertNull(b.result().neighbor(restricted.station().pos, 1));
        assertNull(b.result().find(BASE));
        assertSame(fault, b.result().tiles().get(0).first());
        assertTrue(b.back());
        b.prepare(devices, "");
        assertEquals(2, b.result().tiles().get(0).count());
    }

    @Test void waterTerrainNeverBecomesADeviceButRealReservoirsAndTanksRemain() {
        var water = machine(WorldStation.waterSource(BASE), State.READY);
        var reservoir = machine(new WorldStation(BASE.up(), StationType.WATER_SOURCE, "gtnhrts:water_source",
                "蓄水仓", 0,-1,-1), State.READY);
        var tank = WorldStation.storage(BASE.up(2), "量子缸 I").withExtraTag("gtnhrts:water_source");
        var storedWater = new Device(tank, DeviceIcons.category(tank,null,null,null), Access.ALLOWED,
                true, false, null, null, State.READY, "");
        var all = List.of(water,reservoir,storedWater);
        assertEquals(List.of(reservoir,storedWater), DeviceCatalog.distinct(all));
        assertEquals(1, DeviceCatalog.group(all,false,false,Filter.ALL,null).count());
        assertEquals(Category.WATER, reservoir.category());
        var filter = new Filter(Category.TANK,"","","lzg");
        assertSame(storedWater, DeviceCatalog.group(all,true,false,filter,null).find(tank.pos));
        assertEquals(0, DeviceCatalog.group(all,true,false,new Filter(Category.CHEST,"","",""),null).count());
    }

    @Test void failedFurnaceInspectionKeepsTheControllerVisibleWithoutGrantingAccess() {
        var furnace = org.mockito.Mockito.spy(WorldStation.gtMultiblock(BASE, "gt.recipe.blastfurnace",
                "工业高炉", 3, 1000, 0, false, List.of(), List.of(), List.of(), List.of(), List.of()));
        org.mockito.Mockito.doReturn(true).when(furnace).inspectionFailed();
        var fault = new Device(furnace, Category.machine(furnace), Access.UNKNOWN,
                false, false, null, null, State.FAULT, "");
        var missing = new Device(WorldStation.storage(BASE.up(), "设备未加载"), Category.STORAGE,
                Access.UNKNOWN, false, false, null, null, State.REMOVED, "");
        var filter = new Filter(Category.MULTI, "", "", "工业高炉");
        var result = DeviceCatalog.group(List.of(fault, missing), false, false, filter, null);
        assertSame(fault, result.find(BASE));
        assertTrue(fault.identified());
        assertFalse(fault.available());
        assertFalse(missing.identified());
    }

    @Test void completeCoordinatesAreExactEvenWhenAnotherAddressHasTheSamePrefixOrSuffix() {
        var devices = List.of(storage(BASE,null,null,true), storage(new BlockPos3(-12,68,860),null,null,true),
                storage(new BlockPos3(12,68,86),null,null,true));
        var result = DeviceCatalog.group(devices,true,false,Filter.ALL.search("12 68 86"),null);
        assertEquals(1, result.count());
        assertSame(devices.get(2), result.tiles().get(0).first());
        assertEquals(1, DeviceCatalog.group(devices,true,false,Filter.ALL.search(BASE.toString()),null).count());
    }

    @Test void gtTankItemUsesTheLiveMetaTileRatherThanTheBlockCasingOrAnOldModel() {
        var tank = WorldStation.storage(BASE, "量子缸 I");
        var model = DeviceIcons.gtKey(12345, tank.metaTileId);
        assertEquals("gregtech:gt.blockmachines", model.registryId);
        assertEquals(12345, model.meta);
        assertEquals(model, DeviceIcons.gtKey(12345, 1));
        assertEquals(model, DeviceIcons.gtKey(0, 12345));
        assertNull(DeviceIcons.gtKey(0, tank.metaTileId));
    }

    @Test void storageKindsAndSteamGradesDoNotDependOnTheCommonStorageOrLvId() {
        var cases = Map.of("储物抽屉", Category.DRAWER, "木桶", Category.BARREL, "量子缸 I", Category.TANK,
                "量子箱 I", Category.CHEST, "AE2 ME 终端", Category.ME, "旅行背包", Category.STORAGE);
        cases.forEach((label, kind) -> assertEquals(kind, DeviceIcons.category(WorldStation.storage(BASE, label),null,null,null)));
        var steam = WorldStation.gtMachine(BASE, "gt.recipe.macerator", "蒸汽研磨机", 1, 10,-1);
        var low = machine(steam.withExtraTag("gt:steam_bronze"), State.READY);
        var high = machine(steam.withExtraTag("gt:steam_hp"), State.READY);
        assertEquals(Category.STEAM, low.category());
        assertNotEquals("LV", low.tier());
        assertNotEquals(low.key(), high.key());
        assertEquals("LV", machine(steam,State.READY).tier());
    }

    @Test void doubleChestIsOneTargetSearchableByEitherHalfAndChecksReadablePartner() {
        var other = BASE.offset(1,0,0);
        var a = storage(BASE, other, null, false);
        var b = storage(other, BASE, null, true);
        var devices = DeviceCatalog.distinct(List.of(a,b,a));
        assertEquals(List.of(b), devices);
        var matches = DeviceCatalog.group(devices, true, false, Filter.ALL.search(BASE.toString()), null);
        assertSame(b, matches.find(BASE));
        assertSame(b, matches.find(other));
        assertTrue(DeviceAccess.canInspect(b,b.station(),BASE,null));
        assertFalse(DeviceAccess.canInspect(a,a.station(),other,null));
        assertFalse(DeviceAccess.canInspect(b,b.station(),null,null), "half removed while the drawer was open");
    }

    @Test void onlyKnownNetworkMirrorsCollapseAndStockUsesSelectedEntrancePermissions() {
        var second = BASE.up();
        var a = storage(BASE,null,BASE,true);
        var b = storage(second,null,BASE,true);
        var denied = storage(BASE.up(2),null,BASE,false);
        var unknown = storage(BASE.up(3),null,null,true);
        var distinct = storage(BASE.up(4),null,BASE.up(4),true);
        var groups = DeviceCatalog.group(List.of(a,b,denied,unknown,distinct),true,false,Filter.ALL,null);
        assertEquals(List.of(1,3,1), groups.tiles().stream().map(Group::count).toList());
        assertSame(unknown, groups.tiles().get(0).first());
        assertEquals(List.of(a, b, denied), groups.containing(BASE).members());
        assertTrue(List.of("3口", "3 in").contains(groups.containing(BASE).badge()));
        assertTrue(DeviceAccess.canInspect(b,b.station(),null,BASE));
        assertFalse(DeviceAccess.canInspect(b,b.station(),null,second),
                "a moved entrance must not expose its former peers");
        assertFalse(DeviceAccess.canInspect(denied,denied.station(),null,BASE));
        assertTrue(DeviceAccess.canInspect(unknown,unknown.station(),null,null));
    }
}
