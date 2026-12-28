package com.gtnhrts.rts.ui.page.storage;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Whitelisted UiCommand builder for the storage page. It never executes business operations,
 * mutates view snapshots or treats ok=true as business success; pending is released only by a
 * changed readback revision or an explicit rejection.
 */
public final class StorageActions {
    public static final String CODE_REJECTED = "RTS-UI-003";
    public static final String CODE_UNCERTAIN = "RTS-UI-008";
    public static final String WORKSPACE = "storage.workspace";
    public static final String REGION = "storage.region";
    public static final String LIST = "storage.list";
    public static final String PERMISSION = "storage.permission";
    public static final String LINE = "storage.line";
    private static final Set<String> WORKSPACE_ACTIONS = Set.of("select", "create", "rename", "delete");
    private static final Set<String> REGION_ACTIONS = Set.of("create", "update", "delete", "enable", "disable");
    private static final Set<String> LIST_ACTIONS = Set.of("add", "remove", "clear");
    private static final Set<String> PERMISSION_ACTIONS = Set.of("grant", "revoke");
    private static final Set<String> LINE_ACTIONS = Set.of("bind", "unbind", "mode");
    private static final Set<String> RULES = Set.of("ALLOW", "DENY", "PASSIVE");
    private static final Set<String> LIST_MODES = Set.of("NONE", "WHITELIST", "BLACKLIST");

    @FunctionalInterface
    public interface CommandSink { UiResult submit(UiCommand command); }

    public interface ConfirmSink {
        String requestConfirm(CommanderDialogs.ConfirmRequest request);
        Optional<CommanderDialogs.ConfirmRequest> takeConfirmed(String dialogId);
    }

    public record Outcome(boolean submitted, boolean awaitingVerification, boolean awaitingConfirmation,
            String dialogId, String requestId, String code, UiResult result) {
        public static Outcome rejected(String code) {
            return new Outcome(false, false, false, "", "", code == null || code.isBlank() ? CODE_REJECTED : code, null);
        }
        public boolean waiting() { return awaitingVerification || awaitingConfirmation; }
    }

    private record PendingIntent(String requestId, String submittedRevision) { }
    private record PendingConfirm(String dialogId, String actionId, String type, Map<String, Object> args,
            String intent) { }

    private CommandSink commands;
    private ConfirmSink confirmations;
    private final LinkedHashMap<String, PendingIntent> pending = new LinkedHashMap<>();
    private PendingConfirm pendingConfirm;
    private long nextRequest;
    private long nextDialog;

