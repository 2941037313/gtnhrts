package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.core.store.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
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
    /**
     * Real P009-backed intent store. One key per encoded orderId under the injected scope; uses
     * StoreHandle.load/currentChecksum/save CAS only. It never writes files or stores Plan/stage.
     */
    final class P009Store implements DriverPersistence {
        private static final String KIND = "queue";
        private final DataStore store; private final ScopeId scope; private final Map<String,String> checksums = new HashMap<>();
        public P009Store(DataStore store, ScopeId scope) { this.store = Objects.requireNonNull(store, "store"); this.scope = Objects.requireNonNull(scope, "scope"); }
        private DataKey key(String orderId) { return new DataKey(scope, DataKey.NO_DIMENSION, KIND,
                HexFormat.of().formatHex(orderId.getBytes(StandardCharsets.UTF_8))); }
        public Optional<Record> load(String orderId) {
            StoreHandle<Record> handle = store.handle(key(orderId), new RecordCodec(scope));
            try {
                Optional<Record> loaded = handle.load();
                if (loaded.isEmpty()) return Optional.empty();
                Optional<String> checksum = handle.currentChecksum();
                if (checksum.isEmpty() || checksum.get().isBlank()) throw new IllegalStateException("RTS-DATA-001 missing checksum");
                checksums.put(orderId, checksum.get()); return loaded;
            } catch (DataStoreException failure) { throw new IllegalStateException(failure.code(), failure); }
            finally { handle.close(); }
        }
        public void save(Record record) throws DriverPersistence.Failure {
            Objects.requireNonNull(record, "record"); String id = record.order().orderId();
            StoreHandle<Record> handle = store.handle(key(id), new RecordCodec(scope));
            try {
                String next = handle.save(record, checksums.get(id));
                if (next == null || next.isBlank()) throw new DriverPersistence.Failure("RTS-DATA-001");
                checksums.put(id, next);
            } catch (DataStoreException failure) { throw new DriverPersistence.Failure(failure.code()); }
            catch (IllegalArgumentException invalid) { throw new DriverPersistence.Failure("RTS-EXEC-025"); }
            finally { handle.close(); }
        }
        private static final class RecordCodec implements Codec<Record> {
            private final ScopeId scope; private RecordCodec(ScopeId scope) { this.scope = scope; }
            public int dataVersion() { return 1; }
            public Json encode(EncodeContext context, Record value) {
                ProductionOrder o = value.order(); Map<String,Json> f = new LinkedHashMap<>();
                f.put("orderId", new Json.Str(o.orderId())); f.put("taskId", new Json.Str(o.taskId()));
                f.put("entryId", new Json.Str(o.entryId())); f.put("targetKey", new Json.Str(o.targetKey()));
                f.put("targetCount", new Json.Num(BigDecimal.valueOf(o.targetCount())));
                f.put("confirmedProduced", new Json.Num(BigDecimal.valueOf(o.confirmedProduced())));
                f.put("state", new Json.Str(o.state().name())); f.put("planGeneration", new Json.Num(BigDecimal.valueOf(o.planGeneration())));
                f.put("baselineRef", new Json.Str(o.baselineRef())); f.put("openedTick", new Json.Num(BigDecimal.valueOf(o.openedTick())));
                List<Json> rows = new ArrayList<>();
                for (ReceiptRef r : value.receipts()) { Map<String,Json> m = new LinkedHashMap<>();
                    m.put("receiptId", new Json.Str(r.receiptId())); m.put("kind", new Json.Str(r.kind().name()));
                    m.put("key", new Json.Str(r.key())); m.put("expected", new Json.Num(BigDecimal.valueOf(r.expected())));
                    m.put("observed", new Json.Num(BigDecimal.valueOf(r.observed()))); m.put("status", new Json.Str(r.status().name()));
                    m.put("observedTick", new Json.Num(BigDecimal.valueOf(r.observedTick()))); rows.add(new Json.Obj(m)); }
                Map<String,Json> root = new LinkedHashMap<>(); root.put("schemaVersion", new Json.Num(BigDecimal.ONE));
                root.put("order", new Json.Obj(f)); root.put("receipts", new Json.Arr(rows)); return new Json.Obj(root);
            }
            public Record decode(DecodeContext context, Json json) {
                if (!(json instanceof Json.Obj root)) throw new IllegalArgumentException("driver intent");
                Map<String,Json> r = root.fields(); Json.Obj oj = (Json.Obj) r.get("order"); Map<String,Json> f = oj.fields();
                ProductionOrder o = new ProductionOrder(str(f,"orderId"), str(f,"taskId"), str(f,"entryId"), scope, str(f,"targetKey"),
                        integer(f,"targetCount"), integer(f,"confirmedProduced"), OrderState.valueOf(str(f,"state")),
                        integer(f,"planGeneration"), str(f,"baselineRef"), longnum(f,"openedTick"));
                List<ReceiptRef> receipts = new ArrayList<>(); Json.Arr arr = (Json.Arr) r.get("receipts");
                for (Json row : arr.items()) { Map<String,Json> m = ((Json.Obj) row).fields();
                    receipts.add(new ReceiptRef(str(m,"receiptId"), ReceiptKind.valueOf(str(m,"kind")), str(m,"key"), integer(m,"expected"),
                            integer(m,"observed"), ReceiptStatus.valueOf(str(m,"status")), longnum(m,"observedTick"))); }
                return new Record(o, receipts);
            }
            private static String str(Map<String,Json> f, String n) { return ((Json.Str) f.get(n)).value(); }
            private static int integer(Map<String,Json> f, String n) { return ((Json.Num) f.get(n)).value().intValueExact(); }
            private static long longnum(Map<String,Json> f, String n) { return ((Json.Num) f.get(n)).value().longValueExact(); }
        }
    }
}
