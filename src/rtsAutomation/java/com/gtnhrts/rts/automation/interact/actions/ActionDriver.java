package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.MovementPolicy;
import com.gtnhrts.rts.api.nav.NavigationHandle;
import com.gtnhrts.rts.api.nav.NavigationRequest;
import com.gtnhrts.rts.api.nav.NavigationService;
import com.gtnhrts.rts.api.nav.NavigationStatus;
import com.gtnhrts.rts.api.nav.Path;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.automation.input.InputOwnerSource;
import com.gtnhrts.rts.automation.input.InputRouteView;
import java.util.Optional;

/**
 * Common pure neutral state machine for the five actions. Each concrete driver is stateless;
 * all per-instruction state/attachments live in ActionContext held by InstructionContext.
 */
public abstract class ActionDriver {
    protected ActionDriver() { }

    /** Action requires/optionally consults protection at the supplied position. */
    protected ActionProtectionGuard.Verdict guardProtection(ActionContext context, long revision) {
        return new ActionProtectionGuard.Verdict("", "not-required", com.gtnhrts.rts.api.build.ProtectionDecision.ALLOW);
    }

    /** Runs only after the fresh target/stand/ray, tools and protection checks in READY. */
    protected abstract ActionReceipt performReady(ActionContext context);

    /** Abort side effects owned by this action. Default releases synthetic input and navigation. */
    protected void abort(ActionContext context, String reason) {
        try {
            context.find(BlockActionPort.class).orElseGet(SyntheticBlockActionPort::new)
                    .release(context, reason);
        } catch (RuntimeException ignored) {
        }
        context.attachment("navHandle", NavigationHandle.class).ifPresent(handle -> {
            try {
                handle.cancel();
            } catch (RuntimeException ignored) {
            }
        });
    }

    public ActionReceipt begin(ActionContext context, ActionRequest request) {
        if (context.cancelRequested()) return cancelled(context, "request-cancelled");
        ActionReceipt yielded = guard(context);
        if (yielded != null) return yielded;
        ActionRequest req = request;
        BlockPos target = target(req);
        TargetAimVerifier.Verdict aim = TargetAimVerifier.verify(context, target, face(req),
                req.get("expectedBlockId"), req.get("expectedStateKey"), Long.parseLong(req.get("maxReachMm")));
        if (!aim.ok()) return failed(context, aim.code(), "target-not-reachable", ActionStatus.REJECTED);
        context.attach("aim", aim);
        context.evidence("target_type", aim.target().expectedType());
        context.evidence("target_face", aim.target().face().name());
        if (aim.spot().feet().equals(aim.snapshot().player().feet())) {
            context.state(ActionState.READY);
            return running(context);
        }
        if (!Boolean.parseBoolean(req.get("autoMove"))) {
            return failed(context, ActionCodes.INT_NO_PATH, "auto-move-disabled", ActionStatus.REJECTED);
        }
        Optional<NavigationService> navigation = context.find(NavigationService.class);
        if (navigation.isEmpty()) {
            return failed(context, ActionCodes.UNSUPPORTED, "navigation-unavailable", ActionStatus.REJECTED);
        }
        NavigationRequest move = new NavigationRequest("action-move:" + context.instructionIdText(), 0L,
                aim.snapshot(), aim.snapshot().player().feet(), aim.target(), MovementPolicy.standard());
        Path plan;
        try {
            plan = navigation.get().plan(move);
        } catch (RuntimeException unavailable) {
            plan = null;
        }
        if (plan == null || plan.status() != NavigationStatus.PLANNED) {
            String code = plan != null && plan.diagnosticCode() != null && !plan.diagnosticCode().isEmpty()
                    ? plan.diagnosticCode() : ActionCodes.INT_NO_PATH;
            return failed(context, code, "navigation-plan-failed", ActionStatus.REJECTED);
        }
        NavigationHandle handle;
        try {
            handle = navigation.get().start(move, plan);
        } catch (RuntimeException unavailable) {
            handle = null;
        }
        if (handle == null) {
            return failed(context, ActionCodes.UNCONFIRMED, "navigation-start-unavailable", ActionStatus.UNKNOWN);
        }
        context.attach("navHandle", handle);
        context.attach("navRequest", move);
        context.state(ActionState.MOVING);
        return running(context);
    }

