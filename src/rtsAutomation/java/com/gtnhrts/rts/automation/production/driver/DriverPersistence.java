package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Persistence seam stores only order intent/baseline/progress/receipt refs/planGeneration, never Plan/stages/stations. */
public interface DriverPersistence {
    record ReceiptRef(String receiptId, ReceiptKind kind, String key, int expected, int observed,
            ReceiptStatus status, long observedTick) { }
    record Record(ProductionOrder order, List<ReceiptRef> receipts) {
        public Record {
            Objects.requireNonNull(order, "order");
            receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
        }
    }
    Optional<Record> load(String orderId);
    void save(Record record) throws DriverPersistence.Failure;
    final class Failure extends Exception {
        public final String code;
        public Failure(String code) { super(code); this.code = code; }
    }
    /** Process-memory neutral fake for tests only; not a durable production format. */
    final class InMemory implements DriverPersistence {
        private final Map<String,Record> records = new LinkedHashMap<>();
        public synchronized Optional<Record> load(String orderId) { return Optional.ofNullable(records.get(orderId)); }
        public synchronized void save(Record record) { records.put(record.order().orderId(), record); }
    }
}
