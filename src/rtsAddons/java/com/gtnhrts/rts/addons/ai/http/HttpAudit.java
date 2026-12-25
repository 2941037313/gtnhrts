package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import java.util.*;

/** Bounded metadata-only audit ring: never accepts body/prompt/args/result/token fields. */
public final class HttpAudit {
    public record Entry(String requestId, String route, String tool, ToolRisk risk, int status, String code, long durationMs, String argsHash) {
        public Entry {
            if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) throw new IllegalArgumentException("invalid request id");
            if (route == null || !route.matches("[A-Za-z0-9/_.-]{1,96}")) throw new IllegalArgumentException("invalid route");
            if (tool != null && !tool.matches("[a-z][A-Za-z0-9_.-]{1,63}")) throw new IllegalArgumentException("invalid tool");
            if (risk == null || status < 100 || status > 599 || code == null || !code.matches("RTS-AI-[0-9]{3}") || durationMs < 0) throw new IllegalArgumentException("invalid audit metadata");
            if (argsHash != null && !argsHash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid args hash");
        }
    }
    private final int capacity; private final Deque<Entry> ring = new ArrayDeque<>();
    public HttpAudit() { this(1024); }
    public HttpAudit(int capacity) { if (capacity <= 0 || capacity > 100_000) throw new IllegalArgumentException("capacity"); this.capacity = capacity; }
    public synchronized void record(Entry entry) { Objects.requireNonNull(entry, "entry"); if (ring.size() >= capacity) ring.removeFirst(); ring.addLast(entry); }
    public synchronized List<Entry> records() { return List.copyOf(ring); }
    public synchronized void clear() { ring.clear(); }
    public synchronized String report() {
        StringBuilder b = new StringBuilder(); for (Entry e : ring) b.append(e.requestId()).append(' ').append(e.route()).append(' ').append(e.tool()).append(' ')
                .append(e.risk()).append(' ').append(e.status()).append(' ').append(e.code()).append(' ').append(e.durationMs()).append("ms\n"); return b.toString();
    }
}
