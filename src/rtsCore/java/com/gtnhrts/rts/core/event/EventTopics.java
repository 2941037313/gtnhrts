package com.gtnhrts.rts.core.event;

import java.util.List;

/** Frozen domain topics plus lower-case custom topic validation. */
public final class EventTopics {

    public static final String TASK = "task";
    public static final String INSTRUCTION = "instruction";
    public static final String QUEUE = "queue";
    public static final String CONTROL = "control";
    public static final String MODULE = "module";
    public static final String PLAN = "plan";
    public static final String BUILD = "build";
    public static final String STORAGE = "storage";
    public static final String ASYNC = "async";

    public static final List<String> BUILT_IN_TOPICS = List.of(
            TASK, INSTRUCTION, QUEUE, CONTROL, MODULE, PLAN, BUILD, STORAGE, ASYNC);

    private static final String TOPIC_PATTERN = "[a-z][a-z0-9-]{0,31}";

    private EventTopics() {
    }

    public static boolean isValid(String topic) {
        return topic != null && topic.matches(TOPIC_PATTERN);
    }
}