    public StorageActions(CommandSink commands, ConfirmSink confirmations) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.confirmations = Objects.requireNonNull(confirmations, "confirmations");
    }

    /** Rebind to the attached P108 context; tests keep their injected fake sinks. */
    public void bind(CommandSink nextCommands, ConfirmSink nextConfirmations) {
        commands = Objects.requireNonNull(nextCommands, "commands");
        confirmations = Objects.requireNonNull(nextConfirmations, "confirmations");
    }

    private String nextRequestId() { return "storage.req." + (++nextRequest); }
    private String nextDialogId() { return "storage.confirm." + (++nextDialog); }
    public boolean isPending(String intent) { return intent != null && pending.containsKey(intent); }
    public boolean anyPending() { return !pending.isEmpty(); }
    public boolean awaitingConfirmation() { return pendingConfirm != null; }
    public String pendingDialogId() { return pendingConfirm == null ? "" : pendingConfirm.dialogId(); }
    public String pendingRequestId(String intent) {
        PendingIntent value = pending.get(intent);
        return value == null ? "" : value.requestId();
    }

    /** Only a changed readback releases pending guards; it never re-submits or replays. */
    public void observeRevision(StorageViewState state, String revision) {
        if (state == null) return;
        state.observeRevision(revision);
        if (revision == null) return;
        pending.entrySet().removeIf(entry -> !revision.equals(entry.getValue().submittedRevision()));
    }

    public Outcome workspace(StorageViewState state, String action, String workspaceId, String name) {
        if (state == null || action == null || !WORKSPACE_ACTIONS.contains(action)) return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        switch (action) {
            case "select" -> {
                if (blank(workspaceId)) return Outcome.rejected(CODE_REJECTED);
                args.put("workspaceId", workspaceId);
            }
            case "create" -> {
                if (blank(name)) return Outcome.rejected(CODE_REJECTED);
                args.put("name", name);
            }
            case "rename" -> {
                if (blank(workspaceId) || blank(name)) return Outcome.rejected(CODE_REJECTED);
                args.put("workspaceId", workspaceId);
                args.put("name", name);
            }
            case "delete" -> {
                if (blank(workspaceId)) return Outcome.rejected(CODE_REJECTED);
                args.put("workspaceId", workspaceId);
                return requestConfirmation(state, WORKSPACE, args, "workspace.delete|" + workspaceId);
            }
        }
        return submitIntent(state, "workspace." + action + "|" + Objects.toString(args.get("workspaceId"), "")
                + "|" + Objects.toString(name, ""), WORKSPACE, args, null);
    }

    public Outcome region(StorageViewState state, String action, String regionId, String rule, Integer priority,
            String listMode) {
        if (state == null || action == null || !REGION_ACTIONS.contains(action)) return Outcome.rejected(CODE_REJECTED);
        if (blank(regionId)) return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        args.put("regionId", regionId);
        switch (action) {
            case "create", "update" -> {
                if (rule == null || !RULES.contains(rule) || priority == null || priority < 0
                        || listMode == null || !LIST_MODES.contains(listMode)) return Outcome.rejected(CODE_REJECTED);
                args.put("rule", rule);
                args.put("priority", priority);
                args.put("listMode", listMode);
            }
            case "delete" -> {
                return requestConfirmation(state, REGION, args, "region.delete|" + regionId);
            }
            default -> { }
        }
        return submitIntent(state, "region." + action + "|" + regionId + "|" + Objects.toString(rule, "")
                + "|" + Objects.toString(priority, "") + "|" + Objects.toString(listMode, ""),
                REGION, args, null);
    }

    public Outcome list(StorageViewState state, String action, String listId, String targetKind, String targetKey) {
        if (state == null || action == null || !LIST_ACTIONS.contains(action) || blank(listId))
            return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        args.put("listId", listId);
        if (action.equals("add") || action.equals("remove")) {
            if (blank(targetKind) || blank(targetKey)) return Outcome.rejected(CODE_REJECTED);
            args.put("targetKind", targetKind);
            args.put("targetKey", targetKey);
        } else {
            return requestConfirmation(state, LIST, args, "list.clear|" + listId);
        }
        return submitIntent(state, "list." + action + "|" + listId + "|" + targetKind + "|" + targetKey,
                LIST, args, null);
    }

    public Outcome listAdd(StorageViewState state, String listId, String targetKind, String targetKey) {
        return list(state, "add", listId, targetKind, targetKey);
    }
    public Outcome listRemove(StorageViewState state, String listId, String targetKind, String targetKey) {
        return list(state, "remove", listId, targetKind, targetKey);
    }
    public Outcome listClear(StorageViewState state, String listId) {
        return list(state, "clear", listId, "", "");
    }

    public Outcome permission(StorageViewState state, String action, String workspaceId, String subject,
            String permissionKey) {
        if (state == null || action == null || !PERMISSION_ACTIONS.contains(action)
                || blank(workspaceId) || blank(subject) || blank(permissionKey))
            return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        args.put("workspaceId", workspaceId);
        args.put("subject", subject);
        args.put("permissionKey", permissionKey);
        return submitIntent(state, "permission." + action + "|" + workspaceId + "|" + subject + "|" + permissionKey,
                PERMISSION, args, null);
    }

    public Outcome line(StorageViewState state, String action, String lineId, String endpointId,
            String containerRef, LineMode mode) {
        if (state == null || action == null || !LINE_ACTIONS.contains(action) || blank(lineId))
            return Outcome.rejected(CODE_REJECTED);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("action", action);
        args.put("lineId", lineId);
        switch (action) {
            case "bind" -> {
                if (blank(endpointId) || blank(containerRef)) return Outcome.rejected(CODE_REJECTED);
                args.put("endpointId", endpointId);
                args.put("containerRef", containerRef);
            }
            case "unbind" -> {
                return requestConfirmation(state, LINE, args, "line.unbind|" + lineId);
            }
            case "mode" -> {
                if (mode == null) return Outcome.rejected(CODE_REJECTED);
                args.put("mode", mode.name());
            }
        }
        return submitIntent(state, "line." + action + "|" + lineId + "|" + Objects.toString(endpointId, "")
                + "|" + Objects.toString(containerRef, "") + "|" + (mode == null ? "" : mode.name()),
                LINE, args, null);
    }

    private Outcome requestConfirmation(StorageViewState state, String type, Map<String, Object> args, String intent) {
        if (pending.containsKey(intent)) {
            PendingIntent old = pending.get(intent);
            return new Outcome(false, true, false, "", old.requestId(), CODE_UNCERTAIN, null);
        }
        if (pendingConfirm != null) {
            return new Outcome(false, false, true, pendingConfirm.dialogId(), "", "", null);
        }
        String dialogId = nextDialogId();
        String actionId = "storage.delete:" + type + ":" + intent;
        CommanderDialogs.ConfirmRequest request = new CommanderDialogs.ConfirmRequest(dialogId,
                "rts.ui.storage.title", "rts.ui.storage.confirm.delete", actionId, true);
        String assigned;
        try { assigned = confirmations.requestConfirm(request); }
        catch (RuntimeException failure) { return Outcome.rejected(CODE_UNCERTAIN); }
        if (blank(assigned)) return Outcome.rejected(CODE_UNCERTAIN);
        pendingConfirm = new PendingConfirm(assigned, actionId, type, Map.copyOf(args), intent);
        return new Outcome(false, false, true, assigned, "", "", null);
    }

    /** Polls the one-shot confirmation exactly once; empty (cancel/unresolved) never submits. */
    public Outcome pollConfirmation(StorageViewState state) {
        if (state == null || pendingConfirm == null) return Outcome.rejected(CODE_REJECTED);
        PendingConfirm waiting = pendingConfirm;
        Optional<CommanderDialogs.ConfirmRequest> approved;
        try { approved = confirmations.takeConfirmed(waiting.dialogId()); }
        catch (RuntimeException failure) { approved = Optional.empty(); }
        if (approved == null || approved.isEmpty())
            return new Outcome(false, false, true, waiting.dialogId(), "", "", null);
        pendingConfirm = null;
        CommanderDialogs.ConfirmRequest request = approved.get();
        if (!waiting.dialogId().equals(request.id()) || !waiting.actionId().equals(request.actionId()))
            return Outcome.rejected(CODE_REJECTED);
        return submitIntent(state, waiting.intent(), waiting.type(), waiting.args(), request.id());
    }

    public boolean cancelConfirmation() {
        if (pendingConfirm == null) return false;
        pendingConfirm = null;
        return true;
    }

    private Outcome submitIntent(StorageViewState state, String intent, String type, Map<String, Object> sourceArgs,
            String confirmToken) {
        PendingIntent old = pending.get(intent);
        if (old != null) return new Outcome(false, true, false, "", old.requestId(), CODE_UNCERTAIN, null);
        if (anyPending()) return new Outcome(false, true, false, "", "", CODE_UNCERTAIN, null);
        String requestId = nextRequestId();
        LinkedHashMap<String, Object> args = new LinkedHashMap<>(sourceArgs);
        pending.put(intent, new PendingIntent(requestId, state.revision()));
        UiCommand command;
        try { command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, type, args, confirmToken, false); }
        catch (RuntimeException invalid) { pending.remove(intent); return Outcome.rejected(CODE_REJECTED); }
        UiResult result;
        try { result = commands.submit(command); }
        catch (RuntimeException failure) {
            return new Outcome(false, true, false, "", requestId, CODE_UNCERTAIN, null);
        }
        if (result == null) return new Outcome(false, true, false, "", requestId, CODE_UNCERTAIN, null);
        if (!result.ok()) {
            pending.remove(intent);
            String code = result.code() == null || result.code().isBlank() ? CODE_REJECTED : result.code();
            return new Outcome(false, false, false, "", requestId, code, result);
        }
        return new Outcome(true, true, false, "", requestId, "", result);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
}
