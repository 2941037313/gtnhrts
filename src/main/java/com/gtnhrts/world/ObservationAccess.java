package com.gtnhrts.world;

import com.gtnhrts.navigation.control.InputOverrideHandler;
import net.minecraft.client.Minecraft;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 手动诊断也服从当前工作范围和仓口归属，普通订单无需遍历基地。 */
final class ObservationAccess {
    private ObservationAccess() {}

    static Set<BlockPos3> allowed(Minecraft mc, boolean storage) {
        var result = new HashSet<BlockPos3>();
        var registry = StationRegistry.get();
        var access = StorageAccessConfig.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        for (var station : registry.getStations()) {
            var pos = station.getTelemetryPos();
            if (pos == null || WorldStation.isZeroWalkVirtualStorage(pos)) continue;
            if (station.type == StationType.STORAGE) {
                if (storage && StationRegistry.loadedStorageChunk(mc.theWorld, pos.x, pos.y, pos.z) != null
                        && registry.allowsLocalStorage(mc.theWorld, pos,
                        StationRegistry.findPairedDoubleChestPos(mc.theWorld, pos))) result.add(pos);
                continue;
            }
            if (!access.isStationPermitted(pos, feet)) continue;
            result.add(pos);
            for (var group : List.of(station.inputBuses, station.outputBuses, station.inputHatches, station.outputHatches))
                for (var port : group)
                    if (access.portAccess(station, port) == StorageAccessConfig.Access.ALLOWED) result.add(port);
        }
        return result;
    }
}
