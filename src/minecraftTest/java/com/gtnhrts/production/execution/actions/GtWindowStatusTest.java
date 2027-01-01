package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.IntSyncValue;
import com.gtnhrts.production.execution.TaskReport;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.MachineReading;
import gregtech.api.recipe.check.CheckRecipeResult;
import io.netty.buffer.Unpooled;
import gregtech.api.recipe.check.ResultInsufficientPower;
import gregtech.api.recipe.check.ResultInsufficientVoltage;
import net.minecraft.network.PacketBuffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GtWindowStatusTest {
    private MachineReading reading(long at, boolean lamp, int ticks) {
        return new MachineReading(MachineReading.Source.WAILA, at,
                new MachineReading.Work(lamp, true, ticks, 100, false, false, false),
                new MachineReading.Power(null, null, null),
                new MachineReading.Structure(false, false, null, null),
                java.util.List.of(), java.util.List.of(), java.util.List.of());
    }

    @Test void freshProgressAndTwoIdleReadingsResolveDelayedLampWithoutTrustingStaleOrConflictingData() {
        var first = reading(1000, false, 1);
        var second = reading(1250, false, 2);
        assertTrue(new MachineReading.Sample(second, first, false).processing(1300, false));
        assertTrue(new MachineReading.Sample(first, null, false).processing(1300, true));
        var idle = reading(1500, false, 0);
        assertFalse(new MachineReading.Sample(idle, second, false).processing(1550, true));
        assertTrue(new MachineReading.Sample(idle, second, true).processing(1550, true));
        assertTrue(new MachineReading.Sample(idle, second, false).processing(5000, true));
    }

    private final BlockPos3 pos = new BlockPos3(0, 0, 0);
    private final WorldStation station = WorldStation.gtMachine(pos, "gt.recipe.lathe", "Lathe", 2, 1, -1);

    @Test void realModularCallbacksDistinguishDefaultsZeroAndAnotherWindow() throws Exception {
        var sync = com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync.remote(
                pos, "machine", "errorID", "wrench", "powerSwitch");
        var gui = mock(ModularContainer.class, RETURNS_DEEP_STUBS);
        when(gui.getGuiData()).thenReturn(mock(gregtech.api.modularui2.ProxiedMteGui.ProxiedMteGuiData.class));
        var panel = gui.getSyncManager().getMainPSM();
        var machine = new BooleanSyncValue(() -> false, b -> {});
        var wrench = new BooleanSyncValue(() -> false, b -> {});
        doReturn(wrench).when(panel).findSyncHandlerNullable("wrench");
        var errors = new IntSyncValue(() -> 0, i -> {});
        var power = new BooleanSyncValue(() -> false, b -> {});
        doReturn(machine).when(panel).findSyncHandlerNullable("machine");
        doReturn(errors).when(panel).findSyncHandlerNullable("errorID");
        doReturn(power).when(panel).findSyncHandlerNullable("powerSwitch");
        sync.attempt.beginUse();
        sync.attempt.endUse();
        sync.attempt.observe("machine", gui, true);
        var status = GtWindowStatus.read(sync, gui, station, null);
        assertNull(status.formed());
        assertNull(status.enabled());
        assertTrue(status.waiting(25));
        PacketBuffer packet = new PacketBuffer(Unpooled.buffer());
        packet.writeBoolean(true);
        machine.readOnClient(0, packet);
        status = GtWindowStatus.read(sync, gui, station, null);
        assertEquals(true, status.formed());
        assertNull(status.errors());
        assertFalse(status.waiting(25));
        assertTrue(status.problem().isEmpty());
        assertNull(sync.received(mock(ModularContainer.class), "machine"));
        packet.writeBoolean(false);
        wrench.readOnClient(0, packet);
        var fault = GtWindowStatus.read(sync, gui, station, null);
        assertEquals(1, fault.errors());
        assertTrue(fault.problem().isEmpty());
        assertTrue(fault.repairConfirmed(sync, gui));
        assertFalse(fault.repairConfirmed(sync, mock(ModularContainer.class)));
        packet.writeByte(0);
        errors.readOnClient(0, packet);
        assertFalse(fault.repairConfirmed(sync, gui));
        assertEquals(0, GtWindowStatus.read(sync, gui, station, null).errors());
        packet.writeBoolean(false);
        power.readOnClient(0, packet);
        assertFalse(GtWindowStatus.read(sync, gui, station, null).problem().isEmpty());
        packet.writeBoolean(false);
        machine.readOnClient(0, packet);
        assertEquals(false, GtWindowStatus.read(sync, gui, station, null).formed());
        packet.release();
    }

    @Test void wailaHasProblemsIsNotSixBrokenTools() {
        var sync = mock(com.gtnhrts.building.projection.BlueprintMachineConfig.InitialSync.class);
        var window = mock(ModularContainer.class);
        var live = mock(com.gtnhrts.world.MachineReading.class, RETURNS_DEEP_STUBS);
        when(live.structure().maintenance()).thenReturn(true);
        when(live.structure().incomplete()).thenReturn(false);
        when(live.work().allowed()).thenReturn(true);
        var report = GtWindowStatus.read(sync, window, station, live);
        assertNull(report.errors());
        assertEquals("", report.problem());
        assertFalse(report.repairConfirmed(sync, window));
    }

    private String report(Class<? extends CheckRecipeResult> type) throws ReflectiveOperationException {
        var constructor = type.getDeclaredConstructor(long.class);
        constructor.setAccessible(true);
        return GtWindowStatus.recipeReport(constructor.newInstance(8192L), station);
    }

    @Test void recipeResultIsOnlyAttributedAfterLoadingAndVoltageIsNotAmperage() throws Exception {
        String voltage = report(ResultInsufficientVoltage.class);
        assertTrue(voltage.contains("IV") && voltage.contains("MV") && voltage.contains("8192 V"));
        String power = report(ResultInsufficientPower.class);
        assertTrue(power.contains("8192 EU/t"));
        assertFalse(power.contains("IV"));
        var stale = new GtWindowStatus(true, 0, true, false, "", "power_loss", voltage, "");
        assertTrue(stale.problem().isEmpty());
        assertEquals(stale.afterLoad(null), stale.afterLoad(voltage));
        assertNotEquals(stale.afterLoad(""), stale.afterLoad(voltage));
        String prefix = "电力高炉 @" + pos + " · ";
        var changed = TaskReport.problem(TaskReport.State.HELD, "", "", prefix + stale.afterLoad(""), "");
        assertTrue(changed.advice().contains("IV") && changed.advice().contains("MV"), changed::advice);
        var old = TaskReport.problem(TaskReport.State.HELD, "", "", prefix + stale.afterLoad(voltage), "");
        assertFalse(old.advice().contains("IV"), old::advice);
        var watts = TaskReport.problem(TaskReport.State.HELD, "", "", prefix + power, "");
        assertTrue(watts.advice().contains("8192 EU/t") && !watts.advice().contains("IV"), watts::advice);
    }
}
