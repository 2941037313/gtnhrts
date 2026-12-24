package com.gtnhrts.rts.core.command;

import com.gtnhrts.rts.api.data.ScopeId;
import java.util.List;

/** Append-only durable command-intent port. Lines are implementation-owned and never rewritten by the bus. */
public interface CommandLog {

    void append(ScopeId scope, String line);

    List<String> replay(ScopeId scope);
}
