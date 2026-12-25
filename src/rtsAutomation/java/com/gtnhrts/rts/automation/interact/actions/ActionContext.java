package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.core.InstructionContext;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RtsServices;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Per-instruction mutable state held by InstructionContext; never static/global or persisted. */
public final class ActionContext {
    private final InstructionContext raw;
    private final InstructionId instructionId;
    private final String instructionIdText;
    private final TaskId taskId;
    private final ActionRequest request;
    private final Map<String, Object> attachments = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> evidence = new LinkedHashMap<>();
    private ActionState state = ActionState.INIT;
    private boolean effectSent;

    ActionContext(InstructionContext raw, InstructionId instructionId, TaskId taskId, ActionRequest request) {
        this.raw = raw;
        this.instructionId = instructionId;
        this.instructionIdText = instructionId.canonical();
        this.taskId = taskId;
        this.request = request;
        evidence.put("action", request.kind().instructionKind());
    }

    public InstructionContext raw() { return raw; }
    public InstructionId instructionId() { return instructionId; }
    public String instructionIdText() { return instructionIdText; }
    public TaskId taskId() { return taskId; }
    public ActionRequest request() { return request; }
    public ActionKind kind() { return request.kind(); }
    public ActionState state() { return state; }
    public void state(ActionState next) {
        if (next == null) throw new IllegalArgumentException("state");
        state = next;
    }
    public long tick() { return raw.tick(); }
    public boolean cancelRequested() { return raw.cancelRequested(); }
    public RtsServices services() { return raw.services(); }
    public <T> Optional<T> find(Class<T> type) {
        try {
            Optional<T> found = services().find(type);
            return found == null ? Optional.empty() : found;
        } catch (RuntimeException unavailable) {
            return Optional.empty();
        }
    }
    public boolean effectSent() { return effectSent; }
    public void markEffectSent() { effectSent = true; }
    public void attach(String key, Object value) {
        if (key == null || key.isEmpty() || value == null) throw new IllegalArgumentException("attachment");
        attachments.put(key, value);
    }
    public <T> Optional<T> attachment(String key, Class<T> type) {
        Object value = attachments.get(key);
        return type.isInstance(value) ? Optional.of(type.cast(value)) : Optional.empty();
    }
    public void detach(String key) { attachments.remove(key); }
    public void evidence(String key, Object value) {
        if (key == null || key.isEmpty() || value == null) return;
        String text = String.valueOf(value);
        if (text.length() > 160) text = text.substring(0, 160);
        evidence.put(key, text);
    }
    public ActionEvidence snapshotEvidence() { return new ActionEvidence(evidence); }
}
