package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.world.RemoteMteGuiProbe;
import com.gtnhrts.production.execution.actions.IExecutionStep.Status;
import com.gtnhrts.production.execution.actions.IExecutionStep.PreLoadFailure;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 外接进料前及投料后长期无产出时的只读检查。直投的维护动作另由主流程执行。 */
final class BlastFurnaceCheck {
    private final WorldStation station;
    private final ActiveMachineRun run;
    private final boolean diagnosing;
    private RemoteMteGuiProbe.Read query;
    private int ticks;
    private GtWindowStatus report;
    private MultiblockWindow repair;
    private String failure;

    BlastFurnaceCheck(ActiveMachineRun run, WorldStation station, boolean diagnosing) {
        this.run = run;
        this.station = station;
        this.diagnosing = diagnosing;
    }

    String label() { return zhEn("核对控制器 ", "Checking controller ") + station.pos; }
    String failure() { return failure; }
    private PreLoadFailure failureKind = PreLoadFailure.MACHINE;
    PreLoadFailure failureKind() { return failureKind; }
    private boolean specific;
    boolean specific() { return specific; }
    void cancel(Minecraft mc) {
        if (query != null) query.cancel();
    }

    MultiblockWindow repairWindow() { return repair; }
    String detail() { return report == null ? "" : report.detail(); }

    Status tick(Minecraft mc) {
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isPublicStationPermitted(station, feet))
            return fail(StationDiagnostics.restriction(station, StorageAccessConfig.get(), feet));
        var live = GtWindowStatus.live(station);
        var pos = station.pos;
        if (query == null) {
            if (!diagnosing && !com.gtnhrts.production.recipe.RecipeStep.requiresControllerItem(run.stage.recipe.machineId)
                    && canReuse(mc, station)) return Status.DONE;
            if (++ticks < 8 && live == null) return Status.RUNNING;
            query = new RemoteMteGuiProbe.Read(pos, "powerSwitch", "machine", "errorID",
                    "structureErrors", "machineActive", "progressTime", "maxProgressTime", "wasShutdown",
                    "shutdownReason", "checkRecipeResult", "wrench", "screwdriver", "softMallet",
                    "hardHammer", "solderingTool", "crowbar");
        }
        if (query.pending(mc, (sync, open) -> {
            report = GtWindowStatus.read(sync, open, station, GtWindowStatus.live(station));
            if (!diagnosing && report.repairConfirmed(sync, open))
                repair = MultiblockWindow.maintenance(mc, station, open);
        })) return Status.RUNNING;
        if (report == null) {
            Boolean formed = live != null && live.structure() != null && live.structure().incomplete() != null
                    ? Boolean.valueOf(!live.structure().incomplete()) : null;
            report = new GtWindowStatus(formed, null, live == null ? null : live.work().allowed(),
                    live != null && Boolean.TRUE.equals(live.work().active()), "", "", null,
                    live == null ? "no controller reply" : live.source().name());
        }
        com.gtnhrts.FailureLog.event(label() + " " + report.detail());
        var problem = report.problem(station);
        if (diagnosing && run.progressing()) {
            run.recordMachineProgress();
            run.emptyCollectVisits = 0;
            return Status.DONE;
        }
        if (diagnosing && problem.isEmpty() && live != null) {
            problem = GtWindowStatus.interruption(live.work());
            if (problem.isEmpty() && Boolean.TRUE.equals(live.work().stuttering()))
                problem = zhEn("GT 报告加工断续，请检查供能", "GT reports stuttering. Check energy supply");
        }
        String previous = run.priorRecipeReports.get(pos);
        if (!problem.isEmpty() || diagnosing && report.changedResult(previous)) {
            specific = true;
            return fail(problem.isEmpty() ? report.afterLoad(previous) : problem);
        }
        if (diagnosing) {
            if (!report.active()) {
                String output = run.pendingOutputHint();
                return fail(output.isEmpty() ? report.afterLoad(previous) : output);
            }
            run.recordMachineProgress();
            run.emptyCollectVisits = 0;
            return Status.DONE;
        }
        if (station.blast != null) {
            var issue = liveProblem(mc, station);
            if (issue != null && !issue.unread()) return fail(issue.reason());
        }
        if (!run.loadedOnce) run.priorRecipeReports.put(pos, report.result());
        return Status.DONE;
    }

    private Status fail(String reason) {
        failure = station.displayName + " @" + station.pos + " · " + reason
                + (run.hasUntouchedInputs() ? zhEn("，未投料", ", no input sent")
                : zhEn("，已保留原机记录 ", ". Original machine retained ") + run.collectedOutput + "/" + run.expectedHarvest());
        return Status.FAILED;
    }

    // 共用进料端不代表共用控制器。只复用本机近期确认的成型、维护和开关状态。
    static boolean canReuse(Minecraft mc, WorldStation planned) {
        var p = planned.pos;
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return false;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity gt)
                || tile.isInvalid() || !gt.isAllowedToWork() || gt.getMetaTileID() != planned.metaTileId) return false;
        var sample = GtWindowStatus.live(planned);
        if (sample == null || sample.structure() == null || !Boolean.TRUE.equals(sample.work().allowed()) || sample.interrupted()
                || !Boolean.FALSE.equals(sample.structure().incomplete())
                || !Boolean.FALSE.equals(sample.structure().maintenance())) return false;
        var live = GtMachineInspector.inspectTileEntity(mc.theWorld, tile, p);
        if (live == null || live.inspectionFailed()
                || !StationDiagnostics.restriction(live, StorageAccessConfig.get(),
                InputOverrideHandler.getPlayerFeet(mc.thePlayer)).isEmpty()) return false;
        if (planned.blast != null) {
            return planned.sameBlastHardware(live) && !live.blast.blocked() && !Boolean.FALSE.equals(live.blast.formed());
        }
        return planned.machineId.equals(live.machineId)
                && planned.inputBuses.equals(live.inputBuses) && planned.outputBuses.equals(live.outputBuses)
                && planned.inputHatches.equals(live.inputHatches) && planned.outputHatches.equals(live.outputHatches);
    }

    /** 直投和外置进料共用。新旧快照允许从未同步变为已成型，但硬件能力必须一致。 */
    record Issue(String reason, boolean unread) {}

    static Issue liveProblem(Minecraft mc, WorldStation planned) {
        var p = planned.pos;
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return new Issue(zhEn("高炉区块未加载", "Furnace chunk unloaded"), true);
        var live = GtMachineInspector.inspectFormedController(mc.theWorld, p);
        if (live == null) return new Issue(zhEn("无法重读高炉控制器和仓室", "Cannot rescan furnace and hatches"), true);
        if (live.blast == null) return new Issue(zhEn("高炉控制器已变化", "Furnace controller changed"), false);
        String reason = StationDiagnostics.restriction(live, StorageAccessConfig.get(), InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        if (!reason.isEmpty()) return new Issue(reason, false);
        if (live.blast.blocked() || Boolean.FALSE.equals(live.blast.formed())) return new Issue(live.blast.description(), false);
        return planned.sameBlastHardware(live) ? null : new Issue(zhEn("高炉仓室、供电或炉温已变化，请重新规划",
                "Furnace ports, power or heat changed. Replan"), false);
    }
}
