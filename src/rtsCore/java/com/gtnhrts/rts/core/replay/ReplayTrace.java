package com.gtnhrts.rts.core.replay;

import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.store.CanonicalJson;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Versioned immutable trace. JSONL format version 1; newer/malformed/missing-sequence traces are refused. */
public final class ReplayTrace {
    public static final int FORMAT_VERSION = 1;
    private final String traceId; private final List<ReplayEvent> events;
    public ReplayTrace(String traceId, List<ReplayEvent> events) {
        if (traceId == null || !traceId.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("invalid traceId");
        this.traceId = traceId; this.events = List.copyOf(Objects.requireNonNull(events, "events"));
        long lastSeq = this.events.isEmpty() ? 0 : this.events.get(0).seq() - 1, lastTick = 0;
        for (ReplayEvent e : this.events) {
            if (e.seq() != lastSeq + 1 || e.tick() < lastTick) throw new IllegalArgumentException("RTS-REPLAY-SEQUENCE");
            lastSeq = e.seq(); lastTick = e.tick();
        }
    }
    public String traceId() { return traceId; }
    public List<ReplayEvent> events() { return events; }
    public ReplayTrace append(ReplayEvent e) {
        List<ReplayEvent> next = new ArrayList<>(events); next.add(e); return new ReplayTrace(traceId, next);
    }
    public String toJsonl() {
        StringBuilder out = new StringBuilder();
        out.append("{\"formatVersion\":").append(FORMAT_VERSION).append(",\"traceId\":\"").append(esc(traceId)).append("\"}\n");
        for (ReplayEvent e : events) {
            out.append("{\"seq\":").append(e.seq()).append(",\"tick\":").append(e.tick()).append(",\"kind\":\"").append(esc(e.kind()))
                    .append("\",\"source\":\"").append(esc(e.source())).append("\",\"target\":\"").append(esc(e.target()))
                    .append("\",\"payloadDigest\":\"").append(e.payloadDigest()).append("\",\"redactedFields\":{");
            boolean first = true;
            for (Map.Entry<String,String> f : e.redactedFields().entrySet()) {
                if (!first) out.append(','); first = false;
                out.append('"').append(esc(f.getKey())).append("\":\"").append(esc(f.getValue())).append('"');
            }
            out.append("}}\n");
        }
        return out.toString();
    }
    public String traceDigest() { return ImportCodec.sha256(toJsonl().getBytes(StandardCharsets.UTF_8)); }
    public static ReplayTrace fromJsonl(String text) {
        if (text == null) throw new IllegalArgumentException("RTS-REPLAY-MISSING");
        String[] lines = text.replace("\r\n", "\n").split("\n");
        if (lines.length == 0 || lines[0].isBlank()) throw new IllegalArgumentException("RTS-REPLAY-MISSING");
        Json.Obj header = obj(CanonicalJson.parse(lines[0]));
        long version = num(header, "formatVersion");
        if (version > FORMAT_VERSION) throw new IllegalArgumentException("RTS-REPLAY-VERSION-TOO-NEW");
        if (version < 1) throw new IllegalArgumentException("RTS-REPLAY-VERSION-INVALID");
        String traceId = str(header, "traceId");
        List<ReplayEvent> events = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            Json.Obj o = obj(CanonicalJson.parse(lines[i]));
            String kind = str(o, "kind");
            if (!VALID_KINDS.contains(kind)) throw new IllegalArgumentException("RTS-REPLAY-UNKNOWN-EVENT:" + kind);
            Json.Obj rf = obj(o.fields().get("redactedFields"));
            Map<String, String> fields = new LinkedHashMap<>();
            for (Map.Entry<String, Json> e : rf.fields().entrySet()) fields.put(e.getKey(), strVal(e.getValue()));
            events.add(new ReplayEvent(num(o, "seq"), num(o, "tick"), kind, str(o, "source"), str(o, "target"), str(o, "payloadDigest"), fields));
        }
        return new ReplayTrace(traceId, events);
    }
    private static final Set<String> VALID_KINDS = Set.of("task", "instruction", "queue", "control", "module", "plan", "build", "storage", "async",
            "receipt", "window", "diagnostic", "network", "cancel");
    private static Json.Obj obj(Json j) { if (j instanceof Json.Obj o) return o; throw new IllegalArgumentException("RTS-REPLAY-MALFORMED"); }
    private static String strVal(Json j) { if (j instanceof Json.Str s) return s.value(); throw new IllegalArgumentException("RTS-REPLAY-MALFORMED"); }
    private static String str(Json.Obj o, String k) { return strVal(o.fields().get(k)); }
    private static long num(Json.Obj o, String k) { try { return ((Json.Num) o.fields().get(k)).value().longValueExact(); } catch (RuntimeException bad) { throw new IllegalArgumentException("RTS-REPLAY-MALFORMED"); } }
    private static String esc(String s) { return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r"); }
}
