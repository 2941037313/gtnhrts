package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.core.task.diag.TaskDiagnosticReport;
import com.gtnhrts.rts.ui.core.theme.ThemeKeys;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.text.*;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;

/** Aggregates only the read-only task/report feed; no service query or fabricated totals. */
public final class TasksOverviewView {
    public record BlockCount(String messageKey, int count) { }
    public record Overview(int totalTasks, Map<TaskState, Integer> states, int blocked, int failed, int pending,
            int running, int diagnostics, List<BlockCount> topBlocked) {
        public Overview {
            EnumMap<TaskState, Integer> copied = new EnumMap<>(TaskState.class);
            copied.putAll(Objects.requireNonNull(states, "states"));
            states = Collections.unmodifiableMap(copied);
            topBlocked = List.copyOf(topBlocked);
        }
    }
    private TasksOverviewView() { }
    public static Overview compute(TasksPage.TasksData data) {
        if (data == null) return new Overview(0, new EnumMap<>(TaskState.class), 0, 0, 0, 0, 0, List.of());
        EnumMap<TaskState, Integer> counts = new EnumMap<>(TaskState.class);
        Map<String, Integer> blockedKeys = new LinkedHashMap<>();
        int blocked = 0, failed = 0, pending = 0, running = 0;
        for (TaskView task : data.tasks()) {
            counts.merge(task.state(), 1, Integer::sum);
            if (task.state() == TaskState.FAILED) failed++;
            if (task.state() == TaskState.RUNNING) running++;
            if (task.state() == TaskState.WAITING || task.state() == TaskState.PAUSED) pending++;
            Optional<TaskDiagnosticReport> report = TasksListView.report(data, task.id());
            if (report.map(r -> r.blockingReason() != null).orElse(false)) {
                blocked++;
                blockedKeys.merge(report.get().blockingReason().messageKey(), 1, Integer::sum);
            }
        }
        List<BlockCount> top = new ArrayList<>();
        for (Map.Entry<String, Integer> e : blockedKeys.entrySet()) top.add(new BlockCount(e.getKey(), e.getValue()));
        top.sort((a, b) -> a.count() != b.count() ? Integer.compare(b.count(), a.count()) : a.messageKey().compareTo(b.messageKey()));
        if (top.size() > 5) top = new ArrayList<>(top.subList(0, 5));
        return new Overview(data.tasks().size(), counts, blocked, failed, pending, running, data.diagnostics().size(), top);
    }
    static void render(Canvas2D canvas, Rect area, TasksPage.TasksData data, TasksViewState state, ThemeStyle theme, TextMeasurer text) {
        Overview o = compute(data);
        double scale = theme.metric(ThemeKeys.FONT_SCALE), y = area.y() + 8.0d, w = Math.max(0.0d, area.w() - 16.0d);
        String[] lines = { "rts.ui.tasks.title", "total=" + o.totalTasks(), "blocked=" + o.blocked(), "failed=" + o.failed(),
                "pending=" + o.pending(), "running=" + o.running(), "diagnostics=" + o.diagnostics() };
        for (TaskState st : TaskState.values()) if (o.states().getOrDefault(st, 0) > 0) lines = append(lines, st.name() + "=" + o.states().get(st));
        for (BlockCount block : o.topBlocked()) lines = append(lines, block.count() + " " + block.messageKey());
        for (String line : lines) {
            if (y + 18.0d > area.y() + area.h()) break;
            TextLayout.Result layout = TextLayout.layout(text, line, scale, w, 1, TextAlign.LEFT);
            canvas.pushTranslate(area.x() + 8.0d, y);
            canvas.drawText(layout, TextStyle.of(scale, theme.argb(ThemeKeys.TEXT), false, TextAlign.LEFT));
            canvas.pop(); y += Math.max(16.0d, layout.height() + 3.0d);
        }
    }
    private static String[] append(String[] a, String v) { String[] b = Arrays.copyOf(a, a.length + 1); b[a.length] = v; return b; }
}
