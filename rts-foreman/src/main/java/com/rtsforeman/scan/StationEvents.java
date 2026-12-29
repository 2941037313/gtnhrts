package com.rtsforeman.scan;

import net.minecraftforge.event.world.BlockEvent;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * Forge block events. In singleplayer the integrated server fires these in the same JVM:
 * placed containers/devices are queued for automatic binding (inspected a few ticks later), and
 * a break queues the station at that coordinate for automatic unbinding once the block is gone.
 */
public final class StationEvents {

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.PlaceEvent event) {
        if (event == null || event.world == null) return;
        if (event.isCanceled()) return;
        try {
            if (event instanceof BlockEvent.MultiPlaceEvent) {
                for (net.minecraftforge.common.util.BlockSnapshot snap : ((BlockEvent.MultiPlaceEvent) event)
                    .getReplacedBlockSnapshots()) {
                    ForemanStations.get()
                        .onBlockPlaced(snap.dimId, snap.x, snap.y, snap.z);
                }
                return;
            }
            ForemanStations.get()
                .onBlockPlaced(
                    event.world.provider.dimensionId,
                    event.x,
                    event.y,
                    event.z);
        } catch (Throwable ignored) {}
    }

    @SubscribeEvent
    public void onBlockBreak(BlockEvent.BreakEvent event) {
        if (event == null || event.world == null) return;
        if (event.isCanceled()) return;
        try {
            ForemanStations.get()
                .onBlockBroken(
                    event.world.provider.dimensionId,
                    event.x,
                    event.y,
                    event.z);
        } catch (Throwable ignored) {}
    }
}
