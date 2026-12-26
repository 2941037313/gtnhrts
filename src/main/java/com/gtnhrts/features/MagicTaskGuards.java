package com.gtnhrts.features;

import com.gtnhrts.world.BlockPos3;

import java.util.List;

/**
 * 专项魔法自动化（血魔法、植物魔法、TC4 坩埚与注魔）共用的纯 Java 守卫策略：
 * <ol>
 *   <li>显式目标解析：仅当 {@code preferred == null} 时才自动匹配首台可用设备；显式指定不可用目标必须直接失败，绝不静默切换。</li>
 *   <li>并发互斥与状态隔离：{@code start} 与 {@code resume} 均强制互斥（含同类型重复启动）；拒绝或对空闲/暂停任务点停时绝不打断其他正在运行的任务、导航或容器。</li>
 *   <li>UI 下拉选中态检测：已选设备失效/被禁时显式标记失效，不默默切换为列表首项。</li>
 * </ol>
 */
public final class MagicTaskGuards {
    private MagicTaskGuards() {}

    /** 已完成容器点击，关窗后的玩家槽位数据仍可能在路上，等这次同步后再换快捷栏。 */
    public static final int AFTER_CONTAINER_TICKS = 6;

    public enum TargetError {
        NONE,
        PREFERRED_DENIED,
        PREFERRED_MISSING,
        NO_AVAILABLE
    }

    public static final class TargetResolution {
        public final BlockPos3 target;
        public final TargetError error;

        public TargetResolution(BlockPos3 target, TargetError error) {
            this.target = target;
            this.error = error;
        }

        public boolean isOk() {
            return error == TargetError.NONE && target != null;
        }
    }

    /**
     * 解析目标机器坐标：
     * <ul>
     *   <li>{@code preferred != null}：只允许使用该指定坐标；若无权限或方块实体不存在，直接失败，绝不回退到其他可用机器。</li>
     *   <li>{@code preferred == null}：自动选用 {@code availableCandidates} 中的第一台可用设备。</li>
     * </ul>
     */
    public static TargetResolution resolveTarget(BlockPos3 preferred,
                                                 boolean preferredPermitted,
                                                 boolean preferredExists,
                                                 List<BlockPos3> availableCandidates) {
        if (preferred != null) {
            if (!preferredPermitted) {
                return new TargetResolution(null, TargetError.PREFERRED_DENIED);
            }
            if (!preferredExists) {
                return new TargetResolution(null, TargetError.PREFERRED_MISSING);
            }
            return new TargetResolution(preferred, TargetError.NONE);
        }
        if (availableCandidates != null && !availableCandidates.isEmpty() && availableCandidates.get(0) != null) {
            return new TargetResolution(availableCandidates.get(0), TargetError.NONE);
        }
        return new TargetResolution(null, TargetError.NO_AVAILABLE);
    }

    public enum ConcurrencyDecision {
        ALLOW,
        REJECT_SELF_ALREADY_ACTIVE,
        REJECT_OTHER_TASK_ACTIVE,
        REJECT_NOT_PAUSED
    }

    /** {@code start} 入口互斥判定：禁止同类型重复启动覆盖状态，也禁止与其他活跃自动化并发。 */
    public static ConcurrencyDecision checkStart(boolean selfActive, boolean anyAutoControlActive) {
        if (selfActive) return ConcurrencyDecision.REJECT_SELF_ALREADY_ACTIVE;
        if (anyAutoControlActive) return ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE;
        return ConcurrencyDecision.ALLOW;
    }

    /** {@code resume} 入口互斥判定：仅在自身处于 PAUSED 且当前没有任何其他活跃自动化任务时允许恢复。 */
    public static ConcurrencyDecision checkResume(boolean selfPaused, boolean anyAutoControlActive) {
        if (!selfPaused) return ConcurrencyDecision.REJECT_NOT_PAUSED;
        if (anyAutoControlActive) return ConcurrencyDecision.REJECT_OTHER_TASK_ACTIVE;
        return ConcurrencyDecision.ALLOW;
    }

    /** 仅当本任务自身正处于活跃执行态时，停止操作才可取消共享导航/容器动作；空闲或暂停态停止绝不干扰其他任务。 */
    public static boolean shouldCancelSharedResourcesOnStop(boolean wasSelfActive) {
        return wasSelfActive;
    }

    /** 检查 UI 中已显式选定的目标设备是否已从可用列表中失效（失踪/被禁用/超出工作区）。 */
    public static boolean isSelectedTargetInvalid(BlockPos3 selectedPos, List<BlockPos3> availablePositions) {
        if (selectedPos == null) return false;
        if (availablePositions == null || availablePositions.isEmpty()) return true;
        return !availablePositions.contains(selectedPos);
    }

    /** During an order, a filter that hides its recipe must not highlight a different one. */
    public static String selectFilteredId(String currentId, List<String> filteredIds, String orderId) {
        if (orderId == null) return selectFilteredId(currentId, filteredIds);
        return filteredIds != null && filteredIds.contains(orderId) ? orderId : "";
    }

    /** 仅在当前已过滤列表中维持或初始化选中项；过滤结果为空时必须清空选择，绝不保留先前隐藏条目。 */
    public static String selectFilteredId(String currentSelectedId, List<String> filteredIds) {
        if (filteredIds == null || filteredIds.isEmpty()) return "";
        if (currentSelectedId != null && !currentSelectedId.isEmpty() && filteredIds.contains(currentSelectedId)) {
            return currentSelectedId;
        }
        return filteredIds.get(0);
    }
}
