package com.rtsforeman.legacy.building.maintenance;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一次规则结算（观测 / 开始修复 / 修复结果）的结果快照。不可变。
 * {@code state} 是结算后的状态；{@code previousState} 是结算前的状态。
 */
public final class WatchEvaluation {
    public final WatchState previousState;
    public final WatchState state;
    /** 本次观测得出（或保留）的问题码，不含 null；始终是只读副本。 */
    public final List<WatchIssue> issues;
    public final String detail;
    public final long nextCheckAt;
    public final int consecutiveFailures;
    public final long cooldownUntil;
    public final boolean abandoned;
    /** 观测不可信（未加载 / 未同步 / 未探测）——绝不当成健康。 */
    public final boolean unknown;
    /** 已确认健康（issues 恰为 [OK]）。 */
    public final boolean healthy;
    public final boolean stateChanged;
    /** 规则层觉得值得告警（首次由好/未知转为问题、或修复失败）；服务层仍需按 cooldown 去重。 */
    public final boolean alertRecommended;

    WatchEvaluation(WatchState previousState, WatchState state, List<WatchIssue> issues, String detail,
                    long nextCheckAt, int consecutiveFailures, long cooldownUntil, boolean abandoned,
                    boolean unknown, boolean healthy, boolean stateChanged, boolean alertRecommended) {
        this.previousState = previousState == null ? WatchState.UNKNOWN : previousState;
        this.state = state == null ? WatchState.UNKNOWN : state;
        this.issues = issues == null ? Collections.<WatchIssue>emptyList()
                : Collections.unmodifiableList(new ArrayList<WatchIssue>(issues));
        this.detail = detail == null ? "" : detail;
        this.nextCheckAt = nextCheckAt;
        this.consecutiveFailures = consecutiveFailures;
        this.cooldownUntil = cooldownUntil;
        this.abandoned = abandoned;
        this.unknown = unknown;
        this.healthy = healthy;
        this.stateChanged = stateChanged;
        this.alertRecommended = alertRecommended;
    }

    public boolean hasIssue(WatchIssue issue) {
        return issue != null && issues.contains(issue);
    }

    public boolean isProblem() {
        return state.isProblem();
    }

    /** 问题码字符串列表（便于写日志 / 历史）。 */
    public List<String> issueCodes() {
        List<String> out = new ArrayList<>();
        for (WatchIssue issue : issues) out.add(issue.name());
        return out;
    }

    @Override
    public String toString() {
        return "WatchEvaluation{" + previousState + " -> " + state + ", issues=" + issues
                + ", failures=" + consecutiveFailures + ", abandoned=" + abandoned + '}';
    }
}
