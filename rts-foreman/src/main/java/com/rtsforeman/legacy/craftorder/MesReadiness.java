package com.rtsforeman.legacy.craftorder;

import com.rtsforeman.legacy.building.construction.*;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.world.*;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import java.util.*;

final class MesReadiness {
    static String check(Minecraft mc, BuildOrder order, CraftOrderTask task) {
        Set<BlockPos3> sites = new LinkedHashSet<>();
        for (BuildOrder.Site site : order.getBuiltSites()) if (site.pos != null) sites.add(site.pos);
        if (sites.isEmpty() && order.getStationPos() != null) sites.add(order.getStationPos());
        if (sites.size() < Math.max(1,task.count)) return "等待核实已建设备数量";
        var world = GtMachineInspector.truthWorld(mc.theWorld);
        var stations = StationRegistry.get().getPlanningStations(mc.theWorld,
                InputOverrideHandler.getPlayerFeet(mc.thePlayer));
        BuildDevice d = BuildDeviceCatalog.get().byId(order.deviceId);
        for (BlockPos3 p : sites) {
            if (!world.blockExists(p.x,p.y,p.z) || world.isAirBlock(p.x,p.y,p.z)) return "等待设备加载 " + p;
            if (d != null && "STORAGE".equals(d.stationKind)) {
                if (StationRegistry.get().getStationsOfType(StationType.STORAGE).stream().noneMatch(s -> p.equals(s.pos)))
                    return "等待仓储登记 " + p;
                continue;
            }
            WorldStation found = null;
            for (WorldStation s : stations) {
                if (!p.equals(s.pos) && !p.equals(s.getTelemetryPos())) continue;
                if (!task.explicitBuild && task.machineId != null && !task.machineId.isEmpty()
                        && !s.supportsMachine(task.machineId,task.minTier)) continue;
                found = s;
                break;
            }
            if (found == null) return "等待站点登记及能力复核 " + p;
            if (found.isUnderpowered()) return "等待供能 " + p;
            if (world.getTileEntity(p.x,p.y,p.z) instanceof IGregTechTileEntity gt) {
                if (!gt.isAllowedToWork()) return "机器未允许工作 " + p;
                if (found.isBronzeSteam() || found.isHighPressureSteam()) {
                    if (!gt.isActive() && GtMachineInspector.readLiveSteamBufferLt(world,p) <= 0)
                        return "等待蒸汽供应 " + p;
                } else if (!gt.isActive() && gt.getEUCapacity() > 0 && gt.getStoredEU() <= 0)
                    return "等待电力供应 " + p;
            }
        }
        return null;
    }
}
