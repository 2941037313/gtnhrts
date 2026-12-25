package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.storage.TransferReceipt;
import java.util.List;
import java.util.Map;

/**
 * Architect-visible material sourcing seam. P042/P041 are not visible to rtsArchitect; the port
 * is injected. It never writes inventory directly or emits synthetic keys. Missing hand-selection
 * support must fail ready=false with NEED_SHARED_CHANGE in evidence.
 */
public interface WireMaterialPort {
    record PrepareResult(boolean ready, int shortage, List<TransferReceipt> receipts,
            Map<ItemKey, Integer> withdrawn) {
        public PrepareResult {
            receipts = List.copyOf(receipts);
            withdrawn = Map.copyOf(withdrawn);
            if (shortage < 0) throw new IllegalArgumentException("shortage");
        }
    }
    record HandResult(boolean ready, TransferReceipt receipt, String blockedReason) {
        public static HandResult unsupported() {
            return new HandResult(false, null, WireExecCodes.NEED_SHARED_CHANGE);
        }
    }
    record LeftoverResult(boolean confirmed, int returned, List<TransferReceipt> receipts) {
        public LeftoverResult { receipts = List.copyOf(receipts); if (returned < 0) throw new IllegalArgumentException("returned"); }
    }
    PrepareResult prepare(WireExecRequest request, Map<ItemKey, Integer> required);
    HandResult ensureHand(WireExecRequest request, ItemKey piece);
    LeftoverResult returnLeftover(WireExecRequest request, Map<ItemKey, Integer> leftover);
}
