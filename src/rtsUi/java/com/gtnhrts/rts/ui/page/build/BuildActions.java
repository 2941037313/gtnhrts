package com.gtnhrts.rts.ui.page.build;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiCommand;
import com.gtnhrts.rts.api.ui.UiResult;
import com.gtnhrts.rts.ui.commander.CommanderDialogs;
import com.gtnhrts.rts.ui.commander.CommanderPageContext;
import com.gtnhrts.rts.ui.core.runtime.PendingCommand;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure command DTO/whitelist layer. Only builds UiCommands and delegates submit/confirm to P108;
 * ok=true means accepted-for-tracking, never business success; pending is never resubmitted.
 */
public final class BuildActions {
    public static final Set<String> TYPES = Set.of("build.blueprint", "build.project", "build.plan", "build.wire");
    private record PendingConfirm(String dialogId, String type, Map<String, Object> args, String key) { }
    private final BuildPage page;
    private final CommanderPageContext context;
    private int sequence = 1;
    private final LinkedHashMap<String, String> pendingByKey = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> keyByRequest = new LinkedHashMap<>();
    private final LinkedHashMap<String, PendingConfirm> confirmations = new LinkedHashMap<>();
    private final LinkedHashSet<String> seenResults = new LinkedHashSet<>();
    private String failureCode = "", failureMessageKey = "", lastAcceptedRequestId = "";
    private UiResult lastResult;

