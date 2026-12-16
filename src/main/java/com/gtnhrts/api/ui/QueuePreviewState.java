package com.gtnhrts.api.ui;

/** 自动复算只替换完成的结果，首次打开或手动重扫才需要显示进度。 */
enum QueuePreviewState {
    IDLE, REQUESTED, REFRESHING;

    boolean showLoading(boolean hasPlan) {
        return this == REQUESTED || (this == REFRESHING && !hasPlan);
    }

    /** 后台遇到库存变化等下一次定时检查，不能把自动复算升级为连续的手动请求。 */
    boolean retryImmediately(boolean busy, boolean hasRows) {
        return this == REQUESTED && !busy && hasRows;
    }
}
