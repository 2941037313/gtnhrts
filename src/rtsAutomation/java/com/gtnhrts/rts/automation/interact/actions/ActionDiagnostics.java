package com.gtnhrts.rts.automation.interact.actions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded in-memory diagnostics with whitelisted ids/kind/code only; no coordinates or chat. */
public final class ActionDiagnostics {
    private static final int MAX = 256;
    public record Entry(String instructionId, String kind, String code, String detail) { }
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    public synchronized void record(String instructionId, ActionKind kind, String code, String detail) {
        if (instructionId == null || kind == null || code == null || detail == null) return;
        String safeId = instructionId.length() > 64 ? instructionId.substring(0, 64) : instructionId;
        String safeDetail = detail.replaceAll("[^a-z0-9_.-]", "_");
        if (safeDetail.length() > 48) safeDetail = safeDetail.substring(0, 48);
        String key = safeId + "\u0000" + kind.name() + "\u0000" + code + "\u0000" + safeDetail;
        if (entries.containsKey(key)) return;
        if (entries.size() >= MAX) entries.remove(entries.keySet().iterator().next());
        entries.put(key, new Entry(safeId, kind.name(), code, safeDetail));
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(new ArrayList<>(entries.values()));
    }

    public static void record(ActionContext context, String code, String detail) {
        context.find(ActionDiagnostics.class).ifPresent(d -> d.record(context.instructionIdText(),
                context.kind(), code, detail));
    }

    public synchronized Map<String, String> snapshot() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Entry e : entries.values()) out.put(e.instructionId() + "/" + e.kind(), e.code());
        return out;
    }
}
