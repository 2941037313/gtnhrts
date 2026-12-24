package com.gtnhrts.rts.core.log;

/** Optional mirror sink (e.g. log4j2 in P014); failures are counted, never propagated. */
@FunctionalInterface
public interface LogSink {
    void write(LogRecord record);
}
