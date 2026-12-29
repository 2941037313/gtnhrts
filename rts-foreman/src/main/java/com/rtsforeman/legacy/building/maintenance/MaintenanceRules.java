package com.rtsforeman.legacy.building.maintenance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * S5 维护的纯规则层（无 Minecraft 依赖，可无头单测）：
 * <ul>
 *   <li>{@link #evaluate(MaintenanceObservation)}：观测 → 问题码（null / 未知永远不给 OK）；</li>
 *   <li>{@link #classify(MaintenanceObservation, List)}：问题码 → 聚合 {@link WatchState}；</li>
 *   <li>{@link #observe(StationWatch, MaintenanceObservation, MaintenancePolicy)}：观测 + 之前状态 → 下一状态、
 *       计数 / 冷却 / nextCheckAt（并写回 watch）；</li>
 *   <li>{@link #beginRepair} / {@link #finishRepair}：动作层在开始 / 结束维修时调用，管理 attempts、退避与 abandoned。</li>
 * </ul>
 *
 * <p>读不到 / 未同步（{@code controllerErrors == null}、{@code controllerSynced != TRUE} 等）一律保守：
 * 不产生维修类问题码，也不产生 {@code OK}，状态为 UNKNOWN。只有“已确认健康”才给 OK。</p>
 */
public final class MaintenanceRules {
    /** 与 com.rtsforeman.legacy.world.ControllerStatus 一致（纯常量，避免规则层依赖 MC 相关类）。 */
    public static final int STRUCTURE_ERROR_BIT = 64;
    public static final int MAINTENANCE_ERROR_BITS = 63;

    private MaintenanceRules() {
    }

    // ------------------------------------------------------------------
    //  观测 → 问题码
    // ------------------------------------------------------------------

    /**
     * 根据一次观测得出问题码列表。顺序稳定：存在类优先（UNLOADED / MISSING / REPLACED 直接返回），
     * 其后是身份/权限、控制器、堵塞、电力；只有“已确认健康”时才是单元素列表 [OK]；
     * 无法确认时返回空列表（调用方据此得到 UNKNOWN）。
     */
    public static List<WatchIssue> evaluate(MaintenanceObservation o) {
        List<WatchIssue> issues = new ArrayList<>();
        if (o == null || o.presence == null) return issues;

        switch (o.presence) {
            case UNLOADED:
                issues.add(WatchIssue.CHUNK_UNLOADED);
                return issues;
            case MISSING:
                issues.add(WatchIssue.BLOCK_GONE);
                return issues;
            case REPLACED:
                issues.add(WatchIssue.BLOCK_REPLACED);
                return issues;
            case PRESENT:
            default:
                break;
        }

        // 已加载且方块在：先确认身份。身份未知 → 不判好也不判坏；身份不符 → 视作已换。
        if (Boolean.FALSE.equals(o.identityMatches)) {
            issues.add(WatchIssue.BLOCK_REPLACED);
            return issues;
        }
        if (!Boolean.TRUE.equals(o.identityMatches)) return issues;

        if (Boolean.FALSE.equals(o.stationPermitted)) issues.add(WatchIssue.STATION_NOT_PERMITTED);
        if (Boolean.FALSE.equals(o.deviceSupported)) issues.add(WatchIssue.DEVICE_UNSUPPORTED);

        boolean structureBroken = false;
        if (Boolean.TRUE.equals(o.multiblock)) {
            boolean synced = Boolean.TRUE.equals(o.controllerSynced) && o.controllerErrors != null;
            if (synced) {
                int errors = o.controllerErrors;
                boolean maintenanceBits = (errors & MAINTENANCE_ERROR_BITS) != 0;
                structureBroken = (errors & STRUCTURE_ERROR_BIT) != 0;
                if (structureBroken) issues.add(WatchIssue.STRUCTURE_BROKEN);

                if (maintenanceBits) {
                    if (structureBroken) {
                        // 结构已坏：不产生“可自动维修”的 MAINTENANCE_REQUIRED；只在明确缺仓时补一条说明。
                        if (Boolean.FALSE.equals(o.hatchPresent) || Boolean.FALSE.equals(o.hatchPermitted)) {
                            issues.add(WatchIssue.MAINTENANCE_HATCH_MISSING);
                        }
                    } else if (Boolean.TRUE.equals(o.maintenanceConfirmed)) {
                        if (Boolean.FALSE.equals(o.hatchPresent) || Boolean.FALSE.equals(o.hatchPermitted)) {
                            issues.add(WatchIssue.MAINTENANCE_HATCH_MISSING);
                        } else {
                            issues.add(WatchIssue.MAINTENANCE_REQUIRED);
                            if (!hasRepairToolInInventory(o)) issues.add(WatchIssue.REPAIR_TOOL_MISSING);
                        }
                    } else if (Boolean.FALSE.equals(o.maintenanceConfirmed)) {
                        // 有维护错误位、结构没坏，但 doesMultiblockNeedMaintenance 为 false：仓缺失/不许可/不是维护仓。
                        issues.add(WatchIssue.MAINTENANCE_HATCH_MISSING);
                    } else if (Boolean.FALSE.equals(o.hatchPresent) || Boolean.FALSE.equals(o.hatchPermitted)) {
                        // 还没确认是否可修，但仓明确不可用：先报告，不给维修动作。
                        issues.add(WatchIssue.MAINTENANCE_HATCH_MISSING);
                    }
                }

                // 其余位（不在 63 / 64 里）不解释，统一记 “其它控制器错误”。
                if (errors != 0 && !maintenanceBits && !structureBroken) {
                    issues.add(WatchIssue.CONTROLLER_ERROR_OTHER);
                }
                if (!structureBroken && Boolean.FALSE.equals(o.powerSwitchOn)) {
                    issues.add(WatchIssue.WORK_DISABLED);
                }
            }
        }

        if (Boolean.TRUE.equals(o.outputBlocked)) issues.add(WatchIssue.OUTPUT_BLOCKED);
        if (Boolean.TRUE.equals(o.underpowered)) {
            issues.add(WatchIssue.UNDERPOWERED);
        } else if (isPowerSuspected(o)) {
            issues.add(WatchIssue.POWER_SUSPECTED);
        }

        if (issues.isEmpty() && isConfirmedHealthy(o)) issues.add(WatchIssue.OK);
        return issues;
    }

    /**
     * 只有“已确认健康”才是 true：
     * 在场 + 身份相符 + 未受限；GT 多方块还必须是同步成功、errors == 0 且 powerSwitch 为 on。
     */
    public static boolean isConfirmedHealthy(MaintenanceObservation o) {
        if (o == null || o.presence != MaintenanceObservation.Presence.PRESENT) return false;
        if (!Boolean.TRUE.equals(o.identityMatches)) return false;
        if (Boolean.FALSE.equals(o.stationPermitted) || Boolean.FALSE.equals(o.deviceSupported)) return false;
        if (Boolean.TRUE.equals(o.multiblock)) {
            if (!Boolean.TRUE.equals(o.controllerSynced) || o.controllerErrors == null) return false;
            if (o.controllerErrors != 0) return false;
            return Boolean.TRUE.equals(o.powerSwitchOn);
        }
        // 非多方块不需要控制器深测；multiblock 未知（null）不能确认。
        return Boolean.FALSE.equals(o.multiblock);
    }

    /** 疑似缺电：显式标记，或单方块“有输入、没在跑、缓存空且有容量”。仅报告，不是确诊。 */
    public static boolean isPowerSuspected(MaintenanceObservation o) {
        if (o == null) return false;
        if (Boolean.TRUE.equals(o.underpowered)) return false;
        if (Boolean.TRUE.equals(o.powerSuspect)) return true;
        if (o.storedEu == null || o.euCapacity == null) return false;
        if (o.euCapacity <= 0L || o.storedEu > 0L) return false;
        if (Boolean.TRUE.equals(o.active)) return false;
        return Boolean.TRUE.equals(o.hasInputs);
    }

    public static boolean hasRepairToolInInventory(MaintenanceObservation o) {
        return o != null && (Boolean.TRUE.equals(o.toolboxInInventory) || Boolean.TRUE.equals(o.ductTapeInInventory));
    }

    public static boolean hasRepairToolInStorage(MaintenanceObservation o) {
        return o != null && (Boolean.TRUE.equals(o.toolboxInStorage) || Boolean.TRUE.equals(o.ductTapeInStorage));
    }

    public static boolean hasMalletInInventory(MaintenanceObservation o) {
        return o != null && Boolean.TRUE.equals(o.malletInInventory);
    }

    public static boolean hasMalletInStorage(MaintenanceObservation o) {
        return o != null && Boolean.TRUE.equals(o.malletInStorage);
    }

    /**
     * S5 P2：是否允许现在发起一次自动维修（调用方仍需检查全局空闲门并真正启动动作）。
     * 需要：目标启用 + 目标自动维护开 + 全局 autoRepair 开 + 当前状态 NEED_MAINTENANCE + 未放弃 +
     * 不在冷却期 + 本次观测已确诊 MAINTENANCE_REQUIRED（结构未坏、维护仓合法）+ 手上有可用工具。
     */
    public static boolean canAutoRepair(StationWatch watch, MaintenanceObservation o, MaintenancePolicy policy,
                                        long now) {
        if (watch == null || o == null) return false;
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        if (!watch.enabled || !watch.autoMaintenance || !p.autoRepair) return false;
        if (watch.abandoned || watch.state != WatchState.NEED_MAINTENANCE) return false;
        if (now < watch.cooldownUntil) return false;
        List<WatchIssue> issues = evaluate(o);
        if (!issues.contains(WatchIssue.MAINTENANCE_REQUIRED)) return false;
        if (issues.contains(WatchIssue.STRUCTURE_BROKEN)) return false;
        return hasRepairToolInInventory(o);
    }

    /**
     * S5 P2：已确诊需要维修、手上没有可用工具、但仓储里有候选 → 允许发起一次取工具（空闲门由调用方检查）。
     */
    public static boolean needsToolFetch(StationWatch watch, MaintenanceObservation o, MaintenancePolicy policy,
                                         long now) {
        if (watch == null || o == null) return false;
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        if (!watch.enabled || !watch.autoMaintenance || !p.autoRepair) return false;
        if (watch.abandoned || watch.state != WatchState.NEED_MAINTENANCE) return false;
        if (now < watch.cooldownUntil) return false;
        List<WatchIssue> issues = evaluate(o);
        if (!issues.contains(WatchIssue.MAINTENANCE_REQUIRED)) return false;
        if (issues.contains(WatchIssue.STRUCTURE_BROKEN)) return false;
        if (hasRepairToolInInventory(o)) return false;
        return issues.contains(WatchIssue.REPAIR_TOOL_MISSING) && hasRepairToolInStorage(o);
    }

    // ------------------------------------------------------------------
    //  问题码 → 聚合状态
    // ------------------------------------------------------------------

    /**
     * 聚合健康态：多个问题同时出现时按严重度取一个主状态。
     * 优先级：未加载 → 缺失 → 已替换 → 结构坏 → 需维护 → 缺维护仓 → 关机 → 供电 → 其它受阻 → OK → 未知。
     */
    public static WatchState classify(MaintenanceObservation o, List<WatchIssue> issues) {
        if (o == null) return WatchState.UNKNOWN;
        List<WatchIssue> its = issues == null ? evaluate(o) : issues;
        if (its.contains(WatchIssue.CHUNK_UNLOADED)) return WatchState.UNKNOWN;
        if (its.contains(WatchIssue.BLOCK_GONE)) return WatchState.MISSING;
        if (its.contains(WatchIssue.BLOCK_REPLACED)) return WatchState.CHANGED;
        if (its.contains(WatchIssue.STRUCTURE_BROKEN)) return WatchState.BLOCKED;
        if (its.contains(WatchIssue.MAINTENANCE_REQUIRED)) return WatchState.NEED_MAINTENANCE;
        if (its.contains(WatchIssue.MAINTENANCE_HATCH_MISSING)) return WatchState.BLOCKED;
        if (its.contains(WatchIssue.WORK_DISABLED)) return WatchState.DISABLED;
        if (its.contains(WatchIssue.UNDERPOWERED) || its.contains(WatchIssue.POWER_SUSPECTED)) return WatchState.UNPOWERED;
        if (its.contains(WatchIssue.OUTPUT_BLOCKED) || its.contains(WatchIssue.CONTROLLER_ERROR_OTHER)
                || its.contains(WatchIssue.STATION_NOT_PERMITTED) || its.contains(WatchIssue.DEVICE_UNSUPPORTED)) {
            return WatchState.BLOCKED;
        }
        if (its.contains(WatchIssue.OK)) return WatchState.HEALTHY;
        return WatchState.UNKNOWN;
    }

    // ------------------------------------------------------------------
    //  观测结算
    // ------------------------------------------------------------------

    /**
     * 用一次观测结算 watch：写回 state / detail / lastCheckedAt / nextCheckAt / consecutiveFailures /
     * cooldownUntil / abandoned / lastHealth。不碰动作结果计数（那是 beginRepair/finishRepair 的职责），
     * 但健康的确认会清零计数与 abandoned。
     *
     * <p>未知（未加载 / 未同步 / 未探测）→ state=UNKNOWN、保留计数与 cooldown、nextCheckAt 用 unknownRetryMs；
     * 暂停（enabled=false）→ 不换状态、不推进时间。</p>
     */
    public static WatchEvaluation observe(StationWatch watch, MaintenanceObservation obs, MaintenancePolicy policy) {
        if (watch == null) throw new IllegalArgumentException("watch must not be null");
        if (obs == null) throw new IllegalArgumentException("observation must not be null");
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        long now = obs.sampledAt;

        WatchState previous = watch.state == null ? WatchState.UNKNOWN : watch.state;
        if (!watch.enabled || previous == WatchState.PAUSED) {
            if (!watch.enabled) {
                boolean changed = previous != WatchState.PAUSED;
                watch.state = WatchState.PAUSED;
                if (changed) watch.stateSince = now;
                return new WatchEvaluation(previous, WatchState.PAUSED, Collections.<WatchIssue>emptyList(),
                        watch.detail, watch.nextCheckAt, watch.consecutiveFailures, watch.cooldownUntil,
                        watch.abandoned, false, false, changed, false);
            }
            // enabled 但状态仍是 PAUSED（外部直接改字段）：按 UNKNOWN 继续结算。
            previous = WatchState.UNKNOWN;
            watch.state = WatchState.UNKNOWN;
        }

        List<WatchIssue> issues = evaluate(obs);
        WatchState classified = classify(obs, issues);
        boolean unknown = classified == WatchState.UNKNOWN;
        boolean healthy = classified == WatchState.HEALTHY;

        // 动作进行中：除“已确认健康”外不改写状态，等 finishRepair 收尾。
        if (previous == WatchState.REPAIRING && !healthy) {
            watch.lastCheckedAt = now;
            watch.nextCheckAt = p.nextCheckAfterHealthy(now);
            return new WatchEvaluation(previous, WatchState.REPAIRING, issues,
                    issues.isEmpty() ? watch.detail : describe(issues, unknown), watch.nextCheckAt,
                    watch.consecutiveFailures, watch.cooldownUntil, watch.abandoned, unknown, false, false, false);
        }

        WatchState nextState = classified;
        int failures = watch.consecutiveFailures;
        long cooldown = watch.cooldownUntil;
        boolean abandoned = watch.abandoned;
        long nextCheckAt;

        if (unknown) {
            nextState = WatchState.UNKNOWN;
            nextCheckAt = p.nextCheckAfterUnknown(now);
        } else if (healthy) {
            nextState = WatchState.HEALTHY;
            failures = 0;
            cooldown = 0L;
            abandoned = false;
            watch.repairAttempts = 0;
            nextCheckAt = p.nextCheckAfterHealthy(now);
        } else {
            if (classified == WatchState.NEED_MAINTENANCE
                    && (abandoned || failures >= Math.max(1, p.maxConsecutiveFailures))) {
                nextState = WatchState.REPAIR_FAILED;
                abandoned = true;
            }
            nextCheckAt = p.nextCheckAfterProblem(now, cooldown);
        }

        boolean changed = nextState != previous;
        watch.state = nextState;
        if (changed) watch.stateSince = now;
        if (!unknown) watch.lastHealth = nextState;
        watch.lastCheckedAt = now;
        watch.nextCheckAt = nextCheckAt;
        watch.consecutiveFailures = failures;
        watch.cooldownUntil = cooldown;
        watch.abandoned = abandoned;
        watch.detail = describe(issues, unknown);
        watch.lastIssueCode = primaryIssue(issues);

        boolean alert = changed && !unknown && nextState.isProblem()
                && (!previous.isProblem() || nextState == WatchState.REPAIR_FAILED);
        return new WatchEvaluation(previous, nextState, issues, watch.detail, nextCheckAt, failures, cooldown,
                abandoned, unknown, healthy, changed, alert);
    }

    // ------------------------------------------------------------------
    //  动作结果（attempts / 退避 / abandoned）
    // ------------------------------------------------------------------

    /**
     * 开始一次维修动作：仅当目标 enabled、自动维护开着、全局 autoRepair 开着、状态为 NEED_MAINTENANCE
     * 且未 abandoned 时生效。生效时 repairAttempts++、lastAttemptAt=now、state=REPAIRING。
     */
    public static WatchEvaluation beginRepair(StationWatch watch, long now, MaintenancePolicy policy) {
        if (watch == null) throw new IllegalArgumentException("watch must not be null");
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        WatchState previous = watch.state == null ? WatchState.UNKNOWN : watch.state;
        boolean allowed = watch.enabled && watch.autoMaintenance && p.autoRepair
                && previous == WatchState.NEED_MAINTENANCE && !watch.abandoned;
        if (!allowed) {
            return new WatchEvaluation(previous, previous, Collections.<WatchIssue>emptyList(), watch.detail,
                    watch.nextCheckAt, watch.consecutiveFailures, watch.cooldownUntil, watch.abandoned,
                    previous == WatchState.UNKNOWN, false, false, false);
        }
        watch.state = WatchState.REPAIRING;
        watch.stateSince = now;
        watch.lastAttemptAt = now;
        watch.repairAttempts = watch.repairAttempts + 1;
        watch.lastCheckedAt = now;
        watch.nextCheckAt = p.nextCheckAfterHealthy(now);
        return new WatchEvaluation(previous, WatchState.REPAIRING, Collections.<WatchIssue>emptyList(), watch.detail,
                watch.nextCheckAt, watch.consecutiveFailures, watch.cooldownUntil, watch.abandoned,
                false, false, true, false);
    }

    /**
     * 结束一次维修动作（仅从 REPAIRING 生效）。
     * 成功：清空 consecutiveFailures / repairAttempts / abandoned，进入 HEALTHY，冷却 repairSuccessCooldownMs。
     * 失败：consecutiveFailures++，退避 min(max, base * 2^(n-1))；达到上限 → REPAIR_FAILED 且 abandoned=true，
     * 不再自动重试。失败但未达上限 → 回到 NEED_MAINTENANCE，nextCheckAt 不早于 cooldownUntil。
     *
     * <p>注意：调用方必须只有在校验“错误位已清”之后才能传 success=true；本方法不自己读世界。</p>
     */
    public static WatchEvaluation finishRepair(StationWatch watch, boolean success, String detail, long now,
                                               MaintenancePolicy policy) {
        if (watch == null) throw new IllegalArgumentException("watch must not be null");
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        WatchState previous = watch.state == null ? WatchState.UNKNOWN : watch.state;
        if (previous != WatchState.REPAIRING) {
            return new WatchEvaluation(previous, previous, Collections.<WatchIssue>emptyList(), watch.detail,
                    watch.nextCheckAt, watch.consecutiveFailures, watch.cooldownUntil, watch.abandoned,
                    previous == WatchState.UNKNOWN, previous == WatchState.HEALTHY, false, false);
        }
        if (success) {
            watch.state = WatchState.HEALTHY;
            watch.stateSince = now;
            watch.lastHealth = WatchState.HEALTHY;
            watch.consecutiveFailures = 0;
            watch.repairAttempts = 0;
            watch.abandoned = false;
            watch.cooldownUntil = now + Math.max(0L, p.repairSuccessCooldownMs);
            watch.lastCheckedAt = now;
            watch.nextCheckAt = Math.max(p.nextCheckAfterHealthy(now), watch.cooldownUntil);
            watch.detail = detail == null || detail.isEmpty() ? WatchIssue.OK.label() : detail;
            watch.lastIssueCode = WatchIssue.OK.name();
            return new WatchEvaluation(previous, WatchState.HEALTHY,
                    Collections.singletonList(WatchIssue.OK), watch.detail, watch.nextCheckAt, 0,
                    watch.cooldownUntil, false, false, true, true, false);
        }

        int failures = watch.consecutiveFailures + 1;
        int max = Math.max(1, p.maxConsecutiveFailures);
        if (failures > max) failures = max;
        watch.consecutiveFailures = failures;
        watch.cooldownUntil = now + p.cooldownFor(failures);
        boolean abandoned = failures >= max;
        watch.abandoned = abandoned;
        watch.state = abandoned ? WatchState.REPAIR_FAILED : WatchState.NEED_MAINTENANCE;
        watch.stateSince = now;
        watch.lastCheckedAt = now;
        watch.nextCheckAt = Math.max(now + Math.max(0L, p.shallowIntervalMs), watch.cooldownUntil);
        watch.detail = detail == null || detail.isEmpty()
                ? (abandoned ? "自动修复已放弃" : "修复失败，等待冷却后重试") : detail;
        return new WatchEvaluation(previous, watch.state, Collections.<WatchIssue>emptyList(), watch.detail,
                watch.nextCheckAt, failures, watch.cooldownUntil, abandoned, false, false, true, true);
    }

    // ------------------------------------------------------------------
    //  内部工具
    // ------------------------------------------------------------------

    private static String describe(List<WatchIssue> issues, boolean unknown) {
        if (issues == null || issues.isEmpty()) {
            return unknown ? "无法确认健康状态（未探测或控制器未同步）" : "";
        }
        if (issues.contains(WatchIssue.OK) && issues.size() == 1) return WatchIssue.OK.label();
        StringBuilder sb = new StringBuilder();
        for (WatchIssue issue : issues) {
            if (issue == WatchIssue.OK) continue;
            if (sb.length() > 0) sb.append("；");
            sb.append(issue.label());
        }
        return sb.length() == 0 ? "" : sb.toString();
    }

    private static String primaryIssue(List<WatchIssue> issues) {
        if (issues == null || issues.isEmpty()) return "";
        for (WatchIssue issue : issues) {
            if (issue != WatchIssue.OK) return issue.name();
        }
        return issues.contains(WatchIssue.OK) ? WatchIssue.OK.name() : "";
    }
}
