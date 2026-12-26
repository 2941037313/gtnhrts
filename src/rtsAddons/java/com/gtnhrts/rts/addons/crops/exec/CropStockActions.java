package com.gtnhrts.rts.addons.crops.exec;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;

/** Injected C02-facing stock seam: seed-bank history is never consulted or counted as stock. */
public interface CropStockActions {
    record StockObservation(ItemKey token, boolean known, int available, int reservedByOthers,
            int reservedByThis, int keepLastSources) {
        public StockObservation {
            if (token == null || available < 0 || reservedByOthers < 0 || reservedByThis < 0
                    || keepLastSources < 0) throw new IllegalArgumentException("stock observation");
        }
        public int usable() { return known ? Math.max(0, available - reservedByOthers - reservedByThis) : 0; }
    }
    record Reservation(boolean confirmed, int reserved, int availableAfter, List<String> receiptIds, String detail) {
        public Reservation {
            if (reserved < 0 || availableAfter < 0 || detail == null) throw new IllegalArgumentException("reservation");
            receiptIds = List.copyOf(receiptIds == null ? List.of() : receiptIds);
        }
    }
    record Settlement(boolean confirmed, int consumed, int released, int remaining, List<String> receiptIds,
            String detail) {
        public Settlement {
            if (consumed < 0 || released < 0 || remaining < 0 || detail == null) {
                throw new IllegalArgumentException("settlement");
            }
            receiptIds = List.copyOf(receiptIds == null ? List.of() : receiptIds);
        }
    }
    StockObservation inspect(ItemKey token);
    Reservation reserveExact(String instructionId, String reservationId, ItemKey token, int amount);
    Settlement settle(String instructionId, String reservationId, ItemKey token, int consumed, int reserved);
}
