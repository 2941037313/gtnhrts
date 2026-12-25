package com.gtnhrts.rts.addons.ai.provider;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.io.*;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

/** OpenAI-compatible /chat/completions client with bounded retries, sanitized errors and injectable boundaries. */
public final class OpenAiCompatibleClient implements ProviderClient {
    @FunctionalInterface public interface Sleeper { void sleep(long millis, CancelToken cancel) throws InterruptedException; }
    private static final int MAX_RETRIES = 2;
    private static final long MAX_RETRY_AFTER_MS = 10_000L;
    private final ProviderConfig config; private final SecretStore secrets; private final ProviderTransport transport;
    private final Sleeper sleeper; private final Clock clock;
    public OpenAiCompatibleClient(ProviderConfig config, SecretStore secrets, ProviderTransport transport) {
        this(config, secrets, transport, OpenAiCompatibleClient::park, Clock.systemUTC());
    }
    public OpenAiCompatibleClient(ProviderConfig config, SecretStore secrets, ProviderTransport transport, Sleeper sleeper, Clock clock) {
        this.config = Objects.requireNonNull(config, "config"); this.secrets = Objects.requireNonNull(secrets, "secrets");
        this.transport = Objects.requireNonNull(transport, "transport"); this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.clock = Objects.requireNonNull(clock, "clock");
    }
    private static void park(long millis, CancelToken cancel) throws InterruptedException {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (!cancel.isCancelled()) { long left = end - System.nanoTime(); if (left <= 0) return; LockSupport.parkNanos(Math.min(left, 50_000_000L)); if (Thread.interrupted()) throw new InterruptedException(); }
    }
    @Override
    public ProviderResult chat(ProviderRequest request, CancelToken cancel, StreamSink sink) {
        Objects.requireNonNull(request, "request"); CancelToken token = cancel == null ? new CancelToken() : cancel;
        StreamSink out = sink == null ? StreamSink.none() : sink;
        if (token.isCancelled()) return deliver(new ProviderResult(ProviderState.CANCELLED, "", List.of(), ProviderError.of(ProviderError.CANCELLED, "rts.ai.provider.error.cancelled")), out, false);
        if (!config.enabled() || config.url().isBlank()) return deliver(new ProviderResult(ProviderState.NOT_CONFIGURED, "", List.of(), ProviderError.of(ProviderError.NOT_CONFIGURED, "rts.ai.provider.error.notConfigured")), out, false);
        final String endpoint;
        try { ProviderConfig.validateUrl(config.url()); endpoint = endpoint(config.url()); }
        catch (RuntimeException invalid) { return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.INVALID_CONFIG, "rts.ai.provider.error.invalidConfig")), out, false); }
        String key;
        try { key = secrets.read(config.apiKeyRef()); } catch (IOException | RuntimeException failure) { key = null; }
        if (key == null || key.isBlank()) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.MISSING_KEY, "rts.ai.provider.error.missingKey")), out, false);
        final String body = requestBody(request, config);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json"); headers.put("Accept", request.stream() ? "text/event-stream" : "application/json");
        headers.put("Authorization", "Bearer " + key);
        long deadline = clock.millis() + config.totalTimeoutMs();
        ProviderError last = ProviderError.of(ProviderError.TRANSPORT, "rts.ai.provider.error.transport");
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            if (token.isCancelled()) return cancelled(out, "");
            try (ProviderTransport.Response response = transport.send(new ProviderTransport.Request("POST", URI.create(endpoint), headers, body,
                    config.connectTimeoutMs(), config.readTimeoutMs(), config.totalTimeoutMs()), token)) {
                int status = response.status();
                if (status >= 200 && status < 300) {
                    if (request.stream()) return readStream(response, token, out, deadline);
                    return readWhole(response, token, out, deadline);
                }
                if (status >= 300 && status < 400) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.REDIRECT, "rts.ai.provider.error.redirect")), out, false);
                ProviderError mapped = status == 401 || status == 403 ? ProviderError.of(ProviderError.AUTH, "rts.ai.provider.error.auth")
                        : status == 429 ? ProviderError.retryable(ProviderError.RATE_LIMIT, "rts.ai.provider.error.rateLimit")
                        : status >= 500 ? ProviderError.retryable(ProviderError.SERVER, "rts.ai.provider.error.server")
                        : ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.requestRejected");
                last = mapped;
                if (!mapped.retryable() || !request.readOnly() || attempt == MAX_RETRIES) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), mapped), out, false);
                long wait = status == 429 ? retryAfter(response.header("Retry-After"), attempt) : backoff(attempt);
                if (!pause(wait, token)) return cancelled(out, "");
            } catch (HttpTimeoutException timeout) {
                last = ProviderError.retryable(ProviderError.TIMEOUT, "rts.ai.provider.error.timeout");
                if (!request.readOnly() || attempt == MAX_RETRIES) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), last), out, false);
                if (!pause(backoff(attempt), token)) return cancelled(out, "");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.TRANSPORT, "rts.ai.provider.error.transport")), out, false);
            } catch (Exception failure) {
                if (token.isCancelled()) return cancelled(out, "");
                last = ProviderError.retryable(ProviderError.TRANSPORT, "rts.ai.provider.error.transport");
                if (!request.readOnly() || attempt == MAX_RETRIES) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), last), out, false);
                if (!pause(backoff(attempt), token)) return cancelled(out, "");
            }
        }
        return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), last), out, false);
    }
    private ProviderResult readStream(ProviderTransport.Response response, CancelToken token, StreamSink out, long deadline) {
        StreamAssembler assembler = new StreamAssembler(config.maxResponseBytes(), out, token);
        try (InputStream in = response.body()) {
            byte[] buffer = new byte[4096];
            while (!token.isCancelled()) {
                if (clock.millis() > deadline) { assembler.finish(); return assembler.result(); }
                int read = in.read(buffer);
                if (read < 0) break;
                if (read > 0) assembler.accept(buffer, 0, read);
                if (!assembler.result().state().equals(ProviderState.UNCERTAIN)) break;
            }
        } catch (IOException failure) { if (token.isCancelled()) token.cancel(); }
        return assembler.finish();
    }
    private ProviderResult readWhole(ProviderTransport.Response response, CancelToken token, StreamSink out, long deadline) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = response.body()) {
            byte[] buffer = new byte[8192];
            while (true) {
                if (token.isCancelled()) return cancelled(out, "");
                if (clock.millis() > deadline) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.retryable(ProviderError.TIMEOUT, "rts.ai.provider.error.timeout")), out, false);
                int read = in.read(buffer); if (read < 0) break;
                if (bytes.size() + read > config.maxResponseBytes()) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.TOO_LARGE, "rts.ai.provider.error.tooLarge")), out, false);
                bytes.write(buffer, 0, read);
            }
        } catch (IOException failure) {
            if (token.isCancelled()) return cancelled(out, "");
            return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.TRANSPORT, "rts.ai.provider.error.transport")), out, false);
        }
        return parseWhole(new String(bytes.toByteArray(), StandardCharsets.UTF_8), out);
    }
    static ProviderResult parseWhole(String json, StreamSink sink) {
        try {
            Json.Obj root = (Json.Obj) CanonicalJson.parse(json);
            Json.Arr choices = (Json.Arr) root.fields().get("choices");
            Json.Obj choice = (Json.Obj) choices.items().get(0);
            Json.Obj message = (Json.Obj) choice.fields().get("message");
            String content = message.fields().get("content") instanceof Json.Str s ? s.value() : "";
            if (content.length() > 8 * 1024 * 1024) return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.TOO_LARGE, "rts.ai.provider.error.tooLarge")), sink, false);
            List<ToolCall> calls = new ArrayList<>(); boolean incomplete = false;
            Json tools = message.fields().get("tool_calls");
            if (tools instanceof Json.Arr arr) {
                if (arr.items().size() > 64) incomplete = true;
                else for (Json item : arr.items()) {
                    try {
                        Json.Obj tc = (Json.Obj) item; Json.Obj fn = (Json.Obj) tc.fields().get("function");
                        calls.add(new ToolCall(((Json.Str) tc.fields().get("id")).value(), ((Json.Str) fn.fields().get("name")).value(), ((Json.Str) fn.fields().get("arguments")).value()));
                    } catch (RuntimeException bad) { incomplete = true; }
                }
            } else if (tools != null && !(tools instanceof Json.Nil)) incomplete = true;
            if (incomplete) return deliver(new ProviderResult(ProviderState.PARTIAL, content, List.of(), ProviderError.of(ProviderError.TOOL_INCOMPLETE, "rts.ai.provider.error.toolIncomplete")), sink, false);
            return deliver(new ProviderResult(ProviderState.COMPLETED, content, calls, null), sink, false);
        } catch (RuntimeException bad) { return deliver(new ProviderResult(ProviderState.FAILED, "", List.of(), ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.badResponse")), sink, false); }
    }
    private ProviderResult cancelled(StreamSink out, String partial) { return deliver(new ProviderResult(ProviderState.CANCELLED, partial, List.of(), ProviderError.of(ProviderError.CANCELLED, "rts.ai.provider.error.cancelled")), out, false); }
    private static ProviderResult deliver(ProviderResult result, StreamSink sink, boolean endOnly) {
        if (!endOnly && !result.content().isEmpty()) { try { sink.onDelta(result.content()); } catch (RuntimeException ignored) {} }
        if (result.state() == ProviderState.COMPLETED) for (ToolCall call : result.toolCalls()) { try { sink.onToolCall(call); } catch (RuntimeException ignored) {} }
        if (result.error() != null) { try { sink.onError(result.error()); } catch (RuntimeException ignored) {} }
        try { sink.onEnd(result.state()); } catch (RuntimeException ignored) {}
        return result;
    }
    private boolean pause(long ms, CancelToken token) { if (token.isCancelled()) return false; try { sleeper.sleep(ms, token); return !token.isCancelled(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; } }
    private static long backoff(int attempt) { return Math.min(250L, 100L * (1L << attempt)); }
    private static long retryAfter(String header, int attempt) {
        if (header != null) try { long seconds = Long.parseLong(header.trim()); if (seconds >= 0) return Math.min(MAX_RETRY_AFTER_MS, seconds * 1000L); } catch (NumberFormatException ignored) {}
        return backoff(attempt);
    }
    static String endpoint(String base) { String u = base.trim(); while (u.endsWith("/")) u = u.substring(0, u.length() - 1); return u.endsWith("/chat/completions") ? u : u + "/chat/completions"; }
    static String requestBody(ProviderRequest request, ProviderConfig config) {
        Map<String, Json> root = new LinkedHashMap<>();
        root.put("model", new Json.Str(config.model())); root.put("stream", new Json.Bool(request.stream())); root.put("max_tokens", new Json.Num(java.math.BigDecimal.valueOf(config.maxTokens())));
        if (config.temperature() != null) root.put("temperature", new Json.Num(java.math.BigDecimal.valueOf(config.temperature())));
        List<Json> messages = new ArrayList<>();
        for (ChatMessage m : request.messages()) { Map<String, Json> f = new LinkedHashMap<>(); f.put("role", new Json.Str(m.role())); f.put("content", new Json.Str(m.content())); messages.add(new Json.Obj(f)); }
        root.put("messages", new Json.Arr(messages));
        if (!request.tools().isEmpty()) {
            List<Json> tools = new ArrayList<>();
            for (ProviderTool t : request.tools()) { Map<String, Json> fn = new LinkedHashMap<>(); fn.put("name", new Json.Str(t.name())); fn.put("description", new Json.Str(t.description())); fn.put("parameters", CanonicalJson.parse(t.parametersJson()));
                Map<String, Json> wrapper = new LinkedHashMap<>(); wrapper.put("type", new Json.Str("function")); wrapper.put("function", new Json.Obj(fn)); tools.add(new Json.Obj(wrapper)); }
            root.put("tools", new Json.Arr(tools));
        }
        return CanonicalJson.stringify(new Json.Obj(root));
    }
}
