package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.world.BlockPos3;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * S3：多方块控制器「StructureLib 原生自动搭建」的所有权/结果协调表（纯静态，客户端单例）。
 *
 * <p>两个 owner 会抢同一个控制器：</p>
 * <ul>
 *   <li>{@code TaskManager.tryAutoTriggerStructureLibBuild}：任意 survival-constructable 控制器的
 *       GhostProjection 放完后 12 tick 的通用自动触发（受全局开关控制）；</li>
 *   <li>S3 建设订单 {@link BuildOrderManager}：自己启动 {@code StructureLibAutoBuildAction} 并观察结果。</li>
 * </ul>
 *
 * <p>S3 订单选中控制器后立刻 {@link #claim}，{@code TaskManager} 的通用触发看到 {@link #isClaimed}
 * 就直接跳过（不再抢启动）。动作期间由 {@code TaskManager} 调用 {@link #progress} /
 * {@link #finish} 回报状态；{@link BuildOrderManager} 只读 {@link #claimOf} 的结果。
 * 订单成功/失败/取消/切维度时必须 {@link #release}。</p>
 *
 * <p>纯 Java：只依赖 {@link BlockPos3}，可无头单测。只在客户端线程写，但 map/字段用并发安全实现 +
 * volatile，避免跨线程读时看到半截状态。</p>
 */
public final class StructureBuildCoordinator {
    private StructureBuildCoordinator() {
    }

    public enum Phase {
        /** 已 claim，尚未真正启动 StructureLib 动作。 */
        CLAIMED,
        /** 动作已启动，正在搭建/核对中。 */
        RUNNING,
        /** 动作 DONE（控制器 GUI 确认结构成型）。 */
        DONE,
        /** 动作 FAILED / 被用户停止 / 被取消。 */
        FAILED
    }

    /** 单个控制器的 owner 与结果。 */
    public static final class Claim {
        public final BlockPos3 controller;
        public final String ownerOrderId;
        private volatile Phase phase = Phase.CLAIMED;
        private volatile String message = "";
        private volatile int clicks;

        Claim(BlockPos3 controller, String ownerOrderId) {
            this.controller = controller;
            this.ownerOrderId = ownerOrderId;
        }

        public Phase phase() {
            return phase;
        }

        public String message() {
            return message;
        }

        public int clicks() {
            return clicks;
        }

        public boolean isOwnedBy(String orderId) {
            return ownerOrderId != null && ownerOrderId.equals(orderId);
        }
    }

    private static final Map<BlockPos3, Claim> CLAIMS = new ConcurrentHashMap<>();

    /**
     * 认领控制器。同一个 owner 重复 claim 是幂等的（不会清掉已有结果）；被其它 owner 占用返回 false。
     */
    public static boolean claim(BlockPos3 controller, String ownerOrderId) {
        if (controller == null || ownerOrderId == null || ownerOrderId.trim().isEmpty()) return false;
        Claim existing = CLAIMS.get(controller);
        if (existing != null) return existing.isOwnedBy(ownerOrderId);
        Claim mine = new Claim(controller, ownerOrderId);
        Claim raced = CLAIMS.putIfAbsent(controller, mine);
        return raced == null || raced.isOwnedBy(ownerOrderId);
    }

    public static boolean isClaimed(BlockPos3 controller) {
        return controller != null && CLAIMS.containsKey(controller);
    }

    public static String ownerOf(BlockPos3 controller) {
        Claim c = controller == null ? null : CLAIMS.get(controller);
        return c == null ? null : c.ownerOrderId;
    }

    public static Claim claimOf(BlockPos3 controller) {
        return controller == null ? null : CLAIMS.get(controller);
    }

    /** 动作启动：CLAIMED → RUNNING（清掉上一次的 message/clicks）。未 claim 时返回 false。 */
    public static boolean start(BlockPos3 controller, String ownerOrderId) {
        Claim c = CLAIMS.get(controller);
        if (c == null || !c.isOwnedBy(ownerOrderId)) return false;
        c.phase = Phase.RUNNING;
        c.message = "";
        c.clicks = 0;
        return true;
    }

    /** 动作运行中：刷新轮数/状态文案（未 claim 或已终态时忽略）。 */
    public static void progress(BlockPos3 controller, int clicks, String message) {
        Claim c = controller == null ? null : CLAIMS.get(controller);
        if (c == null || c.phase == Phase.DONE || c.phase == Phase.FAILED) return;
        c.phase = Phase.RUNNING;
        c.clicks = Math.max(0, clicks);
        if (message != null) c.message = message;
    }

    /** 动作结束：DONE 或 FAILED（被用户停止也按 FAILED 记，reason 说明原因）。未 claim 时忽略。 */
    public static void finish(BlockPos3 controller, boolean success, String reason, int clicks) {
        Claim c = controller == null ? null : CLAIMS.get(controller);
        if (c == null) return;
        c.clicks = Math.max(0, clicks);
        c.message = reason == null ? "" : reason;
        c.phase = success ? Phase.DONE : Phase.FAILED;
    }

    /** 兼容别名：明确失败。 */
    public static void fail(BlockPos3 controller, String reason) {
        Claim c = controller == null ? null : CLAIMS.get(controller);
        if (c == null) return;
        c.message = reason == null ? "" : reason;
        c.phase = Phase.FAILED;
    }

    /** 释放 claim（owner 必须匹配）。返回是否释放成功。 */
    public static boolean release(BlockPos3 controller, String ownerOrderId) {
        if (controller == null) return false;
        Claim c = CLAIMS.get(controller);
        if (c == null) return false;
        if (!c.isOwnedBy(ownerOrderId)) return false;
        return CLAIMS.remove(controller, c);
    }

    /** 单测用：清空全部 claim。 */
    static void resetForTest() {
        CLAIMS.clear();
    }
}
