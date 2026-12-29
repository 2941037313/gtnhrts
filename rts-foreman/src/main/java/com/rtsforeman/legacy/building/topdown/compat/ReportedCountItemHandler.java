package com.rtsforeman.legacy.building.topdown.compat;

import com.rtsforeman.legacy.building.topdown.platform.storage.IItemHandler;

/** 允许虚拟槽报告超过原版栈上限的真实网络数量。 */
public interface ReportedCountItemHandler {
    long getReportedCount(int slot);
}
