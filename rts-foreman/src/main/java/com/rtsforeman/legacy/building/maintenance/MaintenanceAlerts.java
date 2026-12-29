package com.rtsforeman.legacy.building.maintenance;

/**
 * S5 P1：告警去重（纯逻辑，无 Minecraft 依赖）。
 *
 * <p>规则层给出 {@link WatchEvaluation#alertRecommended}；服务层再按目标上的
 * {@code lastAlertedCode / lastAlertAt} 与 {@link MaintenancePolicy#alertCooldownMs} 去重：
 * 同一问题码在冷却期内不重发；换了一个问题码立刻允许；成功/恢复不告警。</p>
 */
public final class MaintenanceAlerts {
    private MaintenanceAlerts() {
    }

    /**
     * 若本次应当发布告警，则写入 watch 的 {@code lastAlertedCode / lastAlertAt} 并返回 true。
     * 否则什么都不改并返回 false。
     */
    public static boolean shouldPublish(StationWatch watch, WatchEvaluation evaluation, long now,
                                        MaintenancePolicy policy) {
        if (watch == null || evaluation == null || !evaluation.alertRecommended) return false;
        MaintenancePolicy p = policy == null ? MaintenancePolicy.defaults() : policy;
        String code = watch.lastIssueCode == null ? "" : watch.lastIssueCode;
        if (code.isEmpty()) code = evaluation.state == null ? "" : evaluation.state.name();
        boolean sameCode = !code.isEmpty() && code.equals(watch.lastAlertedCode);
        long cooldown = Math.max(0L, p.alertCooldownMs);
        if (sameCode && watch.lastAlertAt > 0L && now - watch.lastAlertAt < cooldown) return false;
        watch.lastAlertedCode = code;
        watch.lastAlertAt = now;
        return true;
    }
}
