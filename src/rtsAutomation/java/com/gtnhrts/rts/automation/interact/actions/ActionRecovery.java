package com.gtnhrts.rts.automation.interact.actions;

import java.util.LinkedHashMap;
import java.util.Map;

/** Pure receipt/result mapping helpers; recovery only reads current evidence, never replays input. */
public final class ActionRecovery {
    private ActionRecovery() { }

    /** A fresh evidence snapshot for reconciled receipts; original evidence is never overwritten. */
    public static ActionEvidence merge(ActionContext context, String... pairs) {
        Map<String, String> out = new LinkedHashMap<>(context.snapshotEvidence().entries());
        for (int i = 0; i + 1 < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return new ActionEvidence(out);
    }

    public static ActionReceipt uncertain(ActionContext context, String code, String reason) {
        return new ActionReceipt(context.instructionIdText(), context.kind(), ActionStatus.UNKNOWN,
                merge(context, "reconcile", reason, "replay", "forbidden"), context.tick(), code);
    }
}
