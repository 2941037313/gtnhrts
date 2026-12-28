package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep.Status;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.ControllerStatus;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 外置进料箱不会经过直接投料的控制器窗口。首次送入物料前只读核对，不操作开关或仓室。 */
final class BlastFurnaceCheck {
    private final WorldStation station;
    private final WalkAndOpenAction walk;
    private final long since = System.nanoTime();
    private int wait;
    private String failure;

    BlastFurnaceCheck(WorldStation station, BlockPos3 input) {
        this.station = station;
        walk = new WalkAndOpenAction(station.pos, label(), input);
    }

    String label() { return zhEn("核对高炉控制器 ", "Checking blast furnace ") + station.pos; }
    String failure() { return failure; }
    void cancel(Minecraft mc) { walk.cancel(mc); }

    Status tick(Minecraft mc) {
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isPublicStationPermitted(station, feet))
            return fail(StationDiagnostics.restriction(station, StorageAccessConfig.get(), feet));
        if (wait == 0) {
            if (canReuse(mc, station, false)) return Status.DONE;
            Status status = walk.tick(mc);
            if (status == Status.FAILED) return fail(walk.getFailureReason());
            if (status != Status.DONE) return status;
        }
        if (++wait < 8) return Status.RUNNING;
        var window = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (window == null || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || !IdleOutputCleanup.matchesWindow(mc, window, station.pos))
            return fail(zhEn("无法核对控制器窗口", "Cannot verify controller window"));
        Integer errors = GtMachineInspector.controllerErrors(mc.theWorld, station.pos, since);
        if (errors == null && wait < 80) return Status.RUNNING;
        if (errors == null) return fail(zhEn("控制器状态未同步", "Controller status not synced"));
        if ((errors & ControllerStatus.STRUCTURE_ERROR) != 0)
            return fail(zhEn("高炉未成型", "Incomplete furnace"));
        if ((errors & ControllerStatus.MAINTENANCE_ERRORS) != 0)
            return fail(zhEn("高炉需要维护", "Furnace needs maintenance"));
        if (window instanceof com.cleanroommc.modularui.screen.ModularContainer gui) {
            var panel = gui.getSyncManager().getMainPSM();
            var power = panel == null ? null : panel.findSyncHandlerNullable("powerSwitch",
                    com.cleanroommc.modularui.value.sync.BooleanSyncValue.class);
            if (power != null && !power.getBoolValue()) {
                if (wait < 25) return Status.RUNNING;
                return fail(zhEn("高炉已关机", "Furnace switched off"));
            }
        }
        String problem = liveProblem(mc, station);
        if (!problem.isEmpty()) return fail(problem);
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        return Status.DONE;
    }

    private Status fail(String reason) {
        failure = reason + zhEn("，未投料 @", ", no input sent @") + station.pos;
        return Status.FAILED;
    }

    // GT 的开关随方块事件同步，结构/维护读数随当前控制器实例失效。没有已核对的进料路径时仍需读一次窗口。
    static boolean canReuse(Minecraft mc, WorldStation planned, boolean coveredFeed) {
        var p = planned.pos;
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return false;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                || tile.isInvalid() || !gt.isAllowedToWork() || gt.getMetaTileID() != planned.metaTileId) return false;
        Integer errors = GtMachineInspector.controllerErrors(mc.theWorld, p, System.nanoTime() - 300_000_000_000L);
        if (errors == null ? !coveredFeed : errors != 0) return false;
        var live = GtMachineInspector.inspectTileEntity(mc.theWorld, tile, p);
        if (live == null || live.inspectionFailed()
                || !StationDiagnostics.restriction(live, StorageAccessConfig.get(),
                InputOverrideHandler.getPlayerFeet(mc.thePlayer)).isEmpty()) return false;
        if (planned.blast != null) {
            return planned.sameBlastHardware(live) && !live.blast.blocked() && !Boolean.FALSE.equals(live.blast.formed());
        }
        return errors != null && planned.machineId.equals(live.machineId)
                && planned.inputBuses.equals(live.inputBuses) && planned.outputBuses.equals(live.outputBuses)
                && planned.inputHatches.equals(live.inputHatches) && planned.outputHatches.equals(live.outputHatches);
    }

    /** 直投和外置进料共用。新旧快照允许从未同步变为已成型，但硬件能力必须一致。 */
    static String liveProblem(Minecraft mc, WorldStation planned) {
        var p = planned.pos;
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return zhEn("高炉区块未加载", "Furnace chunk unloaded");
        var live = GtMachineInspector.inspectTileEntity(mc.theWorld, mc.theWorld.getTileEntity(p.x, p.y, p.z), p);
        if (live == null || live.blast == null) return zhEn("高炉控制器已变化", "Furnace controller changed");
        String reason = StationDiagnostics.restriction(live, StorageAccessConfig.get(), InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        if (!reason.isEmpty()) return reason;
        if (!Boolean.TRUE.equals(live.blast.formed())) return live.blast.description();
        return planned.sameBlastHardware(live) ? "" : zhEn("高炉仓室、供电或炉温已变化，请重新规划",
                "Furnace ports, power or heat changed. Replan");
    }
}
