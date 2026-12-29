package com.rtsforeman.legacy.task;

import java.util.List;

/**
 * 工单来源（端口）。core 只认这个接口；RTS 域的实现放 adapters.rts，
 * 以后自己的存储 / 工作流引擎实现换成别的 source。
 */
public interface WorkOrderSource {
    /** 稳定 id，如 rts.build。 */
    String id();

    /** 即时快照；抛异常由 TaskHub 捕获并记入 sourceErrors。 */
    List<WorkOrder> snapshot();
}