    BuildActions(BuildPage page, CommanderPageContext context) {
        this.page = Objects.requireNonNull(page, "page");
        this.context = Objects.requireNonNull(context, "context");
    }
    private String nextRequestId() { return "build-" + (sequence++); }
    private String nextDialogId() { return "build-confirm-" + (sequence++); }
    public String failureCode() { return failureCode; }
    public String failureMessageKey() { return failureMessageKey; }
    public boolean failed() { return !failureCode.isEmpty(); }
    public String lastAcceptedRequestId() { return lastAcceptedRequestId; }
    public UiResult lastResult() { return lastResult; }
    public int pendingCount() { return pendingByKey.size(); }
    public boolean isPending(String key) { return key != null && pendingByKey.containsKey(key); }
    public String pendingRequestId(String key) { return key == null ? null : pendingByKey.get(key); }
    public int pendingConfirmationCount() { return confirmations.size(); }
    public boolean hasPendingConfirmation(String key) {
        for (PendingConfirm pending : confirmations.values()) if (pending.key().equals(key)) return true;
        return false;
    }
    /** Drops a cancelled page dialog without submitting; the P108 overlay is already resolved. */
    public boolean cancelConfirmation(String dialogId) {
        return dialogId != null && confirmations.remove(dialogId) != null;
    }
    private void fail(String code, String messageKey) {
        failureCode = code == null || code.isBlank() ? "RTS-UI-003" : code;
        failureMessageKey = messageKey == null || messageKey.isBlank()
                ? "rts.ui.build.state.outcomeUnknown" : messageKey;
    }
    private void clearFailure() { failureCode = ""; failureMessageKey = ""; }
    private boolean readOnlyBlocked() {
        if (!page.stateReadOnly()) return false;
        fail("RTS-UI-004", "rts.ui.build.state.outcomeUnknown");
        return true;
    }
    public static boolean allowedArgs(String type, Map<String, Object> args) {
        if (!TYPES.contains(type) || args == null) return false;
        String action = string(args.get("action"));
        if (action == null) return false;
        Set<String> allowed = switch (type) {
            case "build.blueprint" -> Set.of("action", "blueprintId", "selectionRef");
            case "build.project" -> Set.of("action", "blueprintId", "projectionId", "anchorRef");
            case "build.plan" -> Set.of("action", "planId", "blueprintId", "kind", "placementRef", "phaseId");
            case "build.wire" -> Set.of("action", "wirePlanId", "routeKey", "planId");
            default -> Set.of();
        };
        if (!allowed.containsAll(args.keySet())) return false;
        for (Object value : args.values()) if (!(value instanceof String s) || s.isBlank() || s.length() > 200) return false;
        return switch (type) {
            case "build.blueprint" -> switch (action) {
                case "select", "delete" -> token(args.get("blueprintId")) && args.get("selectionRef") == null;
                case "capture" -> token(args.get("selectionRef")) && args.get("blueprintId") == null;
                default -> false;
            };
            case "build.project" -> switch (action) {
                case "start" -> token(args.get("blueprintId")) && (token(args.get("projectionId"))
                        || token(args.get("anchorRef"))) && args.get("blueprintId") != null;
                case "stop" -> token(args.get("projectionId")) && args.get("blueprintId") == null
                        && args.get("anchorRef") == null;
                default -> false;
            };
            case "build.plan" -> switch (action) {
                case "create" -> token(args.get("blueprintId")) && Set.of("BUILD", "DEMOLISH", "REPAIR")
                        .contains(args.get("kind")) && token(args.get("placementRef"));
                case "confirm", "cancel" -> token(args.get("planId")) && args.get("blueprintId") == null
                        && args.get("kind") == null && args.get("placementRef") == null && args.get("phaseId") == null;
                case "locate" -> token(args.get("planId")) && token(args.get("phaseId"))
                        && args.get("blueprintId") == null && args.get("kind") == null
                        && args.get("placementRef") == null;
                default -> false;
            };
            case "build.wire" -> switch (action) {
                case "plan", "apply" -> token(args.get("wirePlanId")) && token(args.get("routeKey"))
                        && token(args.get("planId"));
                case "cancel" -> token(args.get("wirePlanId")) && args.get("routeKey") == null
                        && args.get("planId") == null;
                default -> false;
            };
            default -> false;
        };
    }
    private static boolean token(Object value) {
        return value instanceof String s && !s.isBlank() && s.length() <= 160
                && s.matches("[A-Za-z0-9_.:/-]+");
    }
    private static String string(Object value) { return value instanceof String s ? s : null; }
    private void observe(String key, UiResult result) {
        if (result == null) { fail("RTS-UI-008", "rts.ui.build.state.outcomeUnknown"); return; }
        lastResult = result;
        if (result.pending()) return;
        pendingByKey.remove(key);
        if (result.ok()) { lastAcceptedRequestId = result.requestId(); return; }
        boolean unknown = "RTS-UI-008".equals(result.code());
        fail(result.code(), unknown || result.messageKey() == null || result.messageKey().isBlank()
                ? "rts.ui.build.state.outcomeUnknown" : result.messageKey());
    }
    private UiResult submit(String type, Map<String, Object> args, String key, boolean dryRun, String confirmToken) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(key, "key");
        if (readOnlyBlocked()) return null;
        if (!allowedArgs(type, args)) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        if (pendingByKey.containsKey(key)) { fail("RTS-UI-003", "rts.ui.build.state.pending"); return null; }
        String requestId = nextRequestId();
        UiCommand command;
        try {
            command = new UiCommand(requestId, CommandOrigin.PLAYER_UI, type, Map.copyOf(args), confirmToken, dryRun);
        } catch (RuntimeException invalid) {
            fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null;
        }
        UiResult result;
        try { result = context.submit(command); }
        catch (RuntimeException failure) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        keyByRequest.put(requestId, key);
        if (result != null && result.pending()) pendingByKey.put(key, requestId);
        observe(key, result);
        return result;
    }
    /** Reconciles only P104-tracked own requests; completed results are observed once, never resent. */
    public boolean refresh() {
        String previousCode = failureCode, previousMessage = failureMessageKey, previousAccepted = lastAcceptedRequestId;
        UiResult previousResult = lastResult;
        int previousPending = pendingByKey.size();
        try {
            Object section = context.snapshot().sections().get("commands");
            if (!(section instanceof Collection<?> commands)) return false;
            for (Object item : commands) {
                if (!(item instanceof PendingCommand tracked)) continue;
                String key = keyByRequest.get(tracked.requestId());
                if (key == null) continue;
                UiResult result = tracked.result();
                if (result != null) lastResult = result;
                if (!tracked.pending() && result != null) {
                    pendingByKey.remove(key);
                    if (seenResults.add(tracked.requestId())) observe(key, result);
                }
            }
        } catch (RuntimeException failure) {
            fail("RTS-UI-008", "rts.ui.build.state.outcomeUnknown");
        }
        return previousPending != pendingByKey.size() || previousResult != lastResult
                || !Objects.equals(previousCode, failureCode) || !Objects.equals(previousMessage, failureMessageKey)
                || !Objects.equals(previousAccepted, lastAcceptedRequestId);
    }
    public void resetTransient() {
        confirmations.clear(); pendingByKey.clear();
    }
    public UiResult blueprintSelect(String blueprintId) {
        clearFailure();
        return submit("build.blueprint", Map.of("action", "select", "blueprintId", value(blueprintId)),
                "build.blueprint:select:" + value(blueprintId), false, null);
    }
    public UiResult blueprintCapture(String selectionRef) {
        clearFailure();
        return submit("build.blueprint", Map.of("action", "capture", "selectionRef", value(selectionRef)),
                "build.blueprint:capture:" + value(selectionRef), false, null);
    }
    public String requestBlueprintDelete(String blueprintId) {
        clearFailure(); refresh();
        String id = value(blueprintId);
        if (id.isEmpty()) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        return requestConfirmation("build.blueprint", Map.of("action", "delete", "blueprintId", id),
                "build.blueprint:delete:" + id, "rts.ui.build.confirm.demolish", "rts.ui.build.confirm.demolish",
                "dangerous delete", true);
    }
    public UiResult projectStart(String blueprintId, String projectionId, String anchorRef) {
        clearFailure();
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("action", "start");
        if (value(blueprintId).length() > 0) args.put("blueprintId", value(blueprintId));
        if (value(projectionId).length() > 0) args.put("projectionId", value(projectionId));
        if (value(anchorRef).length() > 0) args.put("anchorRef", value(anchorRef));
        return submit("build.project", args, "build.project:start:" + value(projectionId) + ":"
                + value(blueprintId) + ":" + value(anchorRef), false, null);
    }
    public UiResult projectStop(String projectionId) {
        clearFailure();
        return submit("build.project", Map.of("action", "stop", "projectionId", value(projectionId)),
                "build.project:stop:" + value(projectionId), false, null);
    }
    public UiResult planCreateRepair(String blueprintId, String placementRef) {
        clearFailure();
        return submit("build.plan", Map.of("action", "create", "blueprintId", value(blueprintId), "kind",
                        "REPAIR", "placementRef", value(placementRef)),
                "build.plan:create:REPAIR:" + value(blueprintId), false, null);
    }
    public String requestPlanCreate(String kind, String blueprintId, String placementRef) {
        clearFailure(); refresh();
        String k = value(kind), b = value(blueprintId), p = value(placementRef);
        if (!Set.of("BUILD", "DEMOLISH").contains(k) || b.isEmpty() || p.isEmpty()) {
            fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null;
        }
        String title = "DEMOLISH".equals(k) ? "rts.ui.build.confirm.demolish" : "rts.ui.build.confirm.build";
        return requestConfirmation("build.plan", Map.of("action", "create", "blueprintId", b, "kind", k,
                "placementRef", p), "build.plan:create:" + k + ":" + b + ":" + p, title, title, "create " + k, true);
    }
    public UiResult planCancel(String planId) {
        clearFailure();
        return submit("build.plan", Map.of("action", "cancel", "planId", value(planId)),
                "build.plan:cancel:" + value(planId), false, null);
    }
    public String requestPlanConfirm(String planId) {
        clearFailure(); refresh();
        String id = value(planId);
        if (id.isEmpty()) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        return requestConfirmation("build.plan", Map.of("action", "confirm", "planId", id),
                "build.plan:confirm:" + id, "rts.ui.build.confirm.build", "rts.ui.build.confirm.build",
                "confirm plan", true);
    }
    public UiResult planLocate(String planId, String phaseId) {
        clearFailure();
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("action", "locate"); args.put("planId", value(planId)); args.put("phaseId", value(phaseId));
        return submit("build.plan", args, "build.plan:locate:" + value(planId) + ":" + value(phaseId), false, null);
    }
    public UiResult wirePlan(String planId, String routeKey, String wirePlanId) {
        clearFailure();
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("action", "plan"); args.put("planId", value(planId)); args.put("routeKey", value(routeKey));
        args.put("wirePlanId", value(wirePlanId));
        return submit("build.wire", args, "build.wire:plan:" + value(wirePlanId), true, null);
    }
    public String requestWireApply(String planId, String routeKey, String wirePlanId) {
        clearFailure(); refresh();
        String p = value(planId), r = value(routeKey), w = value(wirePlanId);
        if (p.isEmpty() || r.isEmpty() || w.isEmpty()) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        return requestConfirmation("build.wire", Map.of("action", "apply", "planId", p, "routeKey", r,
                "wirePlanId", w), "build.wire:apply:" + w, "rts.ui.build.confirm.wireApply",
                "rts.ui.build.confirm.wireApply", "wire apply", true);
    }
    public UiResult wireCancel(String wirePlanId) {
        clearFailure();
        return submit("build.wire", Map.of("action", "cancel", "wirePlanId", value(wirePlanId)),
                "build.wire:cancel:" + value(wirePlanId), true, null);
    }
    private String requestConfirmation(String type, Map<String, Object> args, String key, String titleKey,
            String messageKey, String actionId, boolean dangerous) {
        if (readOnlyBlocked()) return null;
        if (!allowedArgs(type, args)) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        if (pendingByKey.containsKey(key) || hasPendingConfirmation(key)) {
            fail("RTS-UI-003", "rts.ui.build.state.pending"); return null;
        }
        String dialogId = nextDialogId();
        try {
            String granted = context.confirm(new CommanderDialogs.ConfirmRequest(dialogId, titleKey, messageKey,
                    actionId, dangerous));
            if (granted == null || granted.isBlank()) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        } catch (RuntimeException failure) {
            fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null;
        }
        confirmations.put(dialogId, new PendingConfirm(dialogId, type, Map.copyOf(args), key));
        return dialogId;
    }
    /** Consumes a P108 confirmation exactly once; expired/replayed dialogs never submit. */
    public UiResult confirm(String dialogId) {
        clearFailure();
        if (dialogId == null || dialogId.isBlank()) { fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null; }
        CommanderDialogs.ConfirmRequest granted;
        try { granted = context.takeConfirmed(dialogId).orElse(null); }
        catch (RuntimeException failure) { granted = null; }
        PendingConfirm pending = confirmations.get(dialogId);
        if (pending == null || granted == null || !granted.id().equals(dialogId)) {
            fail("RTS-UI-003", "rts.ui.build.state.outcomeUnknown"); return null;
        }
        confirmations.remove(dialogId);
        return submit(pending.type(), pending.args(), pending.key(), false, granted.id());
    }
    private static String value(String value) { return value == null ? "" : value; }
}
