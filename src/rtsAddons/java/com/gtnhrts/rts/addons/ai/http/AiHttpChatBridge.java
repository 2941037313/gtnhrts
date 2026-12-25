package com.gtnhrts.rts.addons.ai.http;

import com.gtnhrts.rts.addons.ai.core.*;
import com.gtnhrts.rts.addons.ai.provider.*;
import com.gtnhrts.rts.api.data.Json;
import java.util.*;

/** Synchronous HTTP chat bridge to a real P131 ProviderClient, with P130 bounded conversation state. Never executes tools. */
public final class AiHttpChatBridge implements AiHttpBackend.ChatDelegate {
    private final ProviderClient client; private final int maxToolRounds; private final int maxResponseBytes;
    public AiHttpChatBridge(ProviderClient client, int maxToolRounds, int maxResponseBytes) {
        this.client = Objects.requireNonNull(client, "client");
        if (maxToolRounds < 1 || maxToolRounds > 16) throw new IllegalArgumentException("invalid maxToolRounds");
        if (maxResponseBytes < 256) throw new IllegalArgumentException("invalid maxResponseBytes");
        this.maxToolRounds = maxToolRounds; this.maxResponseBytes = maxResponseBytes;
    }
    @Override public AiHttpServer.Response chat(String body, String httpRequestId) {
        Json.Obj obj = requireObject(parse(body));
        String message = requiredString(obj, "message"); if (message.length() > BodyReader.MAX_CHAT_CHARS) throw HttpApiError.tooLarge();
        boolean stream = obj.fields().get("stream") instanceof Json.Bool b && b.value();
        List<ProviderTool> tools = tools(obj.fields().get("tools"));
        ConversationController conv = new ConversationController(maxToolRounds);
        if (!conv.beginProvider() || !conv.startStreaming()) throw HttpApiError.badRequest();
        ProviderRequest request = new ProviderRequest("chat-" + httpRequestId, List.of(new ChatMessage("user", message)), tools, true, stream);
        List<ToolCall> calls = new ArrayList<>();
        StreamSink sink = new StreamSink() {
            public void onDelta(String token) { conv.appendPartial(token); }
            public void onToolCall(ToolCall call) { calls.add(call); }
            public void onEnd(ProviderState state) {} public void onError(ProviderError error) {}
        };
        ProviderResult result;
        try { result = client.chat(request, new CancelToken(), sink); }
        catch (RuntimeException failure) { conv.providerInterrupted(); throw providerError(new ProviderError(ProviderError.TRANSPORT, "rts.ai.provider.error.transport", true)); }
        if (result == null) { conv.providerInterrupted(); throw providerError(ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.badResponse")); }
        switch (result.state()) {
            case COMPLETED -> {
                if (!stream && result.content().length() > 0) conv.appendPartial(result.content());
                if (conv.partialText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxResponseBytes) throw HttpApiError.tooLarge();
                conv.providerCompleted();
                List<ToolCall> candidates = result.toolCalls().isEmpty() ? calls : result.toolCalls();
                if (!candidates.isEmpty()) conv.beginToolRound(false); // candidate listing only: never execute/approve here
                return new AiHttpServer.Response(200, response("COMPLETED", stream ? conv.partialText() : result.content(), candidates, conv.rounds()));
            }
            case PARTIAL -> { conv.providerInterrupted(); return new AiHttpServer.Response(200, response("PARTIAL", conv.partialText(), List.of(), 0)); }
            case CANCELLED -> { conv.cancel(); return new AiHttpServer.Response(200, response("CANCELLED", conv.partialText(), List.of(), 0)); }
            default -> { conv.providerInterrupted(); ProviderError err = result.error() == null ? ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.badResponse") : result.error(); throw providerError(err); }
        }
    }
    private static HttpApiError providerError(ProviderError error) {
        String code = error.code();
        if (code.equals(ProviderError.NOT_CONFIGURED) || code.equals(ProviderError.MISSING_KEY) || code.equals(ProviderError.INVALID_CONFIG)) return new HttpApiError(503, "RTS-AI-002", "rts.ai.http.error.providerNotConfigured");
        if (code.equals(ProviderError.AUTH)) return new HttpApiError(502, "RTS-AI-003", "rts.ai.http.error.providerAuth");
        if (code.equals(ProviderError.TIMEOUT)) return new HttpApiError(504, "RTS-AI-004", "rts.ai.http.error.providerTimeout");
        return new HttpApiError(502, "RTS-AI-005", "rts.ai.http.error.providerFailed");
    }
    private static String response(String state, String content, List<ToolCall> calls, int rounds) {
        StringBuilder b = new StringBuilder("{\"state\":\"").append(state).append("\",\"content\":\"").append(esc(content)).append("\",\"toolCalls\":[");
        for (int i = 0; i < calls.size(); i++) { ToolCall c = calls.get(i); if (i > 0) b.append(','); b.append("{\"id\":\"").append(esc(c.id())).append("\",\"name\":\"").append(esc(c.name())).append("\",\"status\":\"CANDIDATE\"}"); }
        return b.append("],\"toolRounds\":").append(rounds).append('}').toString();
    }
    private static List<ProviderTool> tools(Json value) {
        if (value == null || value instanceof Json.Nil) return List.of();
        if (!(value instanceof Json.Arr arr) || arr.items().size() > 32) throw HttpApiError.badRequest();
        List<ProviderTool> out = new ArrayList<>();
        for (Json item : arr.items()) { if (!(item instanceof Json.Str s) || !s.value().matches("[A-Za-z0-9_.-]{1,64}")) throw HttpApiError.badRequest(); out.add(new ProviderTool(s.value(), "AI HTTP candidate schema", "{\"type\":\"object\"}")); }
        return out;
    }
    private static Json parse(String body) { try { return BodyReader.parseJson(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)); } catch (RuntimeException bad) { throw HttpApiError.badRequest(); } }
    private static Json.Obj requireObject(Json json) { if (json instanceof Json.Obj o) return o; throw HttpApiError.badRequest(); }
    private static String requiredString(Json.Obj obj, String key) { Json v = obj.fields().get(key); if (v instanceof Json.Str s && !s.value().isBlank()) return s.value(); throw HttpApiError.badRequest(); }
    private static String esc(String s) { StringBuilder b = new StringBuilder(); for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); switch (c) { case '"' -> b.append("\\\""); case '\\' -> b.append("\\\\"); case '\n' -> b.append("\\n"); case '\r' -> b.append("\\r"); case '\t' -> b.append("\\t"); default -> { if (c < 0x20) b.append(String.format("\\u%04x", (int)c)); else b.append(c); } } } return b.toString(); }
}
