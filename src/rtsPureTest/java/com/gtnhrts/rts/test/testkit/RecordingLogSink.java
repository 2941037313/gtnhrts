package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.core.log.LogRecord;
import com.gtnhrts.rts.core.log.LogSink;
import java.util.ArrayList;
import java.util.List;

public final class RecordingLogSink implements LogSink {
    private final List<LogRecord> records = new ArrayList<>();
    @Override public synchronized void write(LogRecord record) { records.add(java.util.Objects.requireNonNull(record, "record")); }
    public synchronized List<LogRecord> records() { return List.copyOf(records); }
    public synchronized void clear() { records.clear(); }
}
