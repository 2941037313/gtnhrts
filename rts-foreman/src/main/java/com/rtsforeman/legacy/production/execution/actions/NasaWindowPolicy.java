package com.rtsforeman.legacy.production.execution.actions;

import java.util.Arrays;

/** GS 桌面的配方格下标不是发给容器的点击编号（第 21 格先于第 7 格注册）。 */
final class NasaWindowPolicy {
    private NasaWindowPolicy() {}

    /** 数组按容器点击编号排列；玩家背包与结果格传 -1。布局不全、重号或未知时拒绝操作。 */
    static int[] byMatrixIndex(int[] matrixByClickSlot, int size) {
        if (matrixByClickSlot == null || size <= 0) return null;
        int[] clickByMatrix = new int[size + 1];
        Arrays.fill(clickByMatrix, -1);
        for (int click = 0; click < matrixByClickSlot.length; click++) {
            int index = matrixByClickSlot[click];
            if (index == -1) continue;
            if (index < 1 || index > size || clickByMatrix[index] >= 0) return null;
            clickByMatrix[index] = click;
        }
        for (int i = 1; i <= size; i++) if (clickByMatrix[i] < 0) return null;
        return clickByMatrix;
    }

    static boolean finishedBatch(boolean accepted, int before, int after, int expected,
                                 boolean allInputsConsumed, boolean cursorClear) {
        return accepted && expected > 0 && (long) after - before == expected && allInputsConsumed && cursorClear;
    }
}
