package com.gtnhrts.production.execution;

import java.util.function.Predicate;

/** Keep a stopped order visible across notice expiry. Non-queue errors have a finite lifetime. */
final class TaskReportMemory {
    record Order(String entry, TaskReport report, String machine, String guidance) {}
    private Order order;
    private TaskReport temporary;
    private long expires;

    Order orderFor(TaskReport current) {
        return order != null && current == order.report ? order : null;
    }

    void remember(TaskReport report, String entry, long now) {
        remember(report, entry, now, "", report.advice());
    }

    void remember(TaskReport report, String entry, long now, String machine, String guidance) {
        if (entry == null) {
            temporary = report;
            expires = now + 30_000L;
        } else {
            temporary = null;
            order = new Order(entry, report, machine, guidance.isBlank() ? ProductionHud.guidance(null, report) : guidance);
        }
    }

    TaskReport read(long now, Predicate<String> exists) {
        if (now >= expires) temporary = null;
        if (order != null && !exists.test(order.entry)) order = null;
        return temporary != null ? temporary : order == null ? null : order.report;
    }

    void clearTemporary() {
        temporary = null;
    }

    void clear() {
        temporary = null;
        order = null;
    }
}
