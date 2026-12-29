package com.rtsforeman.legacy.building.maintenance;

import java.util.Objects;

/** 一条维护历史（持久化，每目标最多 {@link StationWatch#HISTORY_LIMIT} 条）。不可变。 */
public final class MaintenanceRecord {
    public final long time;
    public final String issueCode;
    public final String action;
    public final String outcome;
    public final String detail;

    public MaintenanceRecord(long time, String issueCode, String action, String outcome, String detail) {
        this.time = time;
        this.issueCode = issueCode == null ? "" : issueCode;
        this.action = action == null ? "" : action;
        this.outcome = outcome == null ? "" : outcome;
        this.detail = detail == null ? "" : detail;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MaintenanceRecord)) return false;
        MaintenanceRecord that = (MaintenanceRecord) o;
        return time == that.time && issueCode.equals(that.issueCode) && action.equals(that.action)
                && outcome.equals(that.outcome) && detail.equals(that.detail);
    }

    @Override
    public int hashCode() {
        return Objects.hash(time, issueCode, action, outcome, detail);
    }

    @Override
    public String toString() {
        return "MaintenanceRecord{" + time + ", " + issueCode + ", " + action + ", " + outcome + ", " + detail + '}';
    }
}
