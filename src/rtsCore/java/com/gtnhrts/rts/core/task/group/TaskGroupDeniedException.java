package com.gtnhrts.rts.core.task.group;

import com.gtnhrts.rts.api.core.TaskFailure;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Stable rule rejection; P018 converts this into a TaskOutcome failure. */
public final class TaskGroupDeniedException extends RuntimeException {
    private final String code;
    private final String messageKey;
    private final Map<String, String> args;
    private final boolean retryable;

    public TaskGroupDeniedException(String code, String messageKey, Map<String, String> args,
            boolean retryable) {
        super(Objects.requireNonNull(code, "code"));
        this.code = code;
        this.messageKey = Objects.requireNonNull(messageKey, "messageKey");
        this.args = Map.copyOf(new LinkedHashMap<>(Objects.requireNonNull(args, "args")));
        this.retryable = retryable;
    }

    public String code() { return code; }
    public String messageKey() { return messageKey; }
    public Map<String, String> args() { return args; }
    public boolean retryable() { return retryable; }
    public TaskFailure toFailure() { return new TaskFailure(code, messageKey, args, retryable); }
}
