package com.gtnhrts.execution.gui;

import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.IntSyncValue;
import com.cleanroommc.modularui.value.sync.PanelSyncManager;
import com.cleanroommc.modularui.value.sync.SyncHandler;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.WorldStation;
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
 * Guarded helper for reading and legitimately configuring GregTech 5u Ghost Programmed Circuits
 * on singleblock machines and multiblock input buses via ModularUI 2's {@link GhostCircuitSyncHandler}.
 */
public final class GtCircuitHelper {
    private GtCircuitHelper() {}

    public static boolean hasGhostCircuit(Container open, Slot circuitSlot) {
        if (!GtMachineInspector.isGregTechLoaded()) return false;
        return circuitSlot != null || findGhostCircuitSyncHandler(open, circuitSlot) != null;
    }

    /**
     * Reads the current programmed circuit configuration (0..24), or -1 if unset/unknown.
     */
    public static int readCurrentCircuit(TileEntity te, Slot circuitSlot) {
        return readCurrentCircuit(null, te, circuitSlot);
    }

    public static int readCurrentCircuit(Container open, TileEntity te, Slot circuitSlot) {
        if (GtMachineInspector.isGregTechLoaded()) {
            try {
                GhostCircuitSyncHandler gsh = findGhostCircuitSyncHandler(open, circuitSlot);
                if (gsh != null) {
                    // Prefer GhostCircuitItemStackHandler directly because SYNC_CIRCUIT_CONFIG immediately syncs
                    // the handler's slot stack via syncToClient(0, ...), whereas indexSync can lag or stay -1!
                    try {
                        if (gsh.getGhostCircuitHandler() != null) {
                            return gsh.getGhostCircuitHandler().getCircuitConfig();
                        }
                    } catch (LinkageError | RuntimeException ignored) {}
                    IntSyncValue idxSync = gsh.getIndexSync();
                    if (idxSync != null) {
                        // GT5u GhostCircuitSyncHandler stores a 0-based index (damage - 1; Circuit #1 => 0, unset => -1)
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
     * Normalizes a recipe or config circuit number: {@code <= 0} means no programmed circuit ({@code -1});
     * positive values are clamped to GT5u's valid Ghost Circuit range {@code 1..24}.
     */
    public static int normalizeRequiredCircuit(int raw) {
        return raw <= 0 ? -1 : Math.min(24, raw);
    }

    /**
     * Returns true if the recipe requires no specific circuit, or the machine already matches it.
     */
    public static boolean isCircuitSatisfied(WorldStation station, TileEntity te, Slot circuitSlot, int requiredCircuit) {
        int req = normalizeRequiredCircuit(requiredCircuit);
        if (req < 0) return true;
        int current = normalizeRequiredCircuit(readCurrentCircuit(te, circuitSlot));
        if (current == req) return true;
        return station != null && normalizeRequiredCircuit(station.configuredCircuit) == req && current < 0;
    }

    /**
     * Legitimately sets the Ghost Programmed Circuit (0..24, or -1 to clear) on an open MUI2 machine or Input Bus
     * using the exact {@link GhostCircuitSyncHandler#SYNC_CIRCUIT_CONFIG} client-to-server GUI sync packet.
     */
    public static boolean trySetCircuit(Container open, Slot circuitSlot, int targetCircuit) {
        if (!GtMachineInspector.isGregTechLoaded() || open == null) return false;
        try {
            GhostCircuitSyncHandler gsh = findGhostCircuitSyncHandler(open, circuitSlot);
            if (gsh == null) return false;
            int clamped = normalizeRequiredCircuit(targetCircuit);
            int cur = normalizeRequiredCircuit(readCurrentCircuit(open, null, circuitSlot));
            if (cur == clamped) return true;
            // Send exact SYNC_CIRCUIT_CONFIG packet to server WITHOUT locally mutating client handler,
            // so readCurrentCircuit() only reports clamped after the server actually applies & syncs it back!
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
