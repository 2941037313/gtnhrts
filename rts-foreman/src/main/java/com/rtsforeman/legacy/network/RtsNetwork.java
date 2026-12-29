package com.rtsforeman.legacy.network;

/**
 * 纯客户端占位桩：{@code gtnhrts} 严格声明 {@code clientSideOnly = true}，
 * 注册【零】自定义 Forge 网络通道、发送【零】服务端自定义数据包、执行【零】服务端世界访问。
 *
 * <p>所有仓储发现均 100% 在客户端本地通过以下合法途径完成：
 * <ol>
 *   <li>进入世界时自动加载的本地持久化磁盘缓存（{@code StorageCacheStore}）</li>
 *   <li>客户端已同步的 TileEntity（储物抽屉 Storage Drawers、JABBA 木桶、GT 超级缸/量子箱与储罐）</li>
 *   <li>GTNH 内置 {@code HoloInventory} 客户端全息快照缓存（免开箱）</li>
 *   <li>针对未缓存箱子的 GTNH 内置 {@code FindIt}（Y 键寻找物品）服务端搜索响应</li>
 *   <li>合法客户端 GUI 读取（AE2 无线/有线终端 {@code GuiMEMonitorable} 与 {@code ChestIndexAction}）</li>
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
