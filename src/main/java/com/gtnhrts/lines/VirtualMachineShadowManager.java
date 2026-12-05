package com.gtnhrts.lines;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.recipe.ItemKey;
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
 * Pure-client manager for all {@link VirtualMachineShadow} digital twins.
 *
 * <p>O(K) per-tick cost where K is the number of single-machine proxies with active queued work
 * (zero server packets, zero chunk loads, zero allocations on idle ticks).</p>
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
        if (!line.enabled || line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || line.machinePos == null) {
            removeByLineId(line.id);
            return;
        }
        VirtualMachineShadow existing = shadowsByLineId.get(line.id);
        if (existing != null && !line.machinePos.equals(existing.machinePos)) {
            removeByLineId(line.id);
        }
    }

    /** Returns or creates the {@link VirtualMachineShadow} for a {@link ProductionLine.Mode#SINGLE_MACHINE_PROXY}. */
    public synchronized VirtualMachineShadow getOrCreate(ProductionLine line) {
        if (line == null || !line.enabled || line.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY || line.machinePos == null) {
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
     * Client tick hook (called once per client tick from {@code TaskManager.onClientTick}).
     * Checks live client-synced {@code isActive()} on each machine with pending virtual work.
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

            // Free zero-open reconciliation if this proxy's output port is a client-synced Drawer/Barrel/SuperChest!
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
     * Called automatically whenever any real chest/container is opened (by bot or manually by player)
     * so every {@link VirtualMachineShadow} bound to that OUTPUT_PORT stays 100% calibrated to ground truth.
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

    /** Pure-client machine activity probe supporting both GT5u TileEntities and Vanilla Furnaces. */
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
