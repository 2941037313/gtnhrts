package com.gtnhrts.rts.core.log;

import java.util.Map;

public interface RtsLog {
    String moduleId();
    boolean isEnabled(LogLevel level);
    void trace(String eventKey, Map<String, String> fields);
    void debug(String eventKey, Map<String, String> fields);
    void info(String eventKey, Map<String, String> fields);
    void warn(String eventKey, Map<String, String> fields);
    void error(String eventKey, Map<String, String> fields);
    void error(String eventKey, Map<String, String> fields, Throwable failure);
    default void trace(String eventKey) { trace(eventKey, Map.of()); }
    default void debug(String eventKey) { debug(eventKey, Map.of()); }
    default void info(String eventKey) { info(eventKey, Map.of()); }
    default void warn(String eventKey) { warn(eventKey, Map.of()); }
    default void error(String eventKey) { error(eventKey, Map.of()); }
    default void error(String eventKey, Throwable failure) { error(eventKey, Map.of(), failure); }
}
