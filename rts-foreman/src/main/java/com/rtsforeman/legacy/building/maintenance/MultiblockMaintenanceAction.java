package com.rtsforeman.legacy.building.maintenance;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.api.Rotation;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import com.rtsforeman.legacy.production.execution.actions.MultiblockProcessAction;
import com.rtsforeman.legacy.production.execution.actions.WalkAndOpenAction;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.ControllerStatus;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;

/**
 * S5 P2：可复用的 GT 多方块维护控制器动作（由 TaskManager 在空闲时串行持有）。
 *
 * <ul>
 *   <li>{@link Mode#PROBE}：走到控制器 → 打开 GUI → 等待 errorID 同步 → 读取 powerSwitch →
 *       回调 {@link MaintenanceService#recordControllerProbe} → 关窗结束。</li>
 *   <li>{@link Mode#REPAIR}：先做一次同样的探测；若已确诊维护仓故障（维护位非 0、结构位为 0、
 *       {@link GtMachineInspector#doesMultiblockNeedMaintenance} 为真）且手上有工具箱/胶带，
 *       走到维护仓正面右键一次（最多一次），再回控制器重新打开 GUI 核对 errorID 是否清零。</li>
 * </ul>
 *
 * <p>只走位 / 开窗 / 右键，不做任何结构搭建；结构位非 0 时绝不消耗工具。所有“没读到 / 没确认”
 * 都返回 FAILED 或 UNKNOWN，绝不假设成功。若在维护动作期间有生产/建设任务启动，TaskManager 会
 * 通过 {@code stopAll} 调用 {@link #cancel(Minecraft)} 让路。</p>
 */
public final class MultiblockMaintenanceAction implements IExecutionStep {
    public enum Mode {
        PROBE,
        REPAIR
    }

    private enum Phase {
        INIT,
        OPENING,
        READING,
        WALKING_HATCH,
        CLICK_HATCH,
        DONE,
        FAILED
    }

    /** 单次维护动作的总 tick 上限（约 2 分钟），避免任何情况下长期占用玩家控制。 */
    public static final int MAX_AGE_TICKS = 2400;
    /** 维修确认窗口最多重走维护仓的次数（避免导航/同步问题导致无限循环）。 */
    private static final int MAX_REPAIR_WALKS = 2;

    private final String watchId;
    private final BlockPos3 controllerPos;
    private final String displayName;
    private final Mode mode;

    private Phase phase = Phase.INIT;
    private WalkAndOpenAction openAction;
    private long controllerSince;
    private int readTicks;
    private int ageTicks;
    private int errors = -1;
    private Boolean powerSwitchOn;
    private boolean probeRecorded;
    private BlockPos3 hatchPos;
    private int waitTicks;
    private int repairClicks;
    private boolean postRepair;
    private boolean repairConfirmed;
    private int repairWalks;
    private boolean rerouted;
    private String failureReason = "";
    private String statusText = "维护动作准备中";

    public MultiblockMaintenanceAction(String watchId, BlockPos3 controllerPos, String displayName, Mode mode) {
        this.watchId = watchId == null ? "" : watchId;
        this.controllerPos = controllerPos;
        this.displayName = displayName == null || displayName.isEmpty() ? "多方块控制器" : displayName;
        this.mode = mode == null ? Mode.PROBE : mode;
    }

    public String getWatchId() {
        return watchId;
    }

    public Mode getMode() {
        return mode;
    }

    public BlockPos3 getControllerPos() {
        return controllerPos;
    }

    /** 最近一次从控制器 GUI 同步到的 errorID；{@code -1} 表示本次动作没读到。 */
    public int getErrors() {
        return errors;
    }

    /** 最近一次从控制器 GUI 的 {@code powerSwitch} 读到的开关值；{@code null} = 不适用 / 没读到。 */
    public Boolean getPowerSwitchOn() {
        return powerSwitchOn;
    }

    /** REPAIR 动作是否在重新打开控制器后确认 errorID 已清零。 */
    public boolean isRepairConfirmed() {
        return repairConfirmed;
    }

    /** 是否真的对维护仓右键过（用于历史/告警文案区分“没花工具就失败”）。 */
    public boolean wasRepairClicked() {
        return repairClicks > 0;
    }

