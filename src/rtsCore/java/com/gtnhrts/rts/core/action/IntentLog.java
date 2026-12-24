package com.gtnhrts.rts.core.action;

import java.util.List;

/** Append-only instruction journal port. Production wraps P009 Journal; tests use an in-memory fake. */
public interface IntentLog {

    /** Appends one record. A record with seq==0 receives the next strict sequence number. */
    IntentRecord append(IntentRecord record);

    /** Reads all complete records in order; a decode failure is RTS-CORE-016 and never truncates old lines. */
    List<IntentRecord> replay();
}
