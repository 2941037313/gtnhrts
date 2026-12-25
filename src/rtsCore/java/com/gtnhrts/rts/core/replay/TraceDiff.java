package com.gtnhrts.rts.core.replay;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Readable deterministic difference between two traces or redacted field maps. */
public final class TraceDiff {
    public record Difference(String path, String left, String right) {}
    private final List<Difference> differences;
    private TraceDiff(List<Difference> differences) { this.differences = List.copyOf(differences); }
    public List<Difference> differences() { return differences; }
    public boolean equal() { return differences.isEmpty(); }
    public String report() {
        StringBuilder b = new StringBuilder();
        for (Difference d : differences) b.append(d.path()).append(": ").append(d.left()).append(" -> ").append(d.right()).append('\n');
        return b.toString();
    }
    public static TraceDiff compare(ReplayTrace left, ReplayTrace right) {
        List<Difference> out = new ArrayList<>();
        if (!left.traceId().equals(right.traceId())) out.add(new Difference("traceId", left.traceId(), right.traceId()));
        int max = Math.max(left.events().size(), right.events().size());
        for (int i = 0; i < max; i++) {
            if (i >= left.events().size()) { out.add(new Difference("event[" + i + "]", "<missing>", String.valueOf(right.events().get(i).seq()))); continue; }
            if (i >= right.events().size()) { out.add(new Difference("event[" + i + "]", String.valueOf(left.events().get(i).seq()), "<missing>")); continue; }
            ReplayEvent a = left.events().get(i), b = right.events().get(i);
            if (a.seq() != b.seq()) out.add(new Difference("event[" + i + "].seq", Long.toString(a.seq()), Long.toString(b.seq())));
            if (a.tick() != b.tick()) out.add(new Difference("event[" + i + "].tick", Long.toString(a.tick()), Long.toString(b.tick())));
            compareFields("event[" + i + "]", Map.of("kind", a.kind(), "source", a.source(), "target", a.target(), "digest", a.payloadDigest()),
                    Map.of("kind", b.kind(), "source", b.source(), "target", b.target(), "digest", b.payloadDigest()), out);
            compareFields("event[" + i + "].fields", a.redactedFields(), b.redactedFields(), out);
        }
        return new TraceDiff(out);
    }
    public static TraceDiff compareFields(String prefix, Map<String, String> left, Map<String, String> right) {
        List<Difference> out = new ArrayList<>(); compareFields(prefix, left, right, out); return new TraceDiff(out);
    }
    private static void compareFields(String prefix, Map<String, String> left, Map<String, String> right, List<Difference> out) {
        for (String key : new TreeSet<>(union(left, right))) {
            String a = left.getOrDefault(key, "<missing>"), b = right.getOrDefault(key, "<missing>");
            if (!a.equals(b)) out.add(new Difference(prefix + "." + key, a, b));
        }
    }
    private static java.util.Set<String> union(Map<String, String> a, Map<String, String> b) {
        java.util.Set<String> keys = new java.util.TreeSet<>(a.keySet()); keys.addAll(b.keySet()); return keys;
    }
}