    public int getRepairClicks() {
        return repairClicks;
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            fail("玩家不在世界中");
            return Status.FAILED;
        }
        if (controllerPos == null) {
            fail("维护目标缺少控制器坐标");
            return Status.FAILED;
        }
        if (++ageTicks > MAX_AGE_TICKS) {
            fail("维护动作超时（" + MAX_AGE_TICKS + " tick）");
            return Status.FAILED;
        }
        try {
            return tickInternal(mc);
        } catch (Throwable t) {
            fail("维护动作异常: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            GtnhRtsMod.LOG.warn("[Maintenance] {} action for {} failed: {}", mode, controllerPos, t.toString());
            return Status.FAILED;
        }
    }

    private Status tickInternal(Minecraft mc) {
        switch (phase) {
            case INIT:
                // 保留 postRepair：维修后回控制器核对时，重新打开后必须走“确认”分支，绝不再次右键。
                return beginOpenController(mc, postRepair);
            case OPENING: {
                Status st = openAction.tick(mc);
                if (st == Status.FAILED) {
                    fail("无法打开控制器界面: " + openAction.getFailureReason());
                    return Status.FAILED;
                }
                if (st != Status.DONE) return Status.RUNNING;
                readTicks = 0;
                phase = Phase.READING;
                statusText = "等待控制器同步 errorID 与开关状态";
                return Status.RUNNING;
            }
            case READING:
                return tickReading(mc);
            case WALKING_HATCH:
                return tickWalkingToHatch(mc);
            case CLICK_HATCH:
                return tickClickingHatch(mc);
            case DONE:
                return Status.DONE;
            case FAILED:
            default:
                return Status.FAILED;
        }
    }

    private Status beginOpenController(Minecraft mc, boolean post) {
        if (!(mc.theWorld.getTileEntity(controllerPos.x, controllerPos.y, controllerPos.z)
                instanceof IGregTechTileEntity gt)
                || !(gt.getMetaTileEntity() instanceof MTEMultiBlockBase)) {
            fail("目标不是 GT 多方块控制器 @" + controllerPos);
            return Status.FAILED;
        }
        controllerSince = System.nanoTime();
        probeRecorded = false;
        postRepair = post;
        openAction = new WalkAndOpenAction(controllerPos, displayName + "（维护探测）");
        phase = Phase.OPENING;
        readTicks = 0;
        statusText = "前往控制器并打开界面 @" + controllerPos;
        return Status.RUNNING;
    }

