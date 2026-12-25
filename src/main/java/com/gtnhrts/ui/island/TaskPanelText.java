package com.gtnhrts.ui.island;

import com.gtnhrts.production.execution.TaskReport;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Prioritize the cause and next action, even when a mod returns a long exception. */
final class TaskPanelText {
    enum Field {
        STEP, REASON, CHECK, DETAIL, TARGET, RUN, QUEUE, STOCK, KEYS;

        String label(TaskReport.State state) {
            return switch (this) {
                case STEP -> zhEn("步骤", "Step");
                case REASON -> state == TaskReport.State.WORKING ? zhEn("当前", "Now")
                        : state == TaskReport.State.WAITING ? zhEn("等待", "Wait") : zhEn("原因", "Why");
                case CHECK -> zhEn("建议", "Next");
                case DETAIL -> zhEn("详情", "Info");
                case TARGET -> zhEn("目标", "Target");
                case RUN -> zhEn("运行", "Active");
                case QUEUE -> zhEn("待办", "Next");
                case STOCK -> zhEn("库存", "Stock");
                case KEYS -> zhEn("按键", "Keys");
            };
        }
    }

    record Line(Field field, String text) {}

    static List<List<Line>> pages(TaskReport report, int limit, double width, ToDoubleFunction<String> measure) {
        return pages(report, List.of(), limit, width, measure);
    }

    static List<List<Line>> pages(TaskReport report, List<Line> extra, int limit, double width,
                                  ToDoubleFunction<String> measure) {
        limit = Math.max(1, limit);
        var fields = new ArrayList<Line>();
        if (!report.step().isBlank()) fields.add(new Line(Field.STEP, report.step()));
        if (!report.reason().isBlank() && !report.reason().equals(report.step())) fields.add(new Line(Field.REASON, report.reason()));
        if (!report.advice().isBlank()) fields.add(new Line(Field.CHECK, report.advice()));
        if (!report.detail().isBlank() && !report.detail().equals(report.reason())) fields.add(new Line(Field.DETAIL, report.detail()));
        if (fields.isEmpty()) fields.add(new Line(Field.STEP, report.task()));
        var summary = new ArrayList<>(fields);
        if (report.alert() && summary.size() > limit) {
            summary.removeIf(line -> line.field() == Field.DETAIL);
            if (summary.size() > limit) summary.removeIf(line -> line.field() == Field.STEP);
            if (summary.size() > limit) summary.removeIf(line -> line.field() == Field.CHECK);
        }
        fields.addAll(extra);
        var full = new ArrayList<Line>();
        for (Line line : fields) {
            String value = line.text();
            for (int start = 0; start < value.length();) {
                int end = start;
                double used = 0;
                while (end < value.length()) {
                    int next = value.offsetByCodePoints(end, 1);
                    double advance = measure.applyAsDouble(value.substring(end, next));
                    if (used + advance > width && end > start) break;
                    used += advance;
                    end = next;
                }
                full.add(new Line(line.field(), value.substring(start, end)));
                start = end;
            }
        }
        if (full.size() <= limit) return List.of(full);
        var pages = new ArrayList<List<Line>>();
        // Keep the action and cause on page one. Repeat a field only when it needs wrapping.
        if (summary.size() <= limit && !full.subList(0, limit).containsAll(summary)) pages.add(summary);
        for (int start = 0; start < full.size(); start += limit)
            pages.add(full.subList(start, Math.min(full.size(), start + limit)));
        return pages;
    }

    private TaskPanelText() {}
}
