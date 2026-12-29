package com.rtsforeman.legacy.production.execution.gui;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.IntSyncValue;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.WorldStation;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import gregtech.common.modularui2.sync.GhostCircuitSyncHandler;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 通过 ModularUI 2 的 {@link GhostCircuitSyncHandler}，在 GT5u 单方块机器与多方块输入总线上
 * 安全读取并合法配置虚拟编程电路（Ghost Programmed Circuit）的辅助类。
 */
public final class GtCircuitHelper {
    private GtCircuitHelper() {}

    public static boolean hasGhostCircuit(Container open, Slot circuitSlot) {
        if (!GtMachineInspector.isGregTechLoaded()) return false;
        return circuitSlot != null || findGhostCircuitSyncHandler(open, circuitSlot) != null;
    }

    /**
     * 读取当前配置的编程电路编号（0..24）；若未设置或未知则返回 -1。
     */
    public static int readCurrentCircuit(TileEntity te, Slot circuitSlot) {
        return readCurrentCircuit(null, te, circuitSlot);
    }

    public static int readCurrentCircuit(Container open, TileEntity te, Slot circuitSlot) {
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                GhostCircuitSyncHandler gsh = findGhostCircuitSyncHandler(open, circuitSlot);
                if (gsh != null) {
                    // 优先直接读取 GhostCircuitItemStackHandler，因为 SYNC_CIRCUIT_CONFIG 会立即通过
                    // syncToClient(0, ...) 同步处理器槽位中的电路物品栈，而 indexSync 可能滞后或一直保持 -1！
                    try {
                        if (gsh.getGhostCircuitHandler() != null) {
                            return gsh.getGhostCircuitHandler().getCircuitConfig();
                        }
                    } catch (LinkageError | RuntimeException ignored) {}
                    IntSyncValue idxSync = gsh.getIndexSync();
                    if (idxSync != null) {
                        // GT5u 的 GhostCircuitSyncHandler 内部存储从 0 开始的索引（damage - 1；即 1 号电路 => 0，未设置 => -1）
                        int idx = idxSync.getIntValue();
                        return idx >= 0 ? (idx + 1) : -1;
                    }
                }
            } catch (LinkageError | RuntimeException ignored) {}
        }
        if (circuitSlot != null) {
            if (circuitSlot.getHasStack()) {
                ItemStack st = circuitSlot.getStack();
                if (st != null) {
                    return st.getItemDamage();
                }
            }
        }
        if (!GtMachineInspector.isGregTechLoaded() || te == null) {
            return -1;
        }
        try {
            if (!(te instanceof IGregTechTileEntity)) return -1;
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (mte instanceof MTEBasicMachine) {
                MTEBasicMachine bm = (MTEBasicMachine) mte;
                int cSlot = bm.getCircuitSlot();
                if (cSlot >= 0 && bm.mInventory != null && cSlot < bm.mInventory.length) {
                    ItemStack cStack = bm.mInventory[cSlot];
                    if (cStack != null) return cStack.getItemDamage();
                }
            } else if (mte instanceof MTEHatchInputBus) {
                MTEHatchInputBus bus = (MTEHatchInputBus) mte;
                int cSlot = bus.getCircuitSlot();
                if (cSlot >= 0 && bus.mInventory != null && cSlot < bus.mInventory.length) {
                    ItemStack cStack = bus.mInventory[cSlot];
                    if (cStack != null) return cStack.getItemDamage();
                }
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return -1;
    }

    /**
     * 归一化配方或配置中的编程电路编号：{@code <= 0} 统一视为无编程电路（{@code -1}）；
     * 正数则限制在 GT5u 合法虚拟电路范围 {@code 1..24} 内。
     */
    public static int normalizeRequiredCircuit(int raw) {
        return raw <= 0 ? -1 : Math.min(24, raw);
    }

    /**
     * 若配方不要求特定编程电路，或当前机器电路配置已与配方要求一致，则返回 true。
     */
    public static boolean isCircuitSatisfied(WorldStation station, TileEntity te, Slot circuitSlot, int requiredCircuit) {
        int req = normalizeRequiredCircuit(requiredCircuit);
        if (req < 0) return true;
        int current = normalizeRequiredCircuit(readCurrentCircuit(te, circuitSlot));
        if (current == req) return true;
        return station != null && normalizeRequiredCircuit(station.configuredCircuit) == req && current < 0;
    }

    /**
     * 通过标准的 {@link GhostCircuitSyncHandler#SYNC_CIRCUIT_CONFIG} 客户端->服务端 GUI 同步数据包，
     * 在当前打开的 MUI2 机器或输入总线上合法设置虚拟编程电路（0..24，传 -1 则清除电路）。
     */
    public static boolean trySetCircuit(Container open, Slot circuitSlot, int targetCircuit) {
        if (!GtMachineInspector.isGregTechLoaded() || open == null) return false;
        try {
            GhostCircuitSyncHandler gsh = findGhostCircuitSyncHandler(open, circuitSlot);
            if (gsh == null) return false;
            int clamped = normalizeRequiredCircuit(targetCircuit);
            int cur = normalizeRequiredCircuit(readCurrentCircuit(open, null, circuitSlot));
            if (cur == clamped) return true;
            // 仅向服务端发送精确的 SYNC_CIRCUIT_CONFIG 数据包，绝不在客户端本地提前篡改 handler 状态，
            // 确保只有当服务端真正应用并回传同步包后，readCurrentCircuit() 才会读到新电路号！
            gsh.syncToServer(GhostCircuitSyncHandler.SYNC_CIRCUIT_CONFIG, buf -> buf.writeShort(clamped));
            GtnhRtsMod.LOG.info("[GtCircuitHelper] Sent SYNC_CIRCUIT_CONFIG -> #{} (was #{})", clamped, cur);
            return true;
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.warn("[GtCircuitHelper] Could not set ghost circuit #{}: {}", targetCircuit, e.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static GhostCircuitSyncHandler findGhostCircuitSyncHandler(Container open, Slot circuitSlot) {
        if (circuitSlot instanceof ModularSlot) {
            Object sh = ((ModularSlot) circuitSlot).getSyncHandler();
            if (sh instanceof GhostCircuitSyncHandler) {
                return (GhostCircuitSyncHandler) sh;
            }
        }
        if (open instanceof ModularContainer) {
            try {
                PanelSyncManager psm = ((ModularContainer) open).getSyncManager().getMainPSM();
                if (psm != null) {
                    Field f = PanelSyncManager.class.getDeclaredField("syncHandlers");
                    f.setAccessible(true);
                    Map<String, SyncHandler<?>> map = (Map<String, SyncHandler<?>>) f.get(psm);
                    if (map != null) {
                        for (SyncHandler<?> sh : map.values()) {
                            if (sh instanceof GhostCircuitSyncHandler) {
                                return (GhostCircuitSyncHandler) sh;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
