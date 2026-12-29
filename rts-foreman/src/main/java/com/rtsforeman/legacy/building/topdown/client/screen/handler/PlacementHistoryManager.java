package com.rtsforeman.legacy.building.topdown.client.screen.handler;

import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;

/**
 * 服务端历史记录管理的客户端代理（由 Ultimine-Rewind 风格重构而来）。
 * <p>
 * 历史记录现由服务端统一管理（参见 {@link com.rtsforeman.legacy.building.topdown.server.history.ServerHistoryManager}），
 * 本客户端代理负责：
 * <ul>
 *   <li>向服务端发送撤销请求</li>
 *   <li>接收并缓存服务端同步的历史状态（{@code undoSize}）</li>
 *   <li>为 UI 按钮状态提供 {@code getUndoSize} 查询</li>
 * </ul>
 * <p>
 * 实际的历史记录采集在服务端执行操作期间完成。
 */
public final class PlacementHistoryManager {

    /** 当前活跃实例，供网络处理器静态回调使用。 */
    private static PlacementHistoryManager INSTANCE = null;
    private static final PlacementHistoryManager FALLBACK = new PlacementHistoryManager();

    /** 最近一次服务端同步缓存的撤销步数（在 {@code INSTANCE} 就绪前保留）。 */
    private static int CACHED_UNDO_SIZE = 0;

    private BuilderScreen screen;
    private int undoSize = 0;

    public static PlacementHistoryManager get() {
        return INSTANCE != null ? INSTANCE : FALLBACK;
    }

    /**
     * 初始化管理器并绑定所属的 {@code Screen}。
     */
    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        INSTANCE = this;
        // 应用已缓存的同步值（进入 RTS 模式时，服务端可能在 INSTANCE 设置前就已发送同步包）
        this.undoSize = CACHED_UNDO_SIZE;
    }

    // ===== 状态查询 =====

    /** 当前客户端投影可撤销步数。 */
    public int getUndoSize() {
        return com.rtsforeman.legacy.building.projection.ProjectionManager.get().getUndoCount();
    }

    // ===== 撤销操作 =====

    /**
     * 在本地撤销最近一次投影添加/移除/旋转操作（零服务端发包）。
     */
    public boolean undo() {
        return com.rtsforeman.legacy.building.projection.ProjectionManager.get().undoLastAction();
    }

    // ===== 服务端状态同步 =====

    /**
     * 接收来自服务端的历史状态同步。
     * <p>
     * 当收到 {@link com.rtsforeman.legacy.building.topdown.network.builder.S2CRtsHistorySyncPayload} 时，
     * 由 {@link com.rtsforeman.legacy.building.topdown.client.network.RtsClientNetworkHandlers#handleHistorySync} 调用。
     *
     * @param newUndoSize 服务端当前可撤销步数
     */
    public static void syncHistoryState(int newUndoSize) {
        // 始终更新缓存，避免在 INSTANCE 初始化前丢失同步包
        CACHED_UNDO_SIZE = newUndoSize;
        PlacementHistoryManager instance = INSTANCE;
        if (instance != null) {
            instance.undoSize = newUndoSize;
        }
    }

    // ===== 生命周期 =====

    /** 清空所有状态并释放绑定的 BuilderScreen 引用。 */
    public void clear() {
        this.screen = null;
        this.undoSize = 0;
        CACHED_UNDO_SIZE = 0;
        PlacementHistoryManager prev = INSTANCE;
        INSTANCE = null;
        if (prev != null && prev != this) {
            prev.screen = null;
            prev.undoSize = 0;
        }
    }

    public BuilderScreen getScreen() {
        return screen;
    }
}
