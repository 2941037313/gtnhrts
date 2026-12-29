package com.gtnhrts.rts.ui.page.tasks;

import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.commander.*;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import java.util.*;

/**
 * Page actions only build UiCommands and hand them to P108's CommanderPageContext. It never
 * mutates tasks, queues, diagnostics, files, controls or feedback; pending is not success.
 */
public final class TasksActions {
    private record PendingConfirm(String dialogId, String actionId, String key, String type, Map<String, Object> args) { }
    private final TasksPage page;
    private final CommanderPageContext context;
    private int sequence = 1;
    private final LinkedHashMap<String, String> pendingByKey = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> keyByRequest = new LinkedHashMap<>();
    private final LinkedHashMap<String, UiResult> results = new LinkedHashMap<>();
    private final LinkedHashMap<String, PendingConfirm> confirmations = new LinkedHashMap<>();
    private final LinkedHashSet<String> seenResults = new LinkedHashSet<>();
    private String failureCode = "", failureMessageKey = "", lastAcceptedRequestId = "";
    private UiResult lastResult;
    TasksActions(TasksPage page, CommanderPageContext context) {
        this.page = Objects.requireNonNull(page, "page"); this.context = Objects.requireNonNull(context, "context");
    }
    private String nextRequestId() { return "tasks-" + (sequence++); }
    private String nextDialogId() { return "tasks-confirm-" + (sequence++); }
    public String failureCode() { return failureCode; }
    public String failureMessageKey() { return failureMessageKey; }
    public boolean failed() { return !failureCode.isEmpty(); }
    public String lastAcceptedRequestId() { return lastAcceptedRequestId; }
    public UiResult lastResult() { return lastResult; }
    public int pendingCount() { return pendingByKey.size(); }
    public boolean isPending(String key) { return key != null && pendingByKey.containsKey(key); }
    public boolean hasPendingConfirmation(String key) {
        if (key == null) return false;
        for (PendingConfirm pending : confirmations.values()) if (pending.key().equals(key)) return true;
        return false;
    }
    public String pendingRequestId(String key) { return key == null ? null : pendingByKey.get(key); }
    public int pendingConfirmationCount() { return confirmations.size(); }
    void dismiss(String id) { confirmations.remove(id); }
    private void fail(String code, String key) { failureCode = code == null || code.isBlank() ? "RTS-UI-003" : code; failureMessageKey = key == null || key.isBlank() ? "rts.ui.tasks.state.outcomeUnknown" : key; }
    private void clearFailure() { failureCode = ""; failureMessageKey = ""; }
    private boolean readOnlyBlocked() {
        if (!page.stateReadOnly()) return false;
        fail("RTS-UI-004", "rts.ui.tasks.state.outcomeUnknown");
        return true;
    }
    private void observe(String key, String type, UiResult result) {
        if (result == null) { fail("RTS-UI-008", "rts.ui.tasks.state.outcomeUnknown"); return; }
        lastResult = result;
        if (result.pending()) return;
        if (result.ok()) { pendingByKey.remove(key); lastAcceptedRequestId = result.requestId(); return; }
        pendingByKey.remove(key);
        boolean unknownOutcome = "RTS-UI-008".equals(result.code());
        String fallback = unknownOutcome ? "rts.ui.tasks.state.outcomeUnknown"
                : "diag.export".equals(type) ? "rts.ui.tasks.diag.exportFailed" : "rts.ui.tasks.state.outcomeUnknown";
        fail(result.code(), unknownOutcome || result.messageKey() == null || result.messageKey().isBlank() ? fallback : result.messageKey());
    }
    private UiResult submit(String key, String type, Map<String, Object> args, String confirmToken) {
        if (pendingByKey.containsKey(key)) { fail("RTS-UI-003", "rts.ui.tasks.state.pending"); return null; }
        String requestId = nextRequestId();
        UiCommand command;
        try { command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, type, args, confirmToken, false); }
        catch (RuntimeException invalid) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        UiResult result;
        try { result = context.submit(command); }
        catch (RuntimeException failure) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        keyByRequest.put(requestId, key);
        results.put(requestId, result);
        if (result != null && result.pending()) pendingByKey.put(key, requestId);
        observe(key, type, result);
        if (result != null && !result.pending()) seenResults.add(requestId);
        return result;
    }
    /** Reconciles only our own P104-tracked requests; no automatic resend or optimistic completion. */
    public void refresh() {
        Object section = context.snapshot().sections().get("commands");
        if (!(section instanceof Collection<?> commands)) return;
        for (Object item : commands) {
            if (!(item instanceof PendingCommand tracked)) continue;
            String key = keyByRequest.get(tracked.requestId());
            if (key == null) continue;
            UiResult result = tracked.result();
            if (result != null) results.put(tracked.requestId(), result);
            if (!tracked.pending() && result != null) {
                String type = tracked.command().type();
                pendingByKey.remove(key);
                if (seenResults.add(tracked.requestId())) observe(key, type, result);
            }
        }
    }
    private TaskView find(TaskId id) {
        if (id == null) return null;
        TasksPage.TasksData data = page.currentData();
        if (data != null) for (TaskView task : data.tasks()) if (task.id().equals(id)) return task;
        return null;
    }
    public void pause(TaskId id) {
        if (readOnlyBlocked()) return;
        clearFailure(); refresh();
        TaskView task = find(id);
        if (task == null || task.state().isTerminal()) {
            fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return;
        }
        Step1OrderQueue.Entry order = id == null ? null : page.orderQueue().find(id.canonical()).orElse(null);
        if (order != null) {
            if (order.recovering() || !order.canPause()) {
                fail("RTS-UI-003", "rts.ui.step1.order.actionUnavailable"); return;
            }
        } else if (!(task.state() == TaskState.RUNNING || task.state() == TaskState.WAITING
                || task.state() == TaskState.READY)) {
            fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return;
        }
        submit("task.pause:" + id.canonical(), "task.pause", Map.of("taskId", id.canonical()), null);
    }
    public void resume(TaskId id) {
        if (readOnlyBlocked()) return;
        clearFailure(); refresh();
        TaskView task = find(id);
        if (task == null || task.state().isTerminal()) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return; }
        Step1OrderQueue.Entry order = id == null ? null : page.orderQueue().find(id.canonical()).orElse(null);
        if (order != null) {
            // RECOVERING orders are never resumed: only cancel/abandon and a fresh order afterwards.
            if (order.recovering()) { fail("RTS-UI-003", OrderQueueLabels.RECOVERING_HINT); return; }
            if (order.resumePending()) { fail("RTS-UI-003", OrderQueueLabels.RESUME_PENDING_HINT); return; }
            if (!order.canResume()) { fail("RTS-UI-003", "rts.ui.step1.order.actionUnavailable"); return; }
        } else if (task.state() != TaskState.PAUSED) {
            fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return;
        }
        submit("task.resume:" + id.canonical(), "task.resume", Map.of("taskId", id.canonical()), null);
    }
    public void locate(TaskId id) {
        if (readOnlyBlocked() || !page.locateAvailable()) return;
        clearFailure(); refresh();
        if (find(id) == null) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return; }
        submit("task.locate:" + id.canonical(), "task.locate", Map.of("taskId", id.canonical()), null);
    }
    /** Cancel is dangerous: only a fresh P108 confirm request can produce the confirm token. */
    public String requestCancel(TaskId id) {
        if (readOnlyBlocked()) return null;
        clearFailure(); refresh();
        TaskView task = find(id);
        if (task == null || task.state().isTerminal()) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        return requestConfirmation("task.cancel", Map.of("taskId", id.canonical()), "task.cancel:" + id.canonical(), "task.cancel");
    }
    private String requestConfirmation(String type, Map<String, Object> args, String key, String actionId) {
        if (pendingByKey.containsKey(key)) { fail("RTS-UI-003", "rts.ui.tasks.state.pending"); return null; }
        String dialogId = nextDialogId();
        String granted;
        try {
            granted = context.confirm(new CommanderDialogs.ConfirmRequest(dialogId, "rts.ui.tasks.confirm.cancel",
                    "rts.ui.tasks.confirm.cancel", actionId, true));
        } catch (RuntimeException failure) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        if (granted == null || granted.isBlank()) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        if (confirmations.size() >= 32) {
            Iterator<String> oldest = confirmations.keySet().iterator();
            if (oldest.hasNext()) { oldest.next(); oldest.remove(); }
        }
        confirmations.put(granted, new PendingConfirm(granted, actionId, key, type, Map.copyOf(args)));
        return granted;
    }
    /** Consumes P108's first confirmation receipt exactly once and submits the command with it as token. */
    public UiResult confirm(String dialogId) {
        if (readOnlyBlocked()) return null;
        clearFailure();
        if (dialogId == null || dialogId.isBlank()) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        Optional<CommanderDialogs.ConfirmRequest> confirmed;
        try { confirmed = context.takeConfirmed(dialogId); }
        catch (RuntimeException failure) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        PendingConfirm pending = confirmations.remove(dialogId);
        if (confirmed.isEmpty() || pending == null || !pending.dialogId().equals(dialogId)
                || !confirmed.get().actionId().equals(pending.actionId())) {
            fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null;
        }
        return submit(pending.key(), pending.type(), pending.args(), dialogId);
    }
    public void exportDiagnostics(DiagnosticView view) {
        if (readOnlyBlocked()) return;
        clearFailure(); refresh();
        String exportRef = view == null ? null : view.exportRef();
        if (exportRef == null || exportRef.isBlank()) { fail("RTS-UI-009", "rts.ui.tasks.diag.exportFailed"); return; }
        submit("diag.export:" + exportRef, "diag.export", Map.of("exportRef", exportRef), null);
    }
    /** DiagnosticAction commandType/target are passed through unchanged; parameters stay whitelisted. */
    /** Returns the confirmation dialog id when confirmation is required, otherwise null after direct submit. */
    public String diagnosticAction(DiagnosticView view, DiagnosticAction action) {
        if (readOnlyBlocked()) return null;
        clearFailure(); refresh();
        if (action == null) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        String type = action.commandType(), target = action.target() == null ? "" : action.target();
        Map<String, Object> args; String key;
        switch (type) {
            case "task.pause", "task.resume", "task.cancel", "task.locate" -> {
                if (target.isBlank()) { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
                args = Map.of("taskId", target); key = type + ":" + target;
            }
            case "diag.export" -> {
                String ref = view == null || view.exportRef() == null ? "" : view.exportRef();
                if (ref.isBlank()) { fail("RTS-UI-009", "rts.ui.tasks.diag.exportFailed"); return null; }
                args = Map.of("exportRef", ref); key = "diag.export:" + ref;
            }
            default -> { fail("RTS-UI-003", "rts.ui.tasks.state.outcomeUnknown"); return null; }
        }
        if (action.requiresConfirm() || "task.cancel".equals(type))
            return requestConfirmation(type, args, key, action.id());
        submit(key, type, args, null);
        return null;
    }
    public void resetTransient() { clearFailure(); pendingByKey.clear(); keyByRequest.clear(); results.clear(); seenResults.clear(); confirmations.clear(); lastResult = null; lastAcceptedRequestId = ""; }
}
