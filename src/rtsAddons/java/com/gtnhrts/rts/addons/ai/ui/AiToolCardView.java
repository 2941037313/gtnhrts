package com.gtnhrts.rts.addons.ai.ui;

import com.gtnhrts.rts.api.ext.ai.ToolCallRequest;
import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import com.gtnhrts.rts.core.diag.Redactor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Redacted read-only tool card. PENDING/PARTIAL/UNCERTAIN are never presented as SUCCEEDED. */
public record AiToolCardView(String requestId, String tool, ToolRisk risk, ToolRequestState state,
        String targetSummary, String argsHashShort, String planHashShort, String resultSummary, String errorCode) {
    public AiToolCardView {
        Objects.requireNonNull(requestId); Objects.requireNonNull(tool); Objects.requireNonNull(risk); Objects.requireNonNull(state);
        targetSummary = targetSummary == null ? "" : targetSummary; resultSummary = resultSummary == null ? "" : resultSummary;
        argsHashShort = shortHash(argsHashShort); planHashShort = shortHash(planHashShort);
        errorCode = errorCode != null && errorCode.matches("RTS-AI-[0-9]{3}") ? errorCode : "";
    }
    public boolean terminalSuccess() { return state == ToolRequestState.SUCCEEDED; }
    public boolean mayDisplayApprovalButton() { return false; } // tool cards/model output never self-approve
    private static String shortHash(String value) { if (value == null) return ""; String h = value.matches("[0-9a-fA-F]{64}") ? value.toLowerCase(java.util.Locale.ROOT) : sha(value); return h.substring(0, Math.min(12, h.length())); }
    public static AiToolCardView from(ToolCallRequest request, ToolRisk risk, ToolRequestState state, String safeResultSummary, String errorCode, Redactor redactor) {
        Objects.requireNonNull(request); Objects.requireNonNull(redactor);
        Map<String,String> safeArgs = redactor.redactFields(request.args());
        String argsSummary = new TreeMap<>(safeArgs).toString();
        String target = redactor.redactFields(Map.of("target", request.target())).getOrDefault("target", "***");
        String summary = safeResultSummary == null ? "" : redactor.redactFields(Map.of("summary", safeResultSummary)).getOrDefault("summary", "***");
        return new AiToolCardView(request.requestId(), request.tool(), risk, state, target, sha(argsSummary), sha(new TreeMap<>(request.plan()).toString()), summary, errorCode);
    }
    private static String sha(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception impossible) { throw new IllegalStateException(); } }
    public static String stateLabelKey(ToolRequestState state) { return "rts.ai.ui.tool.state." + Objects.requireNonNull(state).name().toLowerCase(java.util.Locale.ROOT); }
}
