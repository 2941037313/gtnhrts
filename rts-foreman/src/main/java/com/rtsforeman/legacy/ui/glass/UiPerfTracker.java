package com.rtsforeman.legacy.ui.glass;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 面向 UI 界面、模态窗与路由的轻量级、无刷屏首次打开性能遥测日志记录器。
 *
 * <p>每个客户端会话内对每个目标严格只输出一行标准格式的 {@code INFO} 日志：
 * {@code [GTNH-RTS][Perf] firstOpen target=<name> initMs=<x> frameMs=<y>}。</p>
 */
public final class UiPerfTracker {

    private static final Logger LOG = LogManager.getLogger("gtnhrts");
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    private UiPerfTracker() {}

    /** 快速 O(1) 检查，使高频渲染循环在目标首次打开已记录后直接跳过 nanoTime 采样。 */
    public static boolean hasLogged(String target) {
        return target != null && LOGGED.contains(target);
    }

    /**
     * 精确记录并输出一次 {@code target} 的首次打开/渲染耗时。
     *
     * @return 若本次调用输出了首次打开日志则返回 {@code true}；若此前已记录过则返回 {@code false}
     */
    public static boolean recordFirstOpen(String target, long initNanos, long frameNanos) {
        if (target == null || target.isEmpty() || !LOGGED.add(target)) {
            return false;
        }
        double initMs = Math.max(0L, initNanos) / 1_000_000.0;
        double frameMs = Math.max(0L, frameNanos) / 1_000_000.0;
        LOG.info(String.format(Locale.ROOT,
                "[GTNH-RTS][Perf] firstOpen target=%s initMs=%.2f frameMs=%.2f",
                target, initMs, frameMs));
        return true;
    }

    /** 清空已记录的目标集合（严格仅供无头单元测试使用）。 */
    public static void resetForTest() {
        LOGGED.clear();
    }
}
