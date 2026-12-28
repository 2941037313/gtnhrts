package com.gtnhrts.rts.autocore.production.lp;

import com.gtnhrts.rts.api.plan.*;
import java.util.Objects;

/** Read-only restart decision: reuse the original order/table/amount, never resubmit or delete a file. */
public final class LpRestartPlanner {
    public record RestartPlan(boolean recoverable, LpOrder order, String code, boolean resubmit, boolean newOrder, boolean deleteFile) { }
    public RestartPlan plan(LpOrder persisted, LpOrderFile file, boolean sameWorld, boolean samePlayer,
            boolean sameTable, boolean tableConfirmed, boolean envAllowed, boolean orderEvidencePresent) {
        Objects.requireNonNull(persisted, "persisted");
        if (file == null || !file.matches(persisted) || !sameWorld || !samePlayer || !sameTable || !orderEvidencePresent)
            return new RestartPlan(false, persisted, "RTS-EXEC-021", false, false, false);
        if (persisted.state() == LpOrderState.RECORDED)
            return new RestartPlan(false, persisted, "RTS-EXEC-023", false, false, false);
        if (persisted.state() == LpOrderState.FULFILLED || persisted.state() == LpOrderState.TIMEOUT || persisted.state() == LpOrderState.STALE)
            return new RestartPlan(false, persisted, persisted.state() == LpOrderState.TIMEOUT ? "RTS-EXEC-022" : "", false, false, false);
        LpOrderState restored;
        if (!envAllowed || !tableConfirmed) restored = LpOrderState.WINDOW_INTERRUPTED;
        else if (persisted.state() == LpOrderState.PARTIAL) restored = LpOrderState.PARTIAL;
        else restored = LpOrderState.AWAITING;
        LpOrder same = persisted.state() == restored ? persisted : new LpOrder(persisted.orderId(), persisted.worldKey(), persisted.playerKey(),
                persisted.itemKey(), persisted.remaining(), persisted.tablePos(), restored, persisted.createdAtTick(),
                persisted.lastConfirmedTick(), persisted.orderFileRef());
        return new RestartPlan(envAllowed && tableConfirmed, same, envAllowed && tableConfirmed ? "" : "RTS-EXEC-021", false, false, false);
    }
}