    private Status tickReading(Minecraft mc) {
        Container window = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (window == null || !matchesControllerWindow(mc, window)) {
            fail("控制器窗口已关闭或不是目标控制器");
            return Status.FAILED;
        }
        Integer synced = GtMachineInspector.controllerErrors(mc.theWorld, controllerPos, controllerSince);
        readTicks++;
        if (readTicks < 8 || (synced == null && readTicks < 80)) return Status.RUNNING;
        if (synced == null) {
            fail("控制器状态未同步（80 tick 超时），不把旧值当读数");
            return Status.FAILED;
        }

        Boolean switchOn = null;
        if (window instanceof ModularContainer gui) {
            try {
                var panel = gui.getSyncManager().getMainPSM();
                var power = panel == null ? null : panel.findSyncHandlerNullable("powerSwitch",
                        BooleanSyncValue.class);
                if (power != null) switchOn = power.getBoolValue();
            } catch (Throwable ignored) {
            }
        }
        // 与 MultiblockProcessAction.VERIFY_CONTROLLER 一致：false 可能只是打开瞬间的未同步值。
        if (Boolean.FALSE.equals(switchOn) && readTicks < 25) return Status.RUNNING;

        errors = synced;
        powerSwitchOn = switchOn;
        if (!probeRecorded) {
            probeRecorded = true;
            try {
                MaintenanceService.get().recordControllerProbe(watchId, errors, switchOn,
                        System.currentTimeMillis());
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[Maintenance] recordControllerProbe failed for {}: {}", watchId, t.toString());
            }
        }

        if (mode == Mode.PROBE) {
            closeWindow(mc);
            statusText = "控制器探测完成 errorID=0x" + Integer.toHexString(errors)
                    + (switchOn == null ? " powerSwitch=?" : " powerSwitch=" + switchOn);
            phase = Phase.DONE;
            return Status.DONE;
        }

        if (postRepair) {
            if (errors == 0) {
                repairConfirmed = true;
                closeWindow(mc);
                statusText = "维修已确认：控制器 errorID 已清零";
                phase = Phase.DONE;
                return Status.DONE;
            }
            closeWindow(mc);
            fail("维修后控制器仍报告错误 errorID=0x" + Integer.toHexString(errors));
            return Status.FAILED;
        }

        if (errors == 0) {
            repairConfirmed = true;
            closeWindow(mc);
            statusText = "控制器已无错误，无需维修";
            phase = Phase.DONE;
            return Status.DONE;
        }
        if ((errors & ControllerStatus.STRUCTURE_ERROR) != 0) {
            closeWindow(mc);
            fail("多方块结构未成型，未维修（errorID=0x" + Integer.toHexString(errors) + "）");
            return Status.FAILED;
        }
        if ((errors & ControllerStatus.MAINTENANCE_ERRORS) == 0) {
            closeWindow(mc);
            fail("控制器错误不是维护仓故障，未维修（errorID=0x" + Integer.toHexString(errors) + "）");
            return Status.FAILED;
        }

        TileEntity te = mc.theWorld.getTileEntity(controllerPos.x, controllerPos.y, controllerPos.z);
        WorldStation live = MaintenanceInspector.liveStation(mc.theWorld, te, controllerPos);
        BlockPos3 hatch = live == null ? null : live.getMaintenanceHatchPos();
        if (hatch == null
                || !GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, controllerPos, hatch)) {
            closeWindow(mc);
            fail("维护仓不可用或控制器未确认需要维修，未消耗工具");
            return Status.FAILED;
        }
        if (MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc) < 0) {
            closeWindow(mc);
            fail("缺少可用的维护工具箱或胶带，未维修");
            return Status.FAILED;
        }
        if (repairWalks >= MAX_REPAIR_WALKS) {
            closeWindow(mc);
            fail("维护仓确认窗口多次过期，放弃本次维修");
            return Status.FAILED;
        }
        repairWalks++;
        hatchPos = hatch;
        rerouted = false;
        waitTicks = 0;
        closeWindow(mc);
        phase = Phase.WALKING_HATCH;
        statusText = "前往维护仓 @" + hatch;
        NavigationEngine.get().setGoalAndPath(Goals.near(hatch.x, hatch.y, hatch.z, 2));
        return Status.RUNNING;
    }

    private Status tickWalkingToHatch(Minecraft mc) {
        if (hatchPos == null) {
            fail("维护仓坐标丢失");
            return Status.FAILED;
        }
        if (!GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, controllerPos, hatchPos)) {
            closeWindow(mc);
            probeRecorded = false;
            postRepair = false;
            phase = Phase.INIT;
            statusText = "维护确认窗口已过期，回控制器重新核对";
            return Status.RUNNING;
        }
        if (MultiblockProcessAction.isWithinMaintenanceReach(mc, hatchPos)) {
            NavigationEngine.get().cancel();
            waitTicks = 0;
            phase = Phase.CLICK_HATCH;
            statusText = "到达维护仓，准备使用工具箱/胶带";
            return Status.RUNNING;
        }
        NavigationEngine.State st = NavigationEngine.get().getState();
        if (st == NavigationEngine.State.ARRIVED || st == NavigationEngine.State.IDLE
                || st == NavigationEngine.State.FAILED) {
            if (MultiblockProcessAction.isWithinMaintenanceReach(mc, hatchPos)) {
                NavigationEngine.get().cancel();
                waitTicks = 0;
                phase = Phase.CLICK_HATCH;
                return Status.RUNNING;
            }
            if (!rerouted) {
                rerouted = true;
                NavigationEngine.get().setGoalAndPath(Goals.near(hatchPos.x, hatchPos.y, hatchPos.z, 2));
                return Status.RUNNING;
            }
            fail("无法到达维护仓 @" + hatchPos + ": " + NavigationEngine.get().getLastFailureReason());
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    private Status tickClickingHatch(Minecraft mc) {
        if (hatchPos == null) {
            fail("维护仓坐标丢失");
            return Status.FAILED;
        }
        if (!GtMachineInspector.doesMultiblockNeedMaintenance(mc.theWorld, controllerPos, hatchPos)) {
            closeWindow(mc);
            probeRecorded = false;
            postRepair = false;
            phase = Phase.INIT;
            statusText = "维护确认窗口已过期，回控制器重新核对";
            return Status.RUNNING;
        }
        if (waitTicks > 0) {
            waitTicks--;
            return Status.RUNNING;
        }
        if (repairClicks >= 1) {
            // 只有一次机会；无论成功与否都重新打开控制器读取 fresh errorID，不盲点第二次。
            closeWindow(mc);
            probeRecorded = false;
            postRepair = true;
            phase = Phase.INIT;
            statusText = "回控制器确认维修结果";
            return Status.RUNNING;
        }
        int slot = MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc);
        if (slot < 0) {
            fail("缺少可用的维护工具箱或胶带，未维修");
            return Status.FAILED;
        }
        if (slot >= 9) {
            int hb = 8;
            for (int i = 8; i >= 0; i--) {
                if (mc.thePlayer.inventory.mainInventory[i] == null) {
                    hb = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, hb);
            waitTicks = 3;
            return Status.RUNNING;
        }

        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        ForgeDirection front = ForgeDirection.NORTH;
        TileEntity hatchTile = mc.theWorld.getTileEntity(hatchPos.x, hatchPos.y, hatchPos.z);
        if (hatchTile instanceof IGregTechTileEntity gt) {
            ForgeDirection f = gt.getFrontFacing();
            if (f != null && f != ForgeDirection.UNKNOWN) front = f;
        }
        Vec3 hitVec = Vec3.createVectorHelper(
                hatchPos.x + 0.5 + front.offsetX * 0.5,
                hatchPos.y + 0.5 + front.offsetY * 0.5,
                hatchPos.z + 0.5 + front.offsetZ * 0.5);
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                hitVec.xCoord, hitVec.yCoord, hitVec.zCoord);
        NavigationEngine.get().input().faceInteraction(mc.thePlayer, rot);
        if (mc.getNetHandler() != null) {
            mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                    rot.yaw, rot.pitch, mc.thePlayer.onGround));
        }
        ItemStack held = mc.thePlayer.getCurrentEquippedItem();
        boolean ok = mc.playerController.onPlayerRightClick(
                mc.thePlayer, mc.theWorld, held,
                hatchPos.x, hatchPos.y, hatchPos.z, front.ordinal(), hitVec);
        if (ok) mc.thePlayer.swingItem();
        repairClicks++;
        waitTicks = 5;
        GtnhRtsMod.LOG.info("[Maintenance] Applied {} to Maintenance Hatch @{} face={} (ok={})",
                held != null ? held.getDisplayName() : "?", hatchPos, front, ok);
        return Status.RUNNING;
    }

    /** 与 IdleOutputCleanup.matchesWindow 同口径：ModularUI 的 PosGuiData 必须指向目标控制器（覆盖板界面除外）。 */
    private boolean matchesControllerWindow(Minecraft mc, Container open) {
        if (open == null) return false;
        if (!(open instanceof ModularContainer mui) || !(mui.getGuiData() instanceof PosGuiData data)) return true;
        return !(data instanceof gregtech.api.modularui2.CoverGuiData) && data.getTileEntity() != null
                && data.getTileEntity() == mc.theWorld.getTileEntity(controllerPos.x, controllerPos.y, controllerPos.z);
    }

    private void closeWindow(Minecraft mc) {
        try {
            NavigationEngine.get().cancel();
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        } catch (Throwable ignored) {
        }
    }

    private void fail(String reason) {
        failureReason = reason == null ? "维护动作失败" : reason;
        statusText = failureReason;
        phase = Phase.FAILED;
    }

    @Override
    public String getStatusText() {
        return statusText;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public String diagnosticDetail() {
        return "维护 " + mode + " @" + controllerPos + " phase=" + phase + " readTicks=" + readTicks
                + " errors=" + (errors < 0 ? "?" : "0x" + Integer.toHexString(errors))
                + " powerSwitch=" + powerSwitchOn + " clicks=" + repairClicks + " walks=" + repairWalks
                + (failureReason.isEmpty() ? "" : " reason=" + failureReason);
    }

    @Override
    public void cancel(Minecraft mc) {
        try {
            NavigationEngine.get().cancel();
            HeadlessContainerHelper.suppressLateAutoContainerOpens(1500L);
            HeadlessContainerHelper.closeServerContainerSafely(mc);
        } catch (Throwable ignored) {
        }
    }
}
