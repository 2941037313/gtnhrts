package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.ext.ai.*;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.LongSupplier;

/** Minimal real business bridge: P130 machine/approvals/gateway + explicit loopback HTTP routes. Chat remains unwired. */
public final class AiHttpBackend implements AiHttpServer.Backend {
    public interface ChatDelegate { AiHttpServer.Response chat(String bodyJson, String httpRequestId); }
    private static final Set<String> APPROVAL_FIELDS = Set.of("decision", "target", "quantity", "scope", "planHash", "argsHash");
    private final ToolRegistry registry; private final ToolRequestMachine machine; private final ApprovalService approvals;
    private final ToolGateway gateway; private final CancelService cancel; private final LongSupplier nowMs;
    private final long approvalTtlMs; private final HttpAudit audit; private final ChatDelegate chat;
    /** Module lifecycle hook: new HTTP work only while enabled; pending/approved work is cancelled on stop. */
    @Override public void onServerStarted() { machine.setModuleEnabled(true); }
    @Override public void onServerStopped() { machine.setModuleEnabled(false); }
    public AiHttpBackend(ToolRegistry registry, ToolRequestMachine machine, ApprovalService approvals, ToolGateway gateway,
            LongSupplier nowMs, long approvalTtlMs, HttpAudit audit) {
        this(registry, machine, approvals, gateway, nowMs, approvalTtlMs, audit, null);
    }
    public AiHttpBackend(ToolRegistry registry, ToolRequestMachine machine, ApprovalService approvals, ToolGateway gateway,
            LongSupplier nowMs, long approvalTtlMs, HttpAudit audit, ChatDelegate chat) {
        this.registry = Objects.requireNonNull(registry, "registry"); this.machine = Objects.requireNonNull(machine, "machine");
        this.approvals = Objects.requireNonNull(approvals, "approvals"); this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.cancel = new CancelService(machine); this.nowMs = Objects.requireNonNull(nowMs, "nowMs");
        if (approvalTtlMs <= 0) throw new IllegalArgumentException("approval ttl"); this.approvalTtlMs = approvalTtlMs;
        this.audit = audit;
        this.chat = chat;
    }
    @Override public AiHttpServer.Response handle(String method, RouteTable.Match match, byte[] body, String requestId) {
        long startedNanos = System.nanoTime();
        AuditMeta meta = auditMeta(match, body);
        try {
            ResponseResult result = switch (match.route()) {
                case STATUS -> new ResponseResult(200, "{\"status\":\"ready\",\"tools\":" + registry.all().size() + ",\"requests\":" + machine.states().size() + "}");
                case TOOLS -> toolsJson();
                case REQUEST -> requestJson(match.parameter());
                case CANCEL -> cancel(parse(body));
                case CALL -> callTool(parse(body), requestId);
                case APPROVAL -> approve(match.parameter(), parse(body), requestId);
                case LEGACY_TOOL -> legacyTool(method, match.parameter(), body, requestId);
                case CHAT -> { if (chat == null) throw new HttpApiError(501, HttpApiError.BAD_REQUEST, "rts.ai.http.error.notImplemented");
                    String raw = new String(body, StandardCharsets.UTF_8); AiHttpServer.Response r = chat.chat(raw, requestId);
                    yield new ResponseResult(r.status(), r.json()); }
                default -> throw new HttpApiError(501, HttpApiError.BAD_REQUEST, "rts.ai.http.error.notImplemented");
            };
            audit(requestId, routePath(match), meta, result.code, result.status, startedNanos);
            return new AiHttpServer.Response(result.status, result.json);
        } catch (HttpApiError error) { audit(requestId, routePath(match), meta, error.code(), error.status(), startedNanos); throw error; }
    }
    private ResponseResult toolsJson() {
        StringBuilder b = new StringBuilder("{\"tools\":[");
        boolean first = true;
        for (AiToolSpec spec : registry.all()) {
            if (!first) b.append(','); first = false;
            b.append("{\"name\":\"").append(spec.name()).append("\",\"owner\":\"").append(spec.owner()).append("\",\"risk\":\"")
                    .append(spec.risk()).append("\",\"requiresApproval\":").append(spec.requiresApproval()).append('}');
        }
        return new ResponseResult(200, b.append("]}").toString());
    }
    private ResponseResult requestJson(String requestId) {
        ToolRequestState state = machine.state(requestId).orElseThrow(() -> new HttpApiError(404, HttpApiError.BAD_REQUEST, "rts.ai.http.error.notFound"));
        ToolCallRequest req = machine.requestOf(requestId).orElseThrow();
        return new ResponseResult(200, "{\"requestId\":\"" + requestId + "\",\"tool\":\"" + req.tool() + "\",\"state\":\"" + state + "\"}");
    }
    private ResponseResult callTool(Json root, String httpRequestId) {
        Json.Obj obj = requireObject(root);
        String tool = requiredString(obj, "tool");
        AiToolSpec spec = registry.find(tool).orElse(null);
        if (spec == null) {
            LegacyToolRoutes.Mapping mapping = LegacyToolRoutes.find(tool).orElseThrow(() ->
                    new HttpApiError(404, HttpApiError.TOOL_UNKNOWN, "rts.ai.http.error.toolUnknown"));
            return callLegacy(mapping, obj, httpRequestId);
        }
        return callRegistered(obj, tool, spec, httpRequestId);
    }
    private ResponseResult callRegistered(Json.Obj obj, String tool, AiToolSpec spec, String httpRequestId) {
        String target = requiredString(obj, "target");
        long quantity = quantity(obj); String scope = optionalString(obj, "scope", "global");
        Map<String, String> args = stringMap(obj.fields().get("args")); Map<String, String> plan = obj.fields().containsKey("plan") ? stringMap(obj.fields().get("plan")) : Map.of();
        String requestId = optionalString(obj, "requestId", "req-" + httpRequestId); String callId = optionalString(obj, "toolCallId", "call-" + requestId);
        if (!requestId.matches("[A-Za-z0-9._-]{1,64}") || !callId.matches("[A-Za-z0-9._-]{1,64}")) throw new HttpApiError(400, HttpApiError.ARGS, "rts.ai.http.error.badRequest");
        ToolCallRequest request = new ToolCallRequest(requestId, callId, tool, target, quantity, scope, args, plan, optionalString(obj, "playerId", "local-player"), optionalString(obj, "sessionId", "http-session"));
        return dispatchTool(request, spec);
    }
    private ResponseResult dispatchTool(ToolCallRequest request, AiToolSpec spec) {
        String requestId = request.requestId();
        if (machine.state(requestId).isPresent()) throw new HttpApiError(409, HttpApiError.APPROVAL_USED, "rts.ai.http.error.approvalUsed");
        if (spec.risk() == ToolRisk.MUTATING || spec.risk() == ToolRisk.DESTRUCTIVE) {
            String approvalId = "ap-" + hash(requestId).substring(0, 24);
            long now = nowMs.getAsLong();
            ToolRequestState state = machine.requestWithApproval(request, approvalId, now + approvalTtlMs);
            if (state != ToolRequestState.PENDING) throw new HttpApiError(409, HttpApiError.APPROVAL_USED, "rts.ai.http.error.approvalUsed");
            return new ResponseResult(202, "{\"requestId\":\"" + requestId + "\",\"approvalId\":\"" + approvalId + "\",\"state\":\"PENDING\"}");
        }
        ToolRequestState state = machine.request(request);
        ToolRequestMachine.Transition done = gateway.execute(requestId, null, nowMs.getAsLong());
        if (!done.accepted()) throw new HttpApiError(502, HttpApiError.UNCERTAIN, "rts.ai.http.error.toolUncertain");
        if (done.state() != ToolRequestState.SUCCEEDED) throw new HttpApiError(502, done.state() == ToolRequestState.FAILED ? HttpApiError.UNCERTAIN : HttpApiError.UNCERTAIN, "rts.ai.http.error.toolUncertain");
        return new ResponseResult(200, "{\"requestId\":\"" + requestId + "\",\"state\":\"SUCCEEDED\",\"code\":\"" + safeCode(done.code()) + "\"}");
    }
    private ResponseResult legacyTool(String method, String legacyName, byte[] body, String httpRequestId) {
        LegacyToolRoutes.Mapping mapping = LegacyToolRoutes.find(legacyName).orElseThrow(() ->
                new HttpApiError(404, HttpApiError.TOOL_UNKNOWN, "rts.ai.http.error.toolUnknown"));
        if ("GET".equals(method) && !LegacyToolRoutes.getAllowed(mapping)) throw HttpApiError.route(405);
        Json root = body.length == 0 ? new Json.Obj(Map.of()) : parse(body);
        return callLegacy(mapping, requireObject(root), httpRequestId);
    }
    /** Common 30-tool path: strict legacy schema -> normalized CommandDTO -> registered P130 risk/Gateway route. */
    private ResponseResult callLegacy(LegacyToolRoutes.Mapping mapping, Json.Obj obj, String httpRequestId) {
        LegacyToolRoutes.CommandDto dto;
        try { dto = mapping.dtoJson(obj.fields().get("args")); }
        catch (IllegalArgumentException bad) { throw new HttpApiError(400, HttpApiError.ARGS, "rts.ai.http.error.toolArgsInvalid"); }
        String registeredTool = registry.find("ai." + mapping.legacyName()).map(AiToolSpec::name).orElseGet(() -> switch (mapping.risk()) {
            case READ_ONLY -> "ai.read"; case CONTROL -> "ai.control"; default -> "ai.write";
        });
        AiToolSpec spec = registry.find(registeredTool).orElseThrow(() -> new HttpApiError(404, HttpApiError.TOOL_UNKNOWN, "rts.ai.http.error.toolUnknown"));
        String requestId = optionalString(obj, "requestId", "req-" + httpRequestId); String callId = optionalString(obj, "toolCallId", "call-" + requestId);
        if (!requestId.matches("[A-Za-z0-9._-]{1,64}") || !callId.matches("[A-Za-z0-9._-]{1,64}")) throw new HttpApiError(400, HttpApiError.ARGS, "rts.ai.http.error.badRequest");
        String target = optionalString(obj, "target", mapping.legacyName()); long quantity = quantity(obj);
        Map<String, String> plan = new LinkedHashMap<>(); plan.put("legacyName", mapping.legacyName()); plan.put("command", mapping.targetCommand());
        if (!mapping.taskKind().isEmpty()) plan.put("taskKind", mapping.taskKind());
        ToolCallRequest request = new ToolCallRequest(requestId, callId, spec.name(), target, quantity, optionalString(obj, "scope", "global"),
                dto.args(), plan, optionalString(obj, "playerId", "local-player"), optionalString(obj, "sessionId", "http-session"));
        return dispatchTool(request, spec);
    }
    private ResponseResult approve(String approvalId, Json root, String httpRequestId) {
        ApprovalBinding binding = approvals.binding(approvalId);
        if (binding == null) throw new HttpApiError(409, HttpApiError.APPROVAL_USED, "rts.ai.http.error.approvalUsed");
        Json.Obj obj = requireObject(root);
        if (!obj.fields().keySet().equals(APPROVAL_FIELDS)) throw new HttpApiError(409, HttpApiError.APPROVAL_MISMATCH, "rts.ai.http.error.approvalMismatch");
        final String target = requiredString(obj, "target"); final String scope = requiredString(obj, "scope");
        long quantity; try { quantity = quantity(obj); } catch (HttpApiError bad) { throw new HttpApiError(409, HttpApiError.APPROVAL_MISMATCH, "rts.ai.http.error.approvalMismatch"); }
        final String planHash = requiredString(obj, "planHash"), argsHash = requiredString(obj, "argsHash");
        if (!binding.target().equals(target) || binding.quantity() != quantity || !binding.scope().equals(scope)
                || !binding.planHash().equals(planHash) || !binding.argsHash().equals(argsHash))
            throw new HttpApiError(409, HttpApiError.APPROVAL_MISMATCH, "rts.ai.http.error.approvalMismatch");
        String decisionText = requiredString(obj, "decision"); final ApprovalDecision decision;
        try { decision = ApprovalDecision.valueOf(decisionText); } catch (IllegalArgumentException bad) { throw new HttpApiError(409, HttpApiError.APPROVAL_MISMATCH, "rts.ai.http.error.approvalMismatch"); }
        long now = nowMs.getAsLong(); String requestId = binding.requestId();
        ToolRequestMachine.Transition decided = machine.decide(requestId, decision, true, now);
        if (!decided.accepted()) {
            if ("APPROVAL_DENIED".equals(decided.code())) throw new HttpApiError(403, HttpApiError.APPROVAL_DENIED, "rts.ai.http.error.approvalDenied");
            throw new HttpApiError(409, HttpApiError.APPROVAL_USED, "rts.ai.http.error.approvalUsed");
        }
        if (decision == ApprovalDecision.DENIED) throw new HttpApiError(403, HttpApiError.APPROVAL_DENIED, "rts.ai.http.error.approvalDenied");
        ToolRequestMachine.Transition executed = gateway.execute(requestId, approvalId, now);
        if (!executed.accepted()) {
            String code = executed.code() == null ? "" : executed.code();
            if (code.equals("APPROVAL_MISMATCH")) throw new HttpApiError(409, HttpApiError.APPROVAL_MISMATCH, "rts.ai.http.error.approvalMismatch");
            throw new HttpApiError(409, HttpApiError.APPROVAL_USED, "rts.ai.http.error.approvalUsed");
        }
        ToolRequestState state = machine.state(requestId).orElse(executed.state());
        if (state == ToolRequestState.SUCCEEDED) return new ResponseResult(200, "{\"requestId\":\"" + requestId + "\",\"approvalId\":\"" + approvalId + "\",\"state\":\"SUCCEEDED\"}");
        if (state == ToolRequestState.FAILED || state == ToolRequestState.UNCERTAIN) return new ResponseResult(200, "{\"requestId\":\"" + requestId + "\",\"approvalId\":\"" + approvalId + "\",\"state\":\"" + state + "\"}");
        throw new HttpApiError(502, HttpApiError.UNCERTAIN, "rts.ai.http.error.toolUncertain");
    }
    private ResponseResult cancel(Json root) {
        String requestId = requiredString(requireObject(root), "requestId");
        CancelReceipt receipt = cancel.cancel(requestId).orElseThrow(() -> new HttpApiError(404, HttpApiError.BAD_REQUEST, "rts.ai.http.error.notFound"));
        return new ResponseResult(200, "{\"requestId\":\"" + requestId + "\",\"state\":\"" + receipt.state() + "\",\"cancelRequested\":" + receipt.cancelRequested() + ",\"code\":\"" + safeCode(receipt.code()) + "\"}");
    }
    private record AuditMeta(String tool, ToolRisk risk, String argsHash) {}
    private static String routePath(RouteTable.Match match) {
        return switch (match.route()) {
            case HEALTH -> "/api/v1/health"; case STATUS -> "/api/v1/status"; case TOOLS -> "/api/v1/tools"; case REQUEST -> "/api/v1/requests/" + match.parameter();
            case CHAT -> "/api/v1/chat"; case CALL -> "/api/v1/tools/call"; case APPROVAL -> "/api/v1/approvals/" + match.parameter();
            case CANCEL -> "/api/v1/cancel"; case LEGACY_TOOL -> "/tool/" + match.parameter();
        };
    }
    private AuditMeta auditMeta(RouteTable.Match match, byte[] body) {
        String tool = null; ToolRisk risk = ToolRisk.CONTROL;
        try {
            switch (match.route()) {
                case CALL -> { Json.Obj obj = requireObject(parse(body)); String requested = requiredString(obj, "tool"); tool = requested;
                    AiToolSpec spec = registry.find(requested).orElse(null); if (spec != null) risk = spec.risk();
                    else { LegacyToolRoutes.Mapping mapping = LegacyToolRoutes.find(requested).orElse(null); if (mapping != null) risk = mapping.risk(); } }
                case LEGACY_TOOL -> { LegacyToolRoutes.Mapping mapping = LegacyToolRoutes.find(match.parameter()).orElse(null); tool = match.parameter(); if (mapping != null) risk = mapping.risk(); }
                case REQUEST -> { ToolCallRequest req = machine.requestOf(match.parameter()).orElse(null); if (req != null) { tool = req.tool(); AiToolSpec spec = registry.find(tool).orElse(null); if (spec != null) risk = spec.risk(); } }
                case APPROVAL -> { ApprovalBinding binding = approvals.binding(match.parameter()); if (binding != null) { tool = binding.tool(); AiToolSpec spec = registry.find(tool).orElse(null); if (spec != null) risk = spec.risk(); } }
                case CANCEL -> { Json.Obj obj = requireObject(parse(body)); String id = requiredString(obj, "requestId"); ToolCallRequest req = machine.requestOf(id).orElse(null); if (req != null) { tool = req.tool(); AiToolSpec spec = registry.find(tool).orElse(null); if (spec != null) risk = spec.risk(); } }
                default -> { }
            }
        } catch (RuntimeException ignored) { }
        if (tool != null && !tool.matches("[a-z][A-Za-z0-9_.-]{1,63}")) tool = null;
        String argsHash = body != null && body.length > 0 ? hash(new String(body, StandardCharsets.UTF_8)) : null;
        return new AuditMeta(tool, risk, argsHash);
    }
    private void audit(String requestId, String route, AuditMeta meta, String code, int status, long startedNanos) {
        if (audit == null) return;
        long durationMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
        try { audit.record(new HttpAudit.Entry(requestId, route, meta.tool(), meta.risk(), status, code, durationMs, meta.argsHash())); } catch (RuntimeException ignored) {}
    }
    private static Json parse(byte[] body) { try { return BodyReader.parseJson(body); } catch (IllegalArgumentException bad) { throw HttpApiError.badRequest(); } }
    private static Json.Obj requireObject(Json json) { if (json instanceof Json.Obj o) return o; throw HttpApiError.badRequest(); }
    private static String requiredString(Json.Obj obj, String key) { Json v = obj.fields().get(key); if (v instanceof Json.Str s && !s.value().isBlank() && s.value().length() <= 1024) return s.value(); throw HttpApiError.badRequest(); }
    private static String optionalString(Json.Obj obj, String key, String fallback) { Json v = obj.fields().get(key); if (v == null) return fallback; if (v instanceof Json.Str s && !s.value().isBlank() && s.value().length() <= 1024) return s.value(); throw HttpApiError.badRequest(); }
    private static long quantity(Json.Obj obj) { Json v = obj.fields().get("quantity"); if (v == null) return 1L; if (!(v instanceof Json.Num n)) throw HttpApiError.badRequest(); try { long q = n.value().longValueExact(); if (q < 1 || q > 1_000_000_000L) throw HttpApiError.badRequest(); return q; } catch (ArithmeticException bad) { throw HttpApiError.badRequest(); } }
    private static Map<String, String> stringMap(Json value) {
        if (value == null || value instanceof Json.Nil) return Map.of(); if (!(value instanceof Json.Obj o) || o.fields().size() > 32) throw new HttpApiError(400, HttpApiError.ARGS, "rts.ai.http.error.badRequest");
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Json> e : o.fields().entrySet()) { if (!e.getKey().matches("[a-z][A-Za-z0-9_.-]{0,47}") || !(e.getValue() instanceof Json.Str s) || s.value().length() > 1024) throw new HttpApiError(400, HttpApiError.ARGS, "rts.ai.http.error.badRequest"); out.put(e.getKey(), s.value()); }
        return out;
    }
    private static String safeCode(String code) { return code != null && code.matches("[A-Za-z0-9._-]{1,64}") ? code : ""; }
    private static String hash(String value) { try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception impossible) { throw new IllegalStateException(); } }
    private record ResponseResult(int status, String json, String code) { ResponseResult(int status, String json) { this(status, json, status == 200 || status == 202 ? "RTS-AI-002" : HttpApiError.BAD_REQUEST); } }
}
