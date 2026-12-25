package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.DemolitionOrder;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.api.build.RepairCell;
import com.gtnhrts.rts.api.build.RepairOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Read-only diff factory; never executes, never writes a BuildPlan or modifies the source order. */
public final class RepairOrderFactory {
    private RepairOrderFactory() { }
    public static Optional<RepairOrder> from(DemolitionOrder order, List<DemolitionReceipt> receipts, BuildWorldView world, String reason) {
        Objects.requireNonNull(order); Objects.requireNonNull(receipts); Objects.requireNonNull(world);
        if (reason == null || reason.isBlank()) return Optional.empty();
        List<DemolitionReceipt> delivered = new ArrayList<>();
        for (DemolitionReceipt r : receipts) if (r != null && r.orderId().equals(order.orderId()) && (r.outcome() == DemolitionOutcome.REMOVED || r.outcome() == DemolitionOutcome.ALREADY_REMOVED) && r.evidence() != null && "true".equals(r.evidence().get("delivered"))) delivered.add(r);
        List<RepairCell> cells = new ArrayList<>();
        for (DemolitionTarget t : order.targets()) {
            boolean touched = delivered.stream().anyMatch(r -> r.target().equals(t.pos()) && r.expected().equals(t.expected()));
            if (!touched) continue;
            BlockIdentity now = world.blockAt(t.pos());
            if (now == null) continue; // unobservable current identity never guessed into repair
            if (!now.equals(t.expected())) cells.add(new RepairCell(t.pos(), now, t.expected()));
        }
        if (cells.isEmpty()) return Optional.empty();
        return Optional.of(new RepairOrder("repair:" + order.orderId() + ":" + reason, order.dimension(), order.orderId(), cells, reason));
    }
}
