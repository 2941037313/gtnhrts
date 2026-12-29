package com.rtsforeman.legacy.production.execution;

import java.util.function.Predicate;

/** Keep a stopped order visible across notice expiry. Non-queue errors have a finite lifetime. */
final class TaskReportMemory {
    private String entry;
    private TaskReport report;
    private TaskReport temporary;
    private long expires;

    void remember(TaskReport report, String entry, long now) {
        if (entry == null) {
            temporary = report;
            expires = now + 30_000L;
        } else {
            temporary = null;
            this.entry = entry;
            this.report = report;
        }
    }

    TaskReport read(long now, Predicate<String> exists) {
        if (now >= expires) temporary = null;
        if (report != null && !exists.test(entry)) {
            report = null;
            entry = null;
        }
        return temporary != null ? temporary : report;
    }

    void clearTemporary() {
        temporary = null;
    }

    void clear() {
        temporary = null;
        entry = null;
        report = null;
    }
}
