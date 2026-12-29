package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.building.projection.BlueprintMachineConfig;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;

/** 按 GT 交互规则校准两面，再设置机器。每次修改后重新打开界面，以服务端回读值为准。 */
public final class BlueprintMachineAction implements IExecutionStep {
    private final GhostProjection target;
    private WalkAndOpenAction open;
    private boolean verifying;
    private int waitTicks;
    private int frontAttempts;
    private int outputAttempts;
    private String reason = "";

    public BlueprintMachineAction(GhostProjection target) {
        this.target = target;
        open = WalkAndOpenAction.blueprintMachine(target.pos, target.itemKey.displayName);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            reason = "设置机器时已退出世界";
            return Status.FAILED;
        }
        if (waitTicks > 0) {
            if (--waitTicks == 0) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                open = WalkAndOpenAction.blueprintMachine(target.pos, target.itemKey.displayName);
            }
            return Status.RUNNING;
        }
        Status state = open.tick(mc);
        if (state == Status.FAILED) return fail(mc, open.getFailureReason());
        if (state != Status.DONE) return state;
        if (!ProjectionManager.matchesWorldBlock(mc.theWorld, target.pos, target.prototype)) {
            return fail(mc, "蓝图机器已变化");
        }
        TileEntity te = mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z);
        try {
            if (!(te instanceof IGregTechTileEntity)) return fail(mc, "未找到 GT 机器");
            IGregTechTileEntity gt = (IGregTechTileEntity) te;
            IMetaTileEntity machine = gt.getMetaTileEntity();
            ForgeDirection main = target.getDesiredFacing();
            ForgeDirection output = target.setup.outputFacing;
            if (machine instanceof MTEBasicMachine && output != ForgeDirection.UNKNOWN) {
                if (((MTEBasicMachine) machine).mMainFacing != main) return orient(mc, main, true);
                if (gt.getFrontFacing() != output) return orient(mc, output, false);
            } else if (machine instanceof MTEHatchInputBus && output == ForgeDirection.UNKNOWN) {
                if (gt.getFrontFacing() != main) return orient(mc, main, false);
            } else {
                return fail(mc, "蓝图与机器类型不符");
            }
            if (BlueprintMachineConfig.applyGui(te, HeadlessContainerHelper.getOpenServerContainer(mc),
                    target.setup, verifying)) {
                verifying = true;
                waitTicks = 6;
                return Status.RUNNING;
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            return Status.DONE;
        } catch (IllegalStateException e) {
            return fail(mc, e.getMessage());
        } catch (RuntimeException | LinkageError e) {
            return fail(mc, "GT 机器同步失败 " + e.getClass().getSimpleName());
        }
    }

    // 普通右键改输出面，潜行右键改正面。二者可能互相影响，每次只改一面。
    private Status orient(Minecraft mc, ForgeDirection desired, boolean main) {
        if (verifying || (main ? ++frontAttempts : ++outputAttempts) > 2) {
            return fail(mc, "无法校准机器" + (main ? "正面 " : "接口面 ") + desired);
        }
        HeadlessContainerHelper.closeServerContainerSafely(mc);
        if (!main && mc.thePlayer.isSneaking()) return fail(mc, "调整机器接口面时请松开潜行键");
        InputOverrideHandler.AimHit aim = UseItemOnBlockAction.resolveGtCoverAim(mc, target.pos, desired);
        if (aim == null) return fail(mc, "扳手无法瞄准机器 " + desired + " 面");
        int selected = mc.thePlayer.inventory.currentItem;
        try {
            if (!WrenchConnectAction.equipTool(mc, false)) return fail(mc, "调整机器朝向需要可用的 GT 扳手");
            ItemStack held = mc.thePlayer.getCurrentEquippedItem();
            if (!WrenchConnectAction.matchesTool(held, false)) return fail(mc, "扳手未同步到手中");
            NavigationEngine.get().input().faceInteraction(mc.thePlayer, aim.rotation);
            InputOverrideHandler.syncPlayerPosAndLookPacket(mc, aim.rotation);
            HeadlessContainerHelper.markAutoNonGuiInteraction(300L);
            InputOverrideHandler.rightClickBlockWithSneak(mc, held, target.pos.x, target.pos.y, target.pos.z,
                    aim.hit.sideHit, aim.hit.hitVec, main);
            mc.thePlayer.swingItem();
            waitTicks = 6;
            return Status.RUNNING;
        } finally {
            if (mc.thePlayer.inventory.currentItem != selected) {
                mc.thePlayer.inventory.currentItem = selected;
                mc.playerController.updateController();
            }
        }
    }

    private Status fail(Minecraft mc, String message) {
        open.cancel(mc);
        reason = message + " @" + target.pos;
        return Status.FAILED;
    }

    @Override public void cancel(Minecraft mc) { open.cancel(mc); }
    @Override public String getFailureReason() { return reason; }
    @Override public String getStatusText() { return (verifying ? "回读机器配置 " : "设置机器朝向、电路和开关 ") + target.pos; }
}
