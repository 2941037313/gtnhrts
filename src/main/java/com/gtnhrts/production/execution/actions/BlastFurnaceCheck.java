package com.gtnhrts.production.execution.actions;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.actions.IExecutionStep.Status;
import com.gtnhrts.production.execution.actions.IExecutionStep.PreLoadFailure;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.gtnhrts.world.BlockPos3;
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
    private final BlockPos3 hint;
    private final boolean diagnosing;
    private WalkAndOpenAction walk;
    private MultiblockWindow window;
    private int wait, retries;
    private int previousProgress = -1, previousMax;
    private boolean advanced;
    private String failure;

    BlastFurnaceCheck(ActiveMachineRun run, WorldStation station, BlockPos3 hint, boolean diagnosing) {
        this.run = run;
        this.station = station;
        this.hint = hint;
        this.diagnosing = diagnosing;
    }

    String label() { return zhEn("核对控制器 ", "Checking controller ") + station.pos; }
    String failure() { return failure; }
    private PreLoadFailure failureKind = PreLoadFailure.MACHINE;
    PreLoadFailure failureKind() { return failureKind; }
    private boolean specific;
    boolean specific() { return specific; }
    void cancel(Minecraft mc) {
        if (walk == null) return;
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (open != null && walk.ownsMachineWindow(open) && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                && mc.thePlayer.inventory.getItemStack() == null)
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (window == null) walk.cancel(mc);
    }

    Status tick(Minecraft mc) {
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        if (!StorageAccessConfig.get().isPublicStationPermitted(station, feet))
            return fail(StationDiagnostics.restriction(station, StorageAccessConfig.get(), feet));
        if (walk == null) {
            if (!diagnosing && retries == 0 && canReuse(mc, station)) return Status.DONE;
            walk = WalkAndOpenAction.controller(station.pos, label(), hint);
            walk.delegateWindowClosingToSession();
            walk.preferWalkExit();
        }
        if (window == null) {
            Status status = walk.tick(mc);
            if (status == Status.FAILED) {
                if (!walk.failedBeforeOpen()) return retry(mc, walk.getFailureReason());
                failureKind = PreLoadFailure.NO_PATH;
                return fail(walk.getFailureReason());
            }
            if (status != Status.DONE) return status;
            window = MultiblockWindow.capture(mc, station.pos, null, java.util.List.of(station));
        }
        if (window == null || !window.valid(mc) || !walk.ownsMachineWindow(window.container()))
            return retry(mc, windowProblem(mc, station));
        var report = GtWindowStatus.read(walk.readings(), window.container(), station, GtWindowStatus.live(station));
        if (diagnosing && walk.readings().received(window.container(), "progressTime") instanceof Number time
                && walk.readings().received(window.container(), "maxProgressTime") instanceof Number max) {
            advanced |= previousProgress >= 0 && previousProgress < time.intValue()
                    && time.intValue() <= max.intValue() && previousMax == max.intValue();
            previousProgress = time.intValue();
            previousMax = max.intValue();
        }
        if (report.waiting(++wait)) return Status.RUNNING;
        com.gtnhrts.FailureLog.event(label() + " #" + window.number() + " " + report.detail());
        String problem = report.problem(station);
        String previous = run.priorRecipeReports.get(station.pos);
        if (!problem.isEmpty() || diagnosing && report.changedResult(previous)) {
            specific = true;
            return fail(problem.isEmpty() ? report.afterLoad(previous) : problem);
        }
        if (diagnosing && (advanced || run.progressing())) {
            run.recordMachineProgress();
            run.emptyCollectVisits = 0;
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        }
        String conflict = report.switchConflict(window);
        if (!conflict.isEmpty()) return retry(mc, conflict);
        if (report.formed() == null) return retry(mc, missing(walk, window));
        // machineActive 仅表示有加工周期。上层还会回原输出口再验一次。
        if (diagnosing) return fail(report.afterLoad(previous));
        var issue = liveProblem(mc, station);
        if (issue != null) return issue.unread() ? retry(mc, issue.reason()) : fail(issue.reason());
        if (!run.loadedOnce) run.priorRecipeReports.put(station.pos, report.result());
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        return Status.DONE;
    }

    private Status retry(Minecraft mc, String reason) {
        if (retries++ > 0 || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || mc.thePlayer.inventory.getItemStack() != null) {
            failureKind = PreLoadFailure.UNREAD;
            return fail(reason);
        }
        cancel(mc);
        walk = null;
        window = null;
        wait = 0;
        previousProgress = -1;
        advanced = false;
        return Status.RUNNING;
    }

    private Status fail(String reason) {
        failure = station.displayName + " @" + station.pos + " · " + reason
                + (run.hasUntouchedInputs() ? zhEn("，未投料", ", no input sent")
                : zhEn("，已保留原机记录 ", ". Original machine retained ") + run.collectedOutput + "/" + run.expectedHarvest());
        return Status.FAILED;
    }

    static String windowProblem(Minecraft mc, WorldStation station) {
        var p = station.pos;
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return zhEn("控制器区块未加载，请靠近", "Controller chunk unloaded. Move closer");
        var open = HeadlessContainerHelper.getOpenServerContainer(mc);
        return open == null ? zhEn("控制器窗口已关闭", "Controller window closed")
                : zhEn("控制器窗口或方块不匹配 ", "Controller window or block mismatch ")
                + open.getClass().getSimpleName() + "#" + open.windowId;
    }

    static String missing(WalkAndOpenAction walk, MultiblockWindow window) {
        var gui = window.container();
        String fields = walk.readings().diagnostic(gui);
        com.gtnhrts.FailureLog.event("GT @" + window.pos() + " " + gui.getClass().getName() + "#" + window.number() + " " + fields);
        return (!walk.readings().recognizes(gui, "machine") && !walk.readings().recognizes(gui, "errorID") ? zhEn("未识别控制器状态控件 ", "Unrecognized controller controls ")
                : zhEn("窗口已开，未收到成型或错误码读数 ", "Window open, no structure or error reading "))
                + gui.getClass().getSimpleName() + "#" + window.number();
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
