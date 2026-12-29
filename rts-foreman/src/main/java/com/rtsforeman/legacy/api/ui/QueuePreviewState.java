package com.rtsforeman.legacy.api.ui;

/** 自动复算只替换完成的结果，首次打开或手动重扫才需要显示进度。 */
enum QueuePreviewState {
    IDLE, REQUESTED, REFRESHING;

    // 给很快完成的订单留出一次正常刷新时间，不让初步诊断在最终结果前闪现。
    static final long CHECK_INTERVAL_NANOS = 400_000_000L;
    static long refreshDelay(boolean alreadyShowingSnapshot) {
        return alreadyShowingSnapshot ? 2_000_000_000L : CHECK_INTERVAL_NANOS;
    }

    boolean showLoading(boolean hasPlan) {
        return this == REQUESTED || (this == REFRESHING && !hasPlan);
    }

    /** 只对用户刚改过的订单立即重试。单纯的库存变化始终等下一次定时检查。 */
    boolean retryImmediately(boolean busy, boolean hasRows) {
        return this == REQUESTED && !busy && hasRows;
    }
}
