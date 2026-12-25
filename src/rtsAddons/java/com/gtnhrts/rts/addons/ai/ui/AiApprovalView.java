package com.gtnhrts.rts.addons.ai.ui;

import com.gtnhrts.rts.api.ext.ai.ApprovalBinding;
import java.util.Objects;

/** Approval presentation bound to both hashes. Only an explicit human action may enable decide. */
public record AiApprovalView(String approvalId, String requestId, String tool, String target, long quantity, String scope,
        String planHashShort, String argsHashShort, long expiresAt, String state) {
    public AiApprovalView(ApprovalBinding binding, String state) {
        this(binding.approvalId(), binding.requestId(), binding.tool(), binding.target(), binding.quantity(), binding.scope(),
                binding.planHash().substring(0, Math.min(12, binding.planHash().length())), binding.argsHash().substring(0, Math.min(12, binding.argsHash().length())), binding.expiresAtMs(), state);
    }
    public AiApprovalView {
        Objects.requireNonNull(approvalId); Objects.requireNonNull(requestId); Objects.requireNonNull(tool); Objects.requireNonNull(target); Objects.requireNonNull(scope); Objects.requireNonNull(state);
        planHashShort = planHashShort == null ? "" : planHashShort; argsHashShort = argsHashShort == null ? "" : argsHashShort;
    }
    /** Model/tool output, expired or already-used approvals never get an actionable decision button. */
    public boolean canDecide(boolean humanOrigin, long nowMs) { return humanOrigin && "WAITING_APPROVAL".equals(state) && nowMs < expiresAt; }
    public boolean bindingMatches(ApprovalBinding current) { return current != null && approvalId.equals(current.approvalId()) && requestId.equals(current.requestId()) && tool.equals(current.tool()) && target.equals(current.target()) && quantity == current.quantity() && scope.equals(current.scope()) && current.planHash().startsWith(planHashShort) && current.argsHash().startsWith(argsHashShort); }
}
