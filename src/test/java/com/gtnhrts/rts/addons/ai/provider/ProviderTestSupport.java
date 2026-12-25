package com.gtnhrts.rts.addons.ai.provider;

import com.gtnhrts.rts.core.module.config.SecretStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;

final class ProviderTestSupport {
    private ProviderTestSupport() {}
    static final class Secrets implements SecretStore {
        final Map<String,String> values = new LinkedHashMap<>();
        int reads, writes;
        public boolean isConfigured(String key) { return values.containsKey(key); }
        public String read(String key) { reads++; return values.get(key); }
        public void write(String key, String value) { writes++; values.put(key, value); }
        public void delete(String key) { values.remove(key); }
    }
    interface Sender { ProviderTransport.Response send(ProviderTransport.Request request, CancelToken cancel) throws Exception; }
    static final class Transport implements ProviderTransport {
        final List<Request> requests = new ArrayList<>();
        final Deque<Object> responses = new ArrayDeque<>();
        Sender sender;
        Transport() {}
        Transport(Sender sender) { this.sender = sender; }
        static Transport replies(Object... replies) { Transport t = new Transport(); t.responses.addAll(Arrays.asList(replies)); return t; }
        @Override public Response send(Request request, CancelToken cancel) throws Exception {
            requests.add(request);
            if (sender != null) return sender.send(request, cancel);
            Object next = responses.isEmpty() ? new IllegalStateException("no fake reply") : responses.removeFirst();
            if (next instanceof Exception e) throw e;
            return (Response) next;
        }
    }
    static final class Sleeper implements OpenAiCompatibleClient.Sleeper {
        final List<Long> delays = new ArrayList<>();
        Runnable during;
        public void sleep(long ms, CancelToken cancel) { delays.add(ms); if (during != null) during.run(); }
    }
    static ProviderTransport.Response bytes(int status, byte[] body, Map<String,String> headers) {
        return new ProviderTransport.Response(status, headers, new ByteArrayInputStream(body));
    }
    static ProviderTransport.Response json(int status, String json) { return bytes(status, json.getBytes(StandardCharsets.UTF_8), Map.of("Content-Type", "application/json")); }
    static final class Sink implements StreamSink {
        final List<String> deltas = new ArrayList<>(); final List<ToolCall> calls = new ArrayList<>();
        final List<ProviderState> states = new ArrayList<>(); final List<ProviderError> errors = new ArrayList<>();
        public void onDelta(String token) { deltas.add(token); }
        public void onToolCall(ToolCall call) { calls.add(call); }
        public void onEnd(ProviderState state) { states.add(state); }
        public void onError(ProviderError error) { errors.add(error); }
    }
    static ProviderConfig config(String url) { return new ProviderConfig(true, url, "gpt-test", "rts.ai.apiKey", 1000, 2000, 5000, 2048, 128, null); }
    static ProviderRequest request(boolean stream, boolean readOnly) {
        return new ProviderRequest("req-1", List.of(new ChatMessage("user", "Hello provider")), List.of(), readOnly, stream);
    }
    static String successJson(String content) {
        return "{\"choices\":[{\"message\":{\"content\":\"" + content + "\",\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"ai.read\",\"arguments\":\"{\\\"target\\\":\\\"x\\\"}\"}}]}}]}";
    }
    static String sse(String... payloads) {
        StringBuilder b = new StringBuilder();
        for (String p : payloads) b.append("data: ").append(p).append("\n\n");
        return b.toString();
    }
}
