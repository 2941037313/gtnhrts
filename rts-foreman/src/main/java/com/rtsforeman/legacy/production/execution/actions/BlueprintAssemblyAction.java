package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.building.projection.BlueprintCover;
import com.rtsforeman.legacy.building.projection.BlueprintCoverConfig;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

/** 每次执行一个配置步骤。已装同种板只核对设置，不消耗第二块，也不拆玩家的其他板。 */
public final class BlueprintAssemblyAction implements IExecutionStep {
    private final GhostProjection target;
    private final BlueprintCover cover;
    private IExecutionStep step;
    private String failure = "";
    private int waitForPlate;

    public BlueprintAssemblyAction(GhostProjection target) {
        this.target = target;
        if (target.needsBaseConfig()) {
            cover = null;
            step = target.setup.sides.isEmpty() ? new BlueprintMachineAction(target)
                    : new WrenchConnectAction(target.pos, target.setup.sides, target.setup.disabledInputs);
        } else {
            cover = target.nextCover();
        }
    }

    @Override public Status tick(Minecraft mc) {
        if (mc.theWorld == null || ProjectionManager.dimensionOf(mc.theWorld) != target.dimensionId
                || !ProjectionManager.matchesWorldBlock(mc.theWorld, target.pos, target.prototype)) {
            return fail("机器已变化");
        }
        try {
            if (cover != null) {
                TileEntity te = mc.theWorld.getTileEntity(target.pos.x, target.pos.y, target.pos.z);
                ItemStack existing = BlueprintCover.installed(te, cover.side);
                if (existing != null && !cover.matches(existing)) return fail("已有其他覆盖板，保留原板");
                if (step == null) {
                    if (existing == null) {
                        if (waitForPlate > 0) {
                            if (--waitForPlate == 0) return fail("未确认覆盖板安装成功");
                            return Status.RUNNING;
                        }
                        step = new UseItemOnBlockAction(target.pos, cover.key, 1, cover.side);
                    } else {
                        step = BlueprintCoverConfig.apply(target.pos, cover);
                    }
                } else if (!(step instanceof UseItemOnBlockAction) && existing == null) {
                    return fail("配置期间覆盖板被移除");
                }
            }
            if (step != null) {
                Status s = step.tick(mc);
                if (s == Status.FAILED) return fail(step.getFailureReason());
                if (s != Status.DONE) return s;
                if (step instanceof UseItemOnBlockAction) {
                    // 手中物品减少不能证明装在了正确面，等 GT 同步后再配置。
                    step = null;
                    waitForPlate = 40;
                    return Status.RUNNING;
                }
            }
            target.confirmConfiguration(cover);
            return Status.DONE;
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return fail(ex.getMessage());
        }
    }

    private Status fail(String reason) {
        failure = (cover == null ? "蓝图配置" : cover.key.displayName + " " + cover.side)
                + " @" + target.pos + " " + reason;
        return Status.FAILED;
    }
    @Override public void cancel(Minecraft mc) { if (step != null) step.cancel(mc); }
    @Override public String getStatusText() {
        return step != null ? step.getStatusText() : "核对覆盖板 " + target.pos;
    }
    @Override public String getFailureReason() { return failure; }
}
