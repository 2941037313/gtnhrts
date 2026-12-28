package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.ledger.ClaimState;
import com.gtnhrts.rts.api.ledger.SupplyClaim;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.ProductionNeed;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Pure material gate: PENDING waits, AVAILABLE is consumed before dispatch, LOST blocks 033. */
public final class BuildMaterialGate {
    public record Decision(boolean ready, boolean waitRequired, boolean blocked, String code, String detail,
            List<ItemKey> consumeKeys) {
        public Decision {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(detail, "detail");
            consumeKeys = List.copyOf(Objects.requireNonNull(consumeKeys, "consumeKeys"));
        }
    }

    public Decision evaluate(WorkOrder order, List<SupplyClaim> claims) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(claims, "claims");
        if (order.stale()) return new Decision(false, false, true, "RTS-BLD-035", "order-stale", List.of());
        if (!order.materialKnown())
            return new Decision(false, true, false, "RTS-BLD-033", "stock-unknown", List.of());
        if (order.productionNeeds().isEmpty())
            return new Decision(true, false, false, "", "no-material-needs", List.of());
        List<ItemKey> consume = new ArrayList<>();
        boolean waiting = false;
        for (ProductionNeed need : order.productionNeeds()) {
            List<SupplyClaim> forKey = new ArrayList<>();
            for (SupplyClaim claim : claims)
                if (claim.key().equals(need.key())) forKey.add(claim);
            long consumed = 0L;
            boolean available = false;
            boolean pending = false;
            for (SupplyClaim claim : forKey) {
                consumed += Math.max(0L, claim.consumedAmount());
                if (claim.state() == ClaimState.AVAILABLE && claim.deliveredAmount() > 0L) available = true;
                else if (claim.state() == ClaimState.PENDING) pending = true;
            }
            if (consumed >= need.amount()) continue;
            if (available) {
                consume.add(need.key());
                continue;
            }
            if (pending) {
                waiting = true;
                continue;
            }
            return new Decision(false, false, true, "RTS-BLD-033", "production-missing", List.of());
        }
        if (!consume.isEmpty()) {
            consume.sort(Comparator.comparing(ItemKey::canonical));
            return new Decision(true, false, false, "", "consume-available", consume);
        }
        if (waiting) return new Decision(false, true, false, "RTS-BLD-033", "production-pending", List.of());
        return new Decision(true, false, false, "", "material-ready", List.of());
    }
}
