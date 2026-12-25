package com.gtnhrts.rts.ui.page.tasks;

import java.util.*;

/** Instance-local page state serialized into the P104 DraftStore slice of the tasks page. */
public final class TasksViewState {
    private TasksTabs tab = TasksTabs.TASKS;
    private String selectedTaskId = "", selectedDiagnosticId = "", selectedGroupId = "";
    private final LinkedHashMap<String, String> filters = new LinkedHashMap<>();
    private final LinkedHashSet<String> expandedGroups = new LinkedHashSet<>();
    private int taskScroll, diagnosticScroll, queueScroll;
    private boolean detailOpen, diagnosticDetailOpen;
    private boolean corrupted;
    /** True only when a non-empty persisted slice could not be parsed; the original draft is left untouched. */
    public boolean corrupted() { return corrupted; }
    public TasksTabs tab() { return tab; }
    public void setTab(TasksTabs value) { tab = value == null ? TasksTabs.TASKS : value; detailOpen = false; diagnosticDetailOpen = false; }
    public String selectedTaskId() { return selectedTaskId; }
    public void selectTask(String id) { selectedTaskId = id == null ? "" : id; }
    public String selectedDiagnosticId() { return selectedDiagnosticId; }
    public void selectDiagnostic(String id) { selectedDiagnosticId = id == null ? "" : id; }
    public String selectedGroupId() { return selectedGroupId; }
    public void selectGroup(String id) { selectedGroupId = id == null ? "" : id; }
    public boolean detailOpen() { return detailOpen; }
    public void setDetailOpen(boolean value) { detailOpen = value; }
    public boolean diagnosticDetailOpen() { return diagnosticDetailOpen; }
    public void setDiagnosticDetailOpen(boolean value) { diagnosticDetailOpen = value; }
    public int taskScroll() { return taskScroll; }
    public void setTaskScroll(int value) { taskScroll = Math.max(0, value); }
    public int diagnosticScroll() { return diagnosticScroll; }
    public void setDiagnosticScroll(int value) { diagnosticScroll = Math.max(0, value); }
    public int queueScroll() { return queueScroll; }
    public void setQueueScroll(int value) { queueScroll = Math.max(0, value); }
    public Map<String, String> filters() { return Collections.unmodifiableMap(new LinkedHashMap<>(filters)); }
    public String filter(String key) { return key == null ? "" : filters.getOrDefault(key, ""); }
    public void setFilter(String key, String value) {
        if (key == null || key.isBlank()) return;
        if (!Set.of("status", "reason", "severity", "module", "task").contains(key)) return;
        if (value == null || value.isBlank()) filters.remove(key); else filters.put(key, value);
    }
    public void clearFilters() { filters.clear(); }
    public boolean groupExpanded(String groupId) { return groupId == null || groupId.isEmpty() || expandedGroups.contains(groupId); }
    public void toggleGroup(String groupId) {
        if (groupId == null || groupId.isBlank() || expandedGroups.size() >= 128 && !expandedGroups.contains(groupId)) return;
        if (!expandedGroups.remove(groupId)) expandedGroups.add(groupId);
    }
    public String serialize() {
        StringBuilder sb = new StringBuilder("v=1;tab=").append(tab.id).append(";t=").append(encode(selectedTaskId));
        sb.append(";d=").append(encode(selectedDiagnosticId)).append(";g=").append(encode(selectedGroupId));
        sb.append(";ts=").append(taskScroll).append(";ds=").append(diagnosticScroll).append(";qs=").append(queueScroll);
        sb.append(";do=").append(detailOpen ? '1' : '0').append(";dd=").append(diagnosticDetailOpen ? '1' : '0');
        for (var e : filters.entrySet()) sb.append(";f.").append(encode(e.getKey())).append('=').append(encode(e.getValue()));
        for (String group : expandedGroups) sb.append(";x=").append(encode(group));
        return sb.toString();
    }
    public static TasksViewState restore(String text) {
        if (text == null || text.isEmpty()) return new TasksViewState();
        if (!text.startsWith("v=1;")) { TasksViewState damaged = new TasksViewState(); damaged.corrupted = true; return damaged; }
        TasksViewState s = new TasksViewState();
        try {
            for (String part : text.split(";", -1)) {
                if (part.isEmpty()) continue;
                int eq = part.indexOf('=');
                if (eq < 0) continue;
                String key = part.substring(0, eq), value = part.substring(eq + 1);
                switch (key) {
                    case "tab" -> s.tab = TasksTabs.parse(value);
                    case "t" -> s.selectedTaskId = decode(value);
                    case "d" -> s.selectedDiagnosticId = decode(value);
                    case "g" -> s.selectedGroupId = decode(value);
                    case "ts" -> s.taskScroll = clampInt(value);
                    case "ds" -> s.diagnosticScroll = clampInt(value);
                    case "qs" -> s.queueScroll = clampInt(value);
                    case "do" -> s.detailOpen = "1".equals(value);
                    case "dd" -> s.diagnosticDetailOpen = "1".equals(value);
                    case "x" -> { String g = decode(value); if (!g.isBlank() && s.expandedGroups.size() < 128) s.expandedGroups.add(g); }
                    default -> { if (key.startsWith("f.")) s.setFilter(decode(key.substring(2)), decode(value)); }
                }
            }
        } catch (RuntimeException malformed) {
            TasksViewState damaged = new TasksViewState(); damaged.corrupted = true; return damaged;
        }
        return s;
    }
    private static int clampInt(String text) {
        try { return Math.max(0, Math.min(1_000_000, Integer.parseInt(text))); }
        catch (RuntimeException failure) { return 0; }
    }
    private static String encode(String v) {
        if (v == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : v.toCharArray()) {
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-' || c == ':') b.append(c);
            else b.append('%').append(String.format(Locale.ROOT, "%04x", (int) c));
        }
        return b.toString();
    }
    private static String decode(String v) {
        if (v == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '%') {
                if (i + 4 >= v.length()) throw new IllegalArgumentException("truncated state escape");
                b.append((char) Integer.parseInt(v.substring(i + 1, i + 5), 16)); i += 4;
            } else b.append(c);
        }
        return b.toString();
    }
}
