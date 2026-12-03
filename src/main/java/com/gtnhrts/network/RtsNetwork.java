package com.gtnhrts.network;

/**
 * Pure client-side stub: {@code gtnhrts} is strictly {@code clientSideOnly = true} and registers
 * ZERO custom Forge network channels, ZERO server packets, and performs ZERO server-side world access.
 *
 * <p>All storage discovery runs 100% client-side using:
 * <ol>
 *   <li>Persistent local disk cache ({@code StorageCacheStore}) loaded automatically on join</li>
 *   <li>Client-synced TileEntities (Storage Drawers, JABBA Barrels, GT Super/Quantum Chests &amp; Tanks)</li>
 *   <li>GTNH built-in {@code HoloInventory} client snapshot cache (zero-open)</li>
 *   <li>GTNH built-in {@code FindIt} (Y-key) server search responses for targeted uncached chest lookup</li>
 *   <li>Legit client GUI reads (AE2 Wireless/Wired Terminal {@code GuiMEMonitorable} &amp; {@code ChestIndexAction})</li>
 * </ol>
 */
public final class RtsNetwork {
    private RtsNetwork() {}

    public static void init() {}

    public static void registerClientEvents() {}

    public static boolean isServerStorageScanSupported() {
        return false;
    }

    public static boolean requestServerStorageScan(int radius) {
        return false;
    }

    public static boolean drainClientResponses() {
        return false;
    }

    public static void triggerServerStorageRefresh(Object player, int radius) {}

    public static void onServerCapabilityReceived(boolean supported) {}

    public static void enqueueClientResponse(Object pkt) {}

    static void enqueueServerScan(Object player, int radius) {}
}
