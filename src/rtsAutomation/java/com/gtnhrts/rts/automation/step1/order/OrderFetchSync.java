package com.gtnhrts.rts.automation.step1.order;

import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.TaskId;

/**
 * W5/W3 seam: notifies the real stock source after a craft order's {@code automation.fetch}
 * instruction reaches a terminal instruction result. It runs on the client main thread before the
 * driver re-evaluates its fetch deficit, so the stock view reflects the real transfer (or becomes
 * unknown on an unconfirmed result) instead of the pre-fetch counts.
 */
@FunctionalInterface
public interface OrderFetchSync {

    void afterFetch(TaskId taskId, InstructionStatus status, long tick);
}
