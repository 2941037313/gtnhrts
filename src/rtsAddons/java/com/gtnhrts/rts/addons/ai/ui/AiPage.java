package com.gtnhrts.rts.addons.ai.ui;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ext.ai.ApprovalBinding;
import com.gtnhrts.rts.api.ext.ai.ApprovalDecision;
import com.gtnhrts.rts.api.ui.UiCommand;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Neutral read-only AI page presenter; submits only UiCommand through an injected host port. */
public final class AiPage {
    public static final String PAGE_ID = "rts.ai.chat";
    public static final String CHAT_SEND = "ai.chat.send", APPROVAL_DECIDE = "ai.approval.decide", CANCEL = "ai.cancel", STOP = "ai.stop";
    private final AiPageUiPort port; private long sequence;
    public AiPage(AiPageUiPort port) { this.port = Objects.requireNonNull(port); }
    public AiPageState state(long nowMs) { AiPageState s = port.read(nowMs); return s == null ? new AiPageState(false, false, java.util.List.of(), java.util.List.of(), java.util.List.of(), "RTS-AI-001") : s; }
    public boolean available(long nowMs) { return state(nowMs).pageAvailable(); }
    /** IME composing Enter never submits; prompt travels only in the command, never in logs. */
    public boolean sendChat(String input, boolean composing, long nowMs) {
        if (composing || input == null || input.isBlank() || !available(nowMs)) return false;
        Map<String,Object> args = new LinkedHashMap<>(); args.put("message", input);
        return port.submit(command(CHAT_SEND, args, null));
    }
    /** Approval button requires explicit human origin and an unchanged, current, unexpired binding. */
    public boolean decideApproval(AiApprovalView view, ApprovalDecision decision, boolean humanOrigin, long nowMs) {
        if (view == null || decision == null || !humanOrigin || !view.canDecide(true, nowMs) || !available(nowMs)) return false;
        Optional<ApprovalBinding> current = port.currentBinding(view.approvalId());
        if (current.isEmpty() || !view.bindingMatches(current.get())) return false;
        ApprovalBinding b = current.get();
        Map<String,Object> args = new LinkedHashMap<>();
        args.put("approvalId", b.approvalId()); args.put("requestId", b.requestId()); args.put("decision", decision.name());
        args.put("planHash", b.planHash()); args.put("argsHash", b.argsHash());
        return port.submit(command(APPROVAL_DECIDE, args, null));
    }
    public boolean cancel(String requestId, long nowMs) {
        if (requestId == null || requestId.isBlank() || !available(nowMs)) return false;
        Map<String,Object> args = new LinkedHashMap<>(); args.put("requestId", requestId);
        return port.submit(command(CANCEL, args, null));
    }
    public boolean stop(long nowMs) { if (!available(nowMs)) return false; return port.submit(command(STOP, new LinkedHashMap<>(), null)); }
    /** Whether a model/tool-originated result is allowed to render approval buttons: never. */
    public static boolean allowsApprovalControl(boolean humanOrigin, AiToolCardView card) { return humanOrigin && card != null && false; }
    private UiCommand command(String type, Map<String,Object> args, String confirmToken) { sequence++; return new UiCommand("ai-ui-" + sequence, CommandOrigin.PLAYER_UI, type, args, confirmToken, false); }
    public long submittedIntents() { return sequence; }
}
