package com.gtnhrts.forge.platform;

import com.gtnhrts.rts.core.log.LogRecord;
import com.gtnhrts.rts.core.log.LogSink;
import java.util.Map;
import java.util.TreeMap;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Mirrors already-redacted R2 log records into the log4j2 logger {@code gtnhrts.r2}. */
public final class ForgeLogSink implements LogSink {

    private static final Logger LOGGER = LogManager.getLogger("gtnhrts.r2");

    @Override
    public void write(LogRecord record) {
        if (record == null) {
            return;
        }
        try {
            String line = format(record);
            switch (record.level()) {
                case TRACE -> LOGGER.trace(line);
                case DEBUG -> LOGGER.debug(line);
                case INFO -> LOGGER.info(line);
                case WARN -> LOGGER.warn(line);
                case ERROR -> LOGGER.error(line);
                default -> LOGGER.info(line);
            }
        } catch (Throwable ignored) {
            // Logging must never disturb gameplay.
        }
    }

    private static String format(LogRecord record) {
        StringBuilder out = new StringBuilder(96);
        out.append(record.atMs()).append(" [").append(record.moduleId()).append("] ")
                .append(record.level()).append(' ').append(record.eventKey());
        if (!record.fields().isEmpty()) {
            out.append(' ');
            boolean first = true;
            for (Map.Entry<String, String> entry : new TreeMap<>(record.fields()).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(entry.getKey()).append('=').append(entry.getValue());
            }
        }
        if (record.exceptionClass() != null && !record.exceptionClass().isEmpty()) {
            out.append(" exception=").append(record.exceptionClass());
        }
        if (record.stackRef() != null && !record.stackRef().isEmpty()) {
            out.append(" stack=").append(record.stackRef());
        }
        return out.toString();
    }
}
