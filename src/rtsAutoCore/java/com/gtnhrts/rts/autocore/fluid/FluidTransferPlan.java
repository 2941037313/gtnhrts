package com.gtnhrts.rts.autocore.fluid;

import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.SlotRef;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Immutable arithmetic proposal; receipts, reservations and actual clicks are owned by later packages. */
public record FluidTransferPlan(
        long requestedMb,
        long movedMb,
        long remainderMb,
        long shortfallMb,
        List<FluidMove> moves,
        int shellsReturned,
        String errorCode) {
    private static final Pattern CODE = Pattern.compile("|RTS-RES-[0-9]{3}");

    /** A FluidMove is one planned whole/partial container operation; it is not an executed fact. */
    public record FluidMove(
            int index,
            SlotRef from,
            SlotRef to,
            FluidKey fluid,
            long mb,
            ItemKey containerItem,
            int containerCount,
            boolean wholeUnit) {
        public FluidMove {
            if (index < 0 || from == null || to == null || fluid == null) throw new IllegalArgumentException("move");
            if (mb <= 0L || containerCount < 1) throw new IllegalArgumentException("move amount/count");
        }
    }

    public FluidTransferPlan {
        if (requestedMb < 0L || movedMb < 0L || remainderMb < 0L || shortfallMb < 0L || shellsReturned < 0) {
            throw new IllegalArgumentException("negative plan quantity");
        }
        if (movedMb > requestedMb || remainderMb > requestedMb - movedMb) {
            throw new IllegalArgumentException("moved + remainder exceeds requested");
        }
        if (shortfallMb != requestedMb - movedMb - remainderMb) {
            throw new IllegalArgumentException("shortfall must equal requested - moved - remainder");
        }
        if (moves == null || errorCode == null || !CODE.matcher(errorCode).matches()) {
            throw new IllegalArgumentException("plan fields");
        }
        List<FluidMove> copy = new ArrayList<>(moves.size());
        for (int i = 0; i < moves.size(); i++) {
            FluidMove move = moves.get(i);
            if (move == null || move.index() != i) throw new IllegalArgumentException("contiguous move indices required");
            copy.add(move);
        }
        moves = List.copyOf(copy);
        long sum;
        try {
            sum = moves.stream().mapToLong(FluidMove::mb).reduce(0L, Math::addExact);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("move sum overflow");
        }
        if (sum != movedMb) throw new IllegalArgumentException("movedMb must equal sum of moves");
        if (sum <= 0L && shellsReturned != 0) throw new IllegalArgumentException("shells need emptied moves");
    }
}
