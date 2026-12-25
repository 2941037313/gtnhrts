package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionPort;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * One configure window slot operation exclusively through P041 InteractionPort. The stable opId
 * is sent at most once per instruction; unknown/timeout/cursor-pending are never replayed or dropped.
 */
public final class ConfigureMachineAction extends ActionDriver {
    @Override
    protected ActionReceipt performReady(ActionContext context) {
        ActionRequest req = context.request();
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, target(req), face(req),
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "configure-recheck-failed", ActionStatus.REJECTED);
        context.attach("aim", aim);
        Optional<InteractionPort> found = context.find(InteractionPort.class);
        if (found.isEmpty()) return failed(context, ActionCodes.UNSUPPORTED, "interaction-port-unavailable",
                ActionStatus.REJECTED);
        InteractionPort port = found.get();
        Optional<InteractionSession> sessionOpt = context.attachment("cfgSession", InteractionSession.class);
        if (sessionOpt.isEmpty()) {
            ActionProtectionGuard.Verdict protection = ActionProtectionGuard.check(context, target(req),
                    "CONFIGURE", aim.snapshot().revision(), false);
            if (!protection.allowed()) return failed(context, protection.code(), protection.reason(),
                    ActionStatus.REJECTED);
            InteractionSession opened;
            try {
                opened = port.open(aim.target(), OpenPolicy.standard());
            } catch (RuntimeException unavailable) {
                return failed(context, ActionCodes.WINDOW_UNUSABLE, "open-failed", ActionStatus.UNKNOWN);
            }
            if (opened == null) return failed(context, ActionCodes.WINDOW_UNUSABLE, "open-returned-null",
                    ActionStatus.UNKNOWN);
            context.markEffectSent();
            context.attach("cfgSession", opened);
            context.attach("cfgOpenAt", context.tick());
            context.attach("cfgOpId", context.instructionIdText() + "#cfg");
            context.attach("cfgClickSent", Boolean.FALSE);
            return running(context);
        }
        InteractionSession session = sessionOpt.get();
        boolean clickSent = context.attachment("cfgClickSent", Boolean.class).orElse(false);
        if (!clickSent) return prepareClick(context, port, session, aim, req);
        return verifyClick(context, port, session, req);
    }

    private ActionReceipt prepareClick(ActionContext context, InteractionPort port, InteractionSession session,
            TargetAimVerifier.Verdict aim, ActionRequest req) {
        WindowSnapshot snapshot;
        try {
            snapshot = port.read(session);
        } catch (RuntimeException unavailable) {
            snapshot = null;
        }
        if (snapshot != null && session.state() == SessionState.CONFIRMED && session.identity() != null) {
            if (snapshot.identity().windowId() == 0 || !snapshot.fullySynced()) {
                abort(context, "predicted-or-unsynced-window");
                return failed(context, ActionCodes.INT_STALE, "window-unconfirmed-or-unsynced",
                        ActionStatus.REJECTED);
            }
        } else if (session.state() == SessionState.CONFIRMED || session.state() == SessionState.FAILED
                || session.state() == SessionState.YIELDED || session.state() == SessionState.CLOSED) {
            abort(context, "window-unusable");
            return failed(context, ActionCodes.INT_STALE, "window-state-unusable", ActionStatus.REJECTED);
        } else {
            long openedAt = context.attachment("cfgOpenAt", Long.class).orElse(context.tick());
            long timeout = OpenPolicy.standard().openTimeoutTicks() + OpenPolicy.standard().syncTimeoutTicks();
            if (!context.effectSent() || context.tick() - openedAt <= timeout) return running(context);
            abort(context, "window-unconfirmed");
            return failed(context, ActionCodes.WINDOW_UNUSABLE, "window-not-confirmed", ActionStatus.UNKNOWN);
        }
        WindowIdentity identity = snapshot.identity();
        context.evidence("window_id", identity.windowId());
        if (!identity.target().equals(aim.target().pos())
                || !identity.containerType().equals(req.get("containerType"))) {
            abort(context, "wrong-window");
            return failed(context, ActionCodes.INT_WINDOW, "wrong-window-identity", ActionStatus.REJECTED);
        }
        if (!identity.equals(session.identity())) {
            abort(context, "wrong-window");
            return failed(context, ActionCodes.INT_SLOT, "session-snapshot-identity-mismatch",
                    ActionStatus.REJECTED);
        }
        int slotIndex = Integer.parseInt(req.get("slot"));
        WindowSlot slot = null;
        for (WindowSlot candidate : snapshot.slots()) if (candidate.index() == slotIndex) slot = candidate;
        if (slot == null) {
            return rejectAndClose(context, port, session, ActionCodes.INT_SLOT, "slot-missing", snapshot);
        }
        context.evidence("slot_before", slotToken(slot));
        context.evidence("cursor_before", cursorToken(snapshot.cursor()));
        String expectedToken = req.get("expectedItemToken");
        int expectedCount = Integer.parseInt(req.get("expectedCount"));
        String actualToken = slot.itemToken() == null ? "" : slot.itemToken();
        if (slot.count() != expectedCount || (expectedCount > 0 && !actualToken.equals(expectedToken))
                || (expectedCount == 0 && expectedToken != null && !actualToken.equals(expectedToken))) {
            return rejectAndClose(context, port, session, ActionCodes.TARGET_CHANGED, "slot-precondition-mismatch",
                    snapshot);
        }
        if (snapshot.cursor().count() > 0) {
            // Never drop cursor items or close with a pending cursor. Release our binding only.
            context.evidence("CURSOR_PENDING", "true");
            context.evidence("cursor_after", cursorToken(snapshot.cursor()));
            try {
                port.abortPending(session, "cursor-pending");
            } catch (RuntimeException ignored) {
            }
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.PARTIAL,
                    context.snapshotEvidence(), context.tick(), ActionCodes.INT_CURSOR);
        }
        String opId = context.attachment("cfgOpId", String.class).orElse(context.instructionIdText() + "#cfg");
        ClickOp op;
        try {
            op = new ClickOp(opId, identity, slotIndex, com.gtnhrts.rts.api.interact.ClickKind
                    .valueOf(req.get("clickKind")), Integer.parseInt(req.get("button")),
                    expectedCount > 0 ? expectedToken : null, expectedCount);
        } catch (RuntimeException invalid) {
            return rejectAndClose(context, port, session, ActionCodes.INVALID_ARGS, "invalid-click-op", snapshot);
        }
        context.attach("cfgClickSent", Boolean.TRUE);
        context.markEffectSent();
        context.attach("cfgOp", op);
        context.evidence("op_id", opId);
        ClickReceipt receipt;
        try {
            receipt = port.click(session, op);
        } catch (RuntimeException unavailable) {
            receipt = null;
        }
        context.attach("cfgReceipt", receipt == null ? new ClickReceipt(opId, ClickStatus.UNKNOWN, 0,
                identity, snapshot.observation(), ActionCodes.UNCONFIRMED) : receipt);
        return running(context);
    }

    private ActionReceipt verifyClick(ActionContext context, InteractionPort port, InteractionSession session,
            ActionRequest req) {
        ClickReceipt receipt = context.attachment("cfgReceipt", ClickReceipt.class).orElse(null);
        ClickOp op = context.attachment("cfgOp", ClickOp.class).orElse(null);
        if (receipt == null || op == null) {
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.UNKNOWN,
                    ActionRecovery.merge(context, "reason", "click-result-missing", "replay", "forbidden"),
                    context.tick(), ActionCodes.INT_UNSUPPORTED_FLIGHT);
        }
        context.evidence("click_status", receipt.status().name());
        if (!receipt.opId().equals(op.opId()) || !receipt.window().equals(op.expectedWindow())) {
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.UNKNOWN,
                    ActionRecovery.merge(context, "reason", "receipt-identity-mismatch", "replay", "forbidden"),
                    context.tick(), ActionCodes.INT_REUSED_OP);
        }
        if (receipt.status() == ClickStatus.NOT_SENT) {
            ActionReceipt notSent = finishRejected(context, receipt, "click-not-sent");
            if (session.state() == SessionState.CONFIRMED) safeClose(port, session, CloseReason.NORMAL);
            context.detach("cfgSession");
            return notSent;
        }
        if (receipt.status() == ClickStatus.REJECTED) {
            ActionReceipt rejected = finishRejected(context, receipt, "click-rejected");
            if (session.state() == SessionState.CONFIRMED) safeClose(port, session, CloseReason.NORMAL);
            context.detach("cfgSession");
            return rejected;
        }
        if (receipt.status() == ClickStatus.TIMEOUT || receipt.status() == ClickStatus.UNKNOWN) {
            try {
                port.abortPending(session, "click-uncertain");
            } catch (RuntimeException ignored) {
            }
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.UNKNOWN,
                    ActionRecovery.merge(context, "reason", "click-uncertain", "replay", "forbidden"), context.tick(),
                    receipt.status() == ClickStatus.TIMEOUT ? ActionCodes.INT_YIELDED : ActionCodes.INT_OWNERSHIP);
        }
        WindowSnapshot after;
        try {
            after = port.read(session);
        } catch (RuntimeException unavailable) {
            after = null;
        }
        if (after == null || !after.fullySynced() || after.identity().windowId() == 0
                || !after.identity().equals(op.expectedWindow())) {
            try {
                port.abortPending(session, "readback-uncertain");
            } catch (RuntimeException ignored) {
            }
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.UNKNOWN,
                    ActionRecovery.merge(context, "reason", "readback-unconfirmed", "replay", "forbidden"),
                    context.tick(), ActionCodes.INT_STALE);
        }
        WindowSlot slotAfter = null;
        for (WindowSlot candidate : after.slots()) if (candidate.index() == op.slot()) slotAfter = candidate;
        context.evidence("slot_after", slotAfter == null ? "missing" : slotToken(slotAfter));
        context.evidence("cursor_after", cursorToken(after.cursor()));
        context.evidence("accepted_count", receipt.acceptedCount());
        if (slotAfter == null) return finishUncertain(context, port, session, "slot-after-missing");
        String beforeSlot = context.snapshotEvidence().entries().get("slot_before");
        String beforeCursor = context.snapshotEvidence().entries().get("cursor_before");
        boolean changed = !slotToken(slotAfter).equals(beforeSlot)
                || !cursorToken(after.cursor()).equals(beforeCursor);
        if (receipt.status() == ClickStatus.PARTIAL) {
            return finishPartial(context, port, session, after, receipt.acceptedCount());
        }
        if (receipt.status() != ClickStatus.ACCEPTED) {
            return finishUncertain(context, port, session, "unknown-click-status");
        }
        if (!changed) {
            return finishUncertain(context, port, session, "accepted-but-readback-unchanged");
        }
        if (after.cursor().count() > 0) {
            context.evidence("CURSOR_PENDING", "true");
            try {
                port.abortPending(session, "cursor-pending");
            } catch (RuntimeException ignored) {
            }
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.PARTIAL,
                    context.snapshotEvidence(), context.tick(), ActionCodes.INT_CURSOR);
        }
        CloseReceipt closed = safeClose(port, session, CloseReason.NORMAL);
        if (closed == null || (closed.status() != CloseStatus.CLOSED && closed.status() != CloseStatus.ALREADY_CLOSED)) {
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.PARTIAL,
                    ActionRecovery.merge(context, "close_status", closed == null ? "unknown" : closed.status().name(),
                            "CURSOR_PENDING", "true"), context.tick(), ActionCodes.INT_CURSOR);
        }
        context.evidence("close_status", closed.status().name());
        context.detach("cfgSession");
        context.state(ActionState.DONE);
        return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.ACCEPTED,
                context.snapshotEvidence(), context.tick(), "");
    }

    private ActionReceipt finishPartial(ActionContext context, InteractionPort port, InteractionSession session,
            WindowSnapshot after, int acceptedCount) {
        context.evidence("accepted_count", acceptedCount);
        if (after.cursor().count() > 0) {
            context.evidence("CURSOR_PENDING", "true");
            try {
                port.abortPending(session, "cursor-pending");
            } catch (RuntimeException ignored) {
            }
            context.detach("cfgSession");
            return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.PARTIAL,
                    context.snapshotEvidence(), context.tick(), ActionCodes.INT_CURSOR);
        }
        CloseReceipt closed = safeClose(port, session, CloseReason.NORMAL);
        context.evidence("close_status", closed == null ? "unknown" : closed.status().name());
        context.detach("cfgSession");
        context.state(ActionState.DONE);
        return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE,
                ActionStatus.PARTIAL,
                context.snapshotEvidence(), context.tick(), "");
    }

    private ActionReceipt finishRejected(ActionContext context, ClickReceipt receipt, String reason) {
        context.evidence("reason", reason);
        context.evidence("accepted_count", receipt.acceptedCount());
        return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.REJECTED,
                context.snapshotEvidence(), context.tick(), ActionCodes.REJECTED);
    }

    private ActionReceipt finishUncertain(ActionContext context, InteractionPort port, InteractionSession session,
            String reason) {
        try {
            port.abortPending(session, reason);
        } catch (RuntimeException ignored) {
        }
        context.detach("cfgSession");
        return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.UNKNOWN,
                ActionRecovery.merge(context, "reason", reason, "replay", "forbidden"), context.tick(),
                ActionCodes.UNCONFIRMED);
    }

    private ActionReceipt rejectAndClose(ActionContext context, InteractionPort port, InteractionSession session,
            String code, String reason, WindowSnapshot snapshot) {
        context.evidence("reason", reason);
        if (snapshot.cursor().count() == 0) safeClose(port, session, CloseReason.NORMAL);
        context.detach("cfgSession");
        return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.REJECTED,
                context.snapshotEvidence(), context.tick(), code);
    }

    private static CloseReceipt safeClose(InteractionPort port, InteractionSession session, CloseReason reason) {
        try {
            return port.close(session, reason);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    @Override
    protected void abort(ActionContext context, String reason) {
        Optional<InteractionSession> found = context.attachment("cfgSession", InteractionSession.class);
        if (found.isEmpty()) {
            super.abort(context, reason);
            return;
        }
        InteractionSession session = found.get();
        context.detach("cfgSession");
        Optional<InteractionPort> port = context.find(InteractionPort.class);
        if (port.isEmpty()) return;
        CursorView cursor = null;
        try {
            WindowSnapshot snapshot = port.get().read(session);
            if (snapshot != null) cursor = snapshot.cursor();
        } catch (RuntimeException ignored) {
        }
        try {
            port.get().abortPending(session, reason == null ? "yield" : reason);
        } catch (RuntimeException ignored) {
        }
        if (cursor != null && cursor.count() == 0) {
            safeClose(port.get(), session, CloseReason.YIELD);
        }
        super.abort(context, reason);
    }

    @Override
    public ActionReceipt reconcile(ActionContext context, ActionRequest request) {
        // Read-only: only reads an already attached session; never open/click/close/abort.
        Optional<InteractionSession> session = context.attachment("cfgSession", InteractionSession.class);
        Optional<InteractionPort> port = context.find(InteractionPort.class);
        if (session.isEmpty() || port.isEmpty()) {
            return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "no-existing-session");
        }
        try {
            WindowSnapshot snapshot = port.get().read(session.get());
            if (snapshot == null || !snapshot.fullySynced() || snapshot.identity().windowId() == 0
                    || !snapshot.identity().target().equals(worldTarget(request))) {
                return ActionRecovery.uncertain(context, ActionCodes.INT_STALE, "window-not-confirmed");
            }
            if (snapshot.cursor().count() > 0) {
                return new ActionReceipt(context.instructionIdText(), ActionKind.CONFIGURE, ActionStatus.PARTIAL,
                        ActionRecovery.merge(context, "CURSOR_PENDING", "true", "reconcile", "read-only"),
                        context.tick(), ActionCodes.INT_CURSOR);
            }
            return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "read-only-insufficient-proof");
        } catch (RuntimeException unavailable) {
            return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "reconcile-read-failed");
        }
    }

    private static com.gtnhrts.rts.api.world.WorldPos worldTarget(ActionRequest request) {
        return new com.gtnhrts.rts.api.world.WorldPos(Integer.parseInt(request.required("dim")),
                new BlockPos(Integer.parseInt(request.required("x")), Integer.parseInt(request.required("y")),
                        Integer.parseInt(request.required("z"))));
    }

    private static String slotToken(WindowSlot slot) {
        return (slot.itemToken() == null ? "" : slot.itemToken()) + "|" + slot.count();
    }

    private static String cursorToken(CursorView cursor) {
        return (cursor.itemToken() == null ? "" : cursor.itemToken()) + "|" + cursor.count();
    }
}
