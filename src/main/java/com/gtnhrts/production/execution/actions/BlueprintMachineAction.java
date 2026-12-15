package com.gtnhrts.production.execution.actions;

import com.cleanroommc.modularui.factory.PosGuiData;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.BooleanSyncValue;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.gtnhrts.building.projection.BlueprintSetup;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.gui.GtCircuitHelper;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.tileentity.TileEntity;

/** Apply the same controls as a player, then reopen to verify server state. */
public final class BlueprintMachineAction implements IExecutionStep {
    private final GhostProjection target;
    private WalkAndOpenAction open;
    private boolean verifying;
    private int waitTicks;
    private String reason = "";

    public BlueprintMachineAction(GhostProjection target) {
        this.target = target;
        open = new WalkAndOpenAction(target.pos, target.itemKey.displayName);
    }

    @Override
    public Status tick(Minecraft mc) {
        if (waitTicks > 0) {
            if (--waitTicks == 0) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                open = new WalkAndOpenAction(target.pos, target.itemKey.displayName);
                verifying = true;
            }
            return Status.RUNNING;
        }
        Status state = open.tick(mc);
        if (state == Status.FAILED) return fail(open.getFailureReason());
        if (state != Status.DONE) return state;
        if (!ProjectionManager.matchesWorldBlock(mc.theWorld, target.pos, target.prototype)) {
            return fail("蓝图机器已变化");
        }
        TileEntity te = mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z);
        Container container = HeadlessContainerHelper.getOpenServerContainer(mc);
        if (!(container instanceof ModularContainer) || !(te instanceof IGregTechTileEntity)) {
            return fail("未打开 GT 单机界面");
        }
        ModularContainer gui = (ModularContainer) container;
        if (!(gui.getGuiData() instanceof PosGuiData) || ((PosGuiData) gui.getGuiData()).getTileEntity() != te) {
            return fail("打开的界面与蓝图坐标不符");
        }
        IGregTechTileEntity gt = (IGregTechTileEntity) te;
        if (!(gt.getMetaTileEntity() instanceof MTEBasicMachine)
                || ((MTEBasicMachine) gt.getMetaTileEntity()).mMainFacing != target.getDesiredFacing()
                || gt.getFrontFacing() != target.getDesiredFacing().getOpposite()) {
            return fail("请核对机器正面 " + target.getDesiredFacing() + " 和输出面 " + target.getDesiredFacing().getOpposite());
        }
        BlueprintSetup setup = target.setup;
        try {
            PanelSyncManager panel = gui.getSyncManager().getMainPSM();
            BooleanSyncValue fluid = panel.findSyncHandler("fluidAutoOutput", BooleanSyncValue.class);
            BooleanSyncValue item = panel.findSyncHandler("itemAutoOutput", BooleanSyncValue.class);
            if (fluid == null || item == null || !GtCircuitHelper.hasGhostCircuit(gui, null)) {
                return fail("缺少自动输出或编程电路控件");
            }
            int circuit = GtCircuitHelper.readCurrentCircuit(gui, te, null);
            if (circuit == setup.circuit && fluid.getBoolValue() == setup.fluids && item.getBoolValue() == setup.items) {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                return Status.DONE;
            }
            if (verifying) return fail("回读不符，请检查电路、流体和物品自动输出");
            if (circuit != setup.circuit && !GtCircuitHelper.trySetCircuit(gui, null, setup.circuit)) {
                return fail("无法设置编程电路");
            }
            if (fluid.getBoolValue() != setup.fluids) fluid.setBoolValue(setup.fluids);
            if (item.getBoolValue() != setup.items) item.setBoolValue(setup.items);
            waitTicks = 6;
            return Status.RUNNING;
        } catch (RuntimeException | LinkageError e) {
            return fail("GT 单机同步失败 " + e.getClass().getSimpleName());
        }
    }

    private Status fail(String message) {
        reason = message;
        return Status.FAILED;
    }

    @Override public void cancel(Minecraft mc) { open.cancel(mc); }
    @Override public String getFailureReason() { return reason; }
    @Override public String getStatusText() { return (verifying ? "回读配置 " : "设置电路和自动输出 ") + target.pos; }
}