    public ActionReceipt tick(ActionContext context) {
        if (context.state().terminal()) {
            return context.attachment("lastReceipt", ActionReceipt.class).orElseGet(() -> running(context));
        }
        if (context.cancelRequested()) {
            abort(context, "cancel");
            if (context.effectSent()) {
                context.evidence("cancelled", "request-cancelled");
                context.evidence("pending", "unconfirmed");
                ActionReceipt pending = new ActionReceipt(context.instructionIdText(), context.kind(),
                        ActionStatus.UNKNOWN, context.snapshotEvidence(), context.tick(), ActionCodes.INT_CANCELLED);
                context.attach("lastReceipt", pending);
                context.state(ActionState.YIELDED);
                ActionDiagnostics.record(context, pending.code(), "request-cancelled-pending");
                return pending;
            }
            return cancelled(context, "request-cancelled");
        }
        ActionReceipt yielded = guard(context);
        if (yielded != null) return yielded;
        return switch (context.state()) {
            case INIT -> failed(context, ActionCodes.INVALID_ARGS, "not-begun", ActionStatus.REJECTED);
            case MOVING -> tickMoving(context);
            case READY, AIMING, SENT, VERIFYING -> {
                ActionReceipt receipt = performReady(context);
                context.attach("lastReceipt", receipt);
                if (receipt.status() == ActionStatus.ACCEPTED || receipt.status() == ActionStatus.PARTIAL
                        || receipt.status() == ActionStatus.REJECTED || receipt.status() == ActionStatus.TIMEOUT
                        || receipt.status() == ActionStatus.UNKNOWN) {
                    context.state(receipt.status() == ActionStatus.ACCEPTED
                            || receipt.status() == ActionStatus.PARTIAL ? ActionState.DONE : ActionState.FAILED);
                } else if (receipt.status() == ActionStatus.NOT_SENT && !receipt.code().isEmpty()) {
                    context.state(receipt.code().equals(ActionCodes.INT_CANCELLED)
                            || receipt.code().equals(ActionCodes.INT_YIELDED) ? ActionState.YIELDED : ActionState.FAILED);
                }
                yield receipt;
            }
            default -> running(context);
        };
    }

    private ActionReceipt tickMoving(ActionContext context) {
        Optional<NavigationHandle> found = context.attachment("navHandle", NavigationHandle.class);
        Optional<NavigationRequest> move = context.attachment("navRequest", NavigationRequest.class);
        if (found.isEmpty() || move.isEmpty()) {
            return failed(context, ActionCodes.INT_NO_STANDING, "navigation-handle-missing", ActionStatus.UNKNOWN);
        }
        NavigationHandle handle = found.get();
        try {
            handle.tick();
        } catch (RuntimeException unavailable) {
            return failed(context, ActionCodes.INT_NO_STANDING, "navigation-tick-failed", ActionStatus.UNKNOWN);
        }
        NavigationStatus status = handle.status();
        if (status == NavigationStatus.MOVING || status == NavigationStatus.PLANNED) return running(context);
        if (status == NavigationStatus.YIELDED) {
            abort(context, "navigation-yield");
            return notSent(context, ActionCodes.INT_YIELDED, "navigation-yielded");
        }
        if (status == NavigationStatus.CANCELLED) {
            return cancelled(context, "navigation-cancelled");
        }
        if (status != NavigationStatus.AT_STANDING) {
            String code = handle.currentPath() != null && handle.currentPath().diagnosticCode() != null
                    ? handle.currentPath().diagnosticCode() : ActionCodes.INT_NO_PATH;
            return failed(context, code, "navigation-failed", ActionStatus.REJECTED);
        }
        TargetAimVerifier.Verdict fresh = TargetAimVerifier.verify(context, target(context.request()),
                face(context.request()), context.request().get("expectedBlockId"),
                context.request().get("expectedStateKey"), Long.parseLong(context.request().get("maxReachMm")));
        if (!fresh.ok()) return failed(context, fresh.code(), "arrival-recheck-failed", ActionStatus.REJECTED);
        if (!fresh.spot().feet().equals(fresh.snapshot().player().feet())) {
            return failed(context, ActionCodes.INT_NO_STANDING, "not-at-verified-stand", ActionStatus.REJECTED);
        }
        context.attach("aim", fresh);
        context.state(ActionState.READY);
        return running(context);
    }

