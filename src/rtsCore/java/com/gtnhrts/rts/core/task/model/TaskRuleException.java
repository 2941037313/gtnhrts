package com.gtnhrts.rts.core.task.model;

import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Internal control-flow exception carrying a stable RTS-CORE-* rule or persistence failure. */
public final class TaskRuleException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final String code;
    private final String messageKey;
    private final Map<String, String> args;
    private final TaskId taskId;
    private final long revision;

    public TaskRuleException(String code, String messageKey, Map<String, String> args, TaskId taskId,
            long revision) {
        super(code + " " + messageKey);
        this.code = Objects.requireNonNull(code, "code");
        if (!code.matches("RTS-CORE-[0-9]{3}")) {
            throw new IllegalArgumentException("TaskRuleException code must be RTS-CORE-NNN");
        }
        this.messageKey = Objects.requireNonNull(messageKey, "messageKey");
        if (messageKey.isEmpty()) {
            throw new IllegalArgumentException("messageKey must not be empty");
        }
        this.args = args == null ? Map.of()
                : Map.copyOf(new LinkedHashMap<>(Objects.requireNonNull(args, "args")));
        this.taskId = taskId;
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        this.revision = revision;
    }

    public TaskRuleException(String code, String messageKey) {
        this(code, messageKey, Map.of(), null, 0L);
    }

    public String code() {
        return code;
    }

    public String messageKey() {
        return messageKey;
    }

    public Map<String, String> args() {
        return args;
    }

    public TaskId taskId() {
        return taskId;
    }

    public long revision() {
        return revision;
    }

    public TaskFailure toFailure() {
        return new TaskFailure(code, messageKey, args, "RTS-CORE-016".equals(code));
    }
}
