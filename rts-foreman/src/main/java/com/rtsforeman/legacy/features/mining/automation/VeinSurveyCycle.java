package com.rtsforeman.legacy.features.mining.automation;

/** 单个预测矿点的勘探状态。只有复查完成且实际采到过目标矿，才允许报采完。 */
final class VeinSurveyCycle {
    enum Decision { MINE, EXPAND, COMPLETE, EMPTY, UNLOADED, NO_PROGRESS }

    private final int initialCount;
    private boolean expanded;
    private boolean found;
    private int lastExpandedAttempt = -1;

    VeinSurveyCycle(int minedCount) {
        initialCount = minedCount;
    }

    int mined(int total) { return total - initialCount; }
    boolean expanded() { return expanded; }

    OrePocketSurvey start(MiningArea predicted, boolean variableHeight) {
        int pad = expanded ? 6 : 0;
        boolean fullHeight = expanded && variableHeight;
        return new OrePocketSurvey(predicted.west() - pad, predicted.east() + pad,
                predicted.north() - pad, predicted.south() + pad,
                fullHeight ? 1 : predicted.bottom() - (expanded ? 12 : 0),
                fullHeight ? 254 : predicted.top() + (expanded ? 12 : 0));
    }

    void routeFinished() { expanded = true; }

    Decision afterScan(int targets, boolean missing, int total) {
        if (targets > 0) {
            found = true;
            if (expanded) {
                if (total == lastExpandedAttempt) return Decision.NO_PROGRESS;
                lastExpandedAttempt = total;
            }
            return Decision.MINE;
        }
        if (!expanded) {
            expanded = true;
            return Decision.EXPAND;
        }
        if (missing) return Decision.UNLOADED;
        if (mined(total) > 0) return Decision.COMPLETE;
        return found ? Decision.NO_PROGRESS : Decision.EMPTY;
    }
}
