package com.gtnhrts.production.lines;

import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import net.minecraft.client.Minecraft;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理所有 {@link VirtualMachineShadow} 数字孪生实例的纯客户端管理器。
 *
 * <p>每 tick 开销为 O(K)，其中 K 为存在待处理队列任务的单机代理数量
 * （零服务端发包、零区块加载、空闲 tick 零内存分配）。</p>
 */
public final class VirtualMachineShadowManager {
    private static final VirtualMachineShadowManager INSTANCE = new VirtualMachineShadowManager();

    private final Map<String, VirtualMachineShadow> shadowsByLineId = new LinkedHashMap<>();
    private final Map<BlockPos3, String> lineIdByMachinePos = new LinkedHashMap<>();
    private long tickCounter;

    private VirtualMachineShadowManager() {}

    public static VirtualMachineShadowManager get() {
        return INSTANCE;
    }

    public synchronized void clearAll() {
        shadowsByLineId.clear();
        lineIdByMachinePos.clear();
    }

    public synchronized void removeByLineId(String lineId) {
        if (lineId == null) return;
        VirtualMachineShadow removed = shadowsByLineId.remove(lineId);
        if (removed != null && removed.machinePos != null) {
            lineIdByMachinePos.remove(removed.machinePos, lineId);
        }
    }

    public synchronized void invalidateForLineUpdate(ProductionLine line) {
        if (line == null) return;
        if (!line.enabled || line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || line.machinePos == null || !line.setup.peers().isEmpty()) {
            removeByLineId(line.id);
            return;
        }
        VirtualMachineShadow existing = shadowsByLineId.get(line.id);
        if (existing != null && !line.machinePos.equals(existing.machinePos)) {
            removeByLineId(line.id);
        }
    }

    /** 获取或创建指定 {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY} 对应的 {@link VirtualMachineShadow}。 */
    public synchronized VirtualMachineShadow getOrCreate(ProductionLine line) {
        if (line == null || !line.enabled || line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || line.machinePos == null || !line.setup.peers().isEmpty()) {
            return null;
        }
        VirtualMachineShadow sh = shadowsByLineId.get(line.id);
        if (sh == null || !line.machinePos.equals(sh.machinePos)) {
            if (sh != null && sh.machinePos != null) {
                lineIdByMachinePos.remove(sh.machinePos, line.id);
            }
            sh = new VirtualMachineShadow(line.id, line.machinePos);
            shadowsByLineId.put(line.id, sh);
            lineIdByMachinePos.put(line.machinePos, line.id);
        }
        return sh;
    }

    public synchronized VirtualMachineShadow getByLineId(String lineId) {
        return lineId == null ? null : shadowsByLineId.get(lineId);
    }

    public synchronized VirtualMachineShadow getByMachinePos(BlockPos3 machinePos) {
        if (machinePos == null) return null;
        String id = lineIdByMachinePos.get(machinePos);
        if (id != null) {
            VirtualMachineShadow sh = shadowsByLineId.get(id);
            if (sh != null) return sh;
        }
        ProductionLine proxy = ProductionLineStore.get().findSingleMachineProxy(machinePos);
        return proxy != null ? getOrCreate(proxy) : null;
    }

    public synchronized List<VirtualMachineShadow> getActiveShadowsSnapshot() {
        List<VirtualMachineShadow> out = new ArrayList<>();
        for (VirtualMachineShadow sh : shadowsByLineId.values()) {
            if (sh.hasPendingWork()) out.add(sh);
        }
        return out;
    }

    /**
     * 客户端每 tick 钩子（由 {@code TaskManager.onClientTick} 每 tick 调用一次）。
     * 检查每台存在待处理虚拟任务的机器在客户端同步的实时 {@code isActive()} 状态。
     */
    public synchronized void tickClient(Minecraft mc) {
        if (mc == null || mc.theWorld == null) return;
        tickCounter++;
        World world = mc.theWorld;
        boolean doDrawerSync = (tickCounter % 10L == 0L);

        for (VirtualMachineShadow sh : shadowsByLineId.values()) {
            if (!sh.hasPendingWork()) continue;
            BlockPos3 mp = sh.machinePos;
            boolean active = false;
            if (world.blockExists(mp.x, mp.y, mp.z)) {
                TileEntity te = world.getTileEntity(mp.x, mp.y, mp.z);
                active = readClientMachineActive(te);
            }
            sh.tick(active);

            // 若该代理的输出端口是客户端同步的抽屉/木桶/超级箱，则免费执行零开箱真实值对账！
            if (doDrawerSync) {
                ProductionLine line = ProductionLineStore.get().getLine(sh.lineId);
                if (line != null && line.outputPorts.size() == 1 && !line.outputPorts.get(0).isAe2()) {
                    BlockPos3 outPos = line.outputPorts.get(0).pos;
                    if (world.blockExists(outPos.x, outPos.y, outPos.z)) {
                        TileEntity outTe = world.getTileEntity(outPos.x, outPos.y, outPos.z);
                        if (outTe != null && StorageDrawerBridge.isClientSyncedStorage(outTe)) {
                            Map<ItemKey, Integer> live = StorageDrawerBridge.readContents(outTe);
                            if (live != null) {
                                VirtualMachineShadow.QueuedBatch head = sh.peekHeadBatch();
                                ItemKey trackedOut = head != null ? head.primaryOutput : null;
                                int outPerBatch = head != null ? head.primaryOutPerBatch : 0;
                                sh.reconcileWithRealOutput(live, trackedOut, outPerBatch);
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 每当任意真实箱子/容器被打开时（无论是自动执行器还是玩家手动打开）自动调用，
     * 使绑定到该 OUTPUT_PORT 的所有 {@link VirtualMachineShadow} 始终与真实库存保持 100% 校准同步。
     */
    public synchronized void onRealOutputContainerObserved(BlockPos3 portPos, Map<ItemKey, Integer> realContents,
                                                           ItemKey trackedTarget, int outPerBatch) {
        if (portPos == null || realContents == null) return;
        List<ProductionLine> lines = ProductionLineStore.get().findLinesWithOutputPort(portPos);
        for (ProductionLine line : lines) {
            if (line.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) {
                VirtualMachineShadow sh = getOrCreate(line);
                if (sh != null) {
                    sh.reconcileWithRealOutput(realContents, trackedTarget, outPerBatch);
                }
            }
        }
    }

    /** 同时支持 GT5U TileEntity 与原版熔炉的纯客户端机器工作状态探测方法。 */
    public static boolean readClientMachineActive(TileEntity te) {
        if (te == null) return false;
        if (GtMachineInspector.isMachineActive(te)) return true;
        if (te instanceof TileEntityFurnace) {
            if (((TileEntityFurnace) te).isBurning()) return true;
            if (te.getWorldObj() != null) {
                return te.getWorldObj().getBlock(te.xCoord, te.yCoord, te.zCoord) == net.minecraft.init.Blocks.lit_furnace;
            }
            return false;
        }
        return false;
    }
}
