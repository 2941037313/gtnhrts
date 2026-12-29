package com.rtsforeman.legacy.production.execution.actions;

import com.rtsforeman.legacy.building.projection.BlueprintCover;
import com.rtsforeman.legacy.building.projection.BlueprintCoverConfig;
import com.rtsforeman.legacy.building.projection.BlueprintMachineConfig;
import com.rtsforeman.legacy.production.execution.HeadlessContainerHelper;
import com.rtsforeman.legacy.world.BlockPos3;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/** 客户端方块包不带完整配置。保存文件前逐台靠近并读取真实界面，不使用未同步的默认值。 */
public final class BlueprintReadAction implements IExecutionStep {
    private final World source;
    private final List<Read> queue = new ArrayList<>();
    private int index, settle;
    private IExecutionStep open;
    private boolean reading;
    private String failure = "";
    private Status result = Status.RUNNING;

    private static final class Read {
        final BlockPos3 pos;
        final NBTTagCompound tag;
        final List<BlueprintCover> covers;
        boolean machine;
        int coverIndex;
        Read(TileEntity te, NBTTagCompound tag, List<BlueprintCover> covers, boolean machine) {
            this.pos = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
            this.tag = tag;
            this.covers = covers;
            this.machine = machine;
        }
    }

    public BlueprintReadAction(World source) { this.source = source; }

    public void collect(TileEntity te, NBTTagCompound tag) {
        try {
            BlueprintMachineConfig.capture(te, tag);
            List<BlueprintCover> covers = BlueprintCover.capture(te);
            boolean machine = BlueprintMachineConfig.needsGui(te);
            if (machine || covers.stream().anyMatch(c -> BlueprintCoverConfig.needsGui(te, c.side))) {
                queue.add(new Read(te, tag, covers, machine));
            } else {
                BlueprintCover.write(tag, covers);
            }
        } catch (RuntimeException ex) {
            throw new IllegalStateException(new BlockPos3(te.xCoord, te.yCoord, te.zCoord) + " " + ex.getMessage(), ex);
        }
    }

    public boolean isEmpty() { return queue.isEmpty(); }
    public Status result() { return result; }

    @Override public Status tick(Minecraft mc) {
        if (result != Status.RUNNING) return result;
        if (mc.theWorld != source || mc.thePlayer == null) return fail("世界已切换");
        if (index >= queue.size()) return result = Status.DONE;
        Read r = queue.get(index);
        try {
            TileEntity te = source.getTileEntity(r.pos.x, r.pos.y, r.pos.z);
            if (!(te instanceof IGregTechTileEntity)
                    || ((IGregTechTileEntity) te).getMetaTileID() != r.tag.getInteger("mID")) {
                return fail("机器已变化或区块未加载");
            }
            if (open == null) {
                if (r.machine) {
                    open = WalkAndOpenAction.blueprintMachine(r.pos, "读取蓝图配置");
                    settle = 0;
                } else {
                    while (r.coverIndex < r.covers.size()) {
                        BlueprintCover c = r.covers.get(r.coverIndex);
                        if (!c.matches(BlueprintCover.installed(te, c.side))) return fail("覆盖板已变化 " + c.side);
                        if (BlueprintCoverConfig.needsGui(te, c.side)) {
                            open = BlueprintCoverConfig.read(r.pos, c);
                            break;
                        }
                        r.coverIndex++;
                    }
                    if (open == null) {
                        BlueprintCover.write(r.tag, r.covers);
                        index++;
                        return Status.RUNNING;
                    }
                }
            }
            if (settle == 0) {
                Status state = open.tick(mc);
                if (state == Status.FAILED) return fail(open.getFailureReason());
                if (state != Status.DONE) return Status.RUNNING;
                if (r.machine) {
                    settle = 4;
                    return Status.RUNNING;
                }
            }
            if (r.machine) {
                if (--settle > 0) return Status.RUNNING;
                BlueprintMachineConfig.captureGui(te, HeadlessContainerHelper.getOpenServerContainer(mc), r.tag);
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                r.machine = false;
            } else {
                r.coverIndex++;
            }
            open = null;
            return Status.RUNNING;
        } catch (RuntimeException ex) {
            return fail(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
    }

    private Status fail(String message) {
        failure = (index < queue.size() ? queue.get(index).pos + " " : "") + message;
        return result = Status.FAILED;
    }

    @Override public String getStatusText() {
        return "读取产线配置 " + Math.min(index + 1, queue.size()) + "/" + queue.size()
                + (open == null ? "" : " · " + open.getStatusText());
    }
    @Override public String getFailureReason() { return failure; }
    @Override public void cancel(Minecraft mc) {
        if (open != null) open.cancel(mc);
        open = null;
        if (result == Status.RUNNING) fail("已取消读取产线配置");
    }
}