    protected ActionReceipt guard(ActionContext context) {
        if (context.cancelRequested()) {
            abort(context, "cancel");
            return cancelled(context, "request-cancelled");
        }
        Optional<PlayerControl> control = context.find(PlayerControl.class);
        if (control.isPresent() && !control.get().canAutoRun()) {
            return yielded(context, "control-not-auto");
        }
        Optional<InputOwnerSource> source = context.find(InputOwnerSource.class);
        if (source.isPresent()) {
            InputRouteView route;
            try {
                route = source.get().current();
            } catch (RuntimeException unavailable) {
                route = null;
            }
            if (route == null || !route.available() || route.owner() != InputOwner.WORLD) {
                return yielded(context, "input-owner-not-world");
            }
        }
        return null;
    }

    public ActionReceipt reconcile(ActionContext context, ActionRequest request) {
        return ActionRecovery.uncertain(context, ActionCodes.UNCONFIRMED, "no-readonly-proof");
    }

    protected TargetAimVerifier.Verdict freshAim(ActionContext context) {
        Optional<TargetAimVerifier.Verdict> current = context.attachment("aim", TargetAimVerifier.Verdict.class);
        if (current.isEmpty()) return TargetAimVerifier.failed(ActionCodes.INT_STALE);
        return current.get();
    }

    protected static BlockPos target(ActionRequest request) {
        return new BlockPos(Integer.parseInt(request.required("x")), Integer.parseInt(request.required("y")),
                Integer.parseInt(request.required("z")));
    }

    protected static com.gtnhrts.rts.api.world.BlockFace face(ActionRequest request) {
        return com.gtnhrts.rts.api.world.BlockFace.valueOf(request.required("face"));
    }

    protected ActionReceipt running(ActionContext context) {
        context.attach("lastReceipt", new ActionReceipt(context.instructionIdText(), context.kind(),
                ActionStatus.NOT_SENT, context.snapshotEvidence(), context.tick(), ""));
        return context.attachment("lastReceipt", ActionReceipt.class).orElseThrow();
    }

    protected ActionReceipt failed(ActionContext context, String code, String reason, ActionStatus status) {
        context.evidence("reason", reason);
        context.state(ActionState.FAILED);
        ActionReceipt receipt = new ActionReceipt(context.instructionIdText(), context.kind(), status,
                context.snapshotEvidence(), context.tick(), code == null ? "" : code);
        context.attach("lastReceipt", receipt);
        ActionDiagnostics.record(context, receipt.code(), reason);
        return receipt;
    }

    protected ActionReceipt yielded(ActionContext context, String reason) {
        abort(context, "yield");
        context.evidence("yielded", reason);
        context.state(ActionState.YIELDED);
        ActionReceipt receipt;
        if (context.effectSent()) {
            receipt = new ActionReceipt(context.instructionIdText(), context.kind(), ActionStatus.UNKNOWN,
                    context.snapshotEvidence(), context.tick(), ActionCodes.INT_YIELDED);
        } else {
            receipt = new ActionReceipt(context.instructionIdText(), context.kind(), ActionStatus.NOT_SENT,
                    context.snapshotEvidence(), context.tick(), ActionCodes.INT_CANCELLED);
        }
        context.attach("lastReceipt", receipt);
        ActionDiagnostics.record(context, receipt.code(), reason);
        return receipt;
    }

    protected ActionReceipt cancelled(ActionContext context, String reason) {
        abort(context, reason);
        context.evidence("cancelled", reason);
        context.state(ActionState.CANCELLED);
        ActionReceipt receipt = new ActionReceipt(context.instructionIdText(), context.kind(), ActionStatus.NOT_SENT,
                context.snapshotEvidence(), context.tick(), ActionCodes.INT_CANCELLED);
        context.attach("lastReceipt", receipt);
        ActionDiagnostics.record(context, receipt.code(), reason);
        return receipt;
    }

    protected ActionReceipt notSent(ActionContext context, String code, String reason) {
        context.evidence("reason", reason);
        ActionReceipt receipt = new ActionReceipt(context.instructionIdText(), context.kind(), ActionStatus.NOT_SENT,
                context.snapshotEvidence(), context.tick(), code);
        context.attach("lastReceipt", receipt);
        context.state(code.equals(ActionCodes.INT_CANCELLED) ? ActionState.CANCELLED : ActionState.YIELDED);
        return receipt;
    }
}
