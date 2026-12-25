package com.gtnhrts.rts.addons.ai.provider;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.*;
import java.util.*;

/** Bounded SSE/OpenAI delta assembler. Only fully terminated, valid JSON tool arguments reach the sink. */
public final class StreamAssembler {
    private static final class Draft { String id = ""; String name = ""; final StringBuilder args = new StringBuilder(); }
    private final StreamSink sink; private final CancelToken cancel; private final int maxBytes;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final StringBuilder content = new StringBuilder();
    private final Map<Integer, Draft> drafts = new TreeMap<>();
    private int totalBytes; private boolean finishSeen, emittedEnd; private String finishReason = "";
    private ProviderState state; private ProviderError error;

    public StreamAssembler(int maxBytes, StreamSink sink, CancelToken cancel) {
        if (maxBytes < 256) throw new IllegalArgumentException("maxBytes too small");
        this.maxBytes = maxBytes; this.sink = sink == null ? StreamSink.none() : sink;
        this.cancel = cancel == null ? new CancelToken() : cancel;
    }
    public boolean accept(byte[] chunk) { return accept(chunk, 0, chunk == null ? 0 : chunk.length); }
    public boolean accept(byte[] chunk, int off, int len) {
        if (state != null || cancel.isCancelled()) { if (cancel.isCancelled() && state == null) terminateCancelled(); return false; }
        if (totalBytes + len > maxBytes) { fail(ProviderError.of(ProviderError.TOO_LARGE, "rts.ai.provider.error.tooLarge"), ProviderState.PARTIAL); return false; }
        totalBytes += len;
        for (int i = off; i < off + len; i++) {
            byte b = chunk[i];
            if (b == '\n') { if (!processLine()) return false; line.reset(); }
            else if (line.size() < maxBytes) line.write(b);
        }
        return state == null;
    }
    private boolean processLine() {
        byte[] raw = line.toByteArray(); int n = raw.length; if (n > 0 && raw[n - 1] == '\r') n--;
        final String text;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            CharBuffer decoded = decoder.decode(ByteBuffer.wrap(raw, 0, n)); text = decoded.toString();
        } catch (CharacterCodingException bad) { fail(ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.badResponse"), content.length() > 0 ? ProviderState.PARTIAL : ProviderState.FAILED); return false; }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.startsWith(":")) return state == null;
        if (!trimmed.startsWith("data:")) return state == null;
        String payload = trimmed.substring(5).trim();
        if (payload.equals("[DONE]")) { terminate(false); return false; }
        try {
            Json root = CanonicalJson.parse(payload);
            if (!(root instanceof Json.Obj obj)) throw new IllegalArgumentException();
            if (obj.fields().containsKey("error")) { fail(ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.upstream"), content.length() > 0 ? ProviderState.PARTIAL : ProviderState.FAILED); return false; }
            Json choicesValue = obj.fields().get("choices");
            if (!(choicesValue instanceof Json.Arr choices) || choices.items().isEmpty()) return state == null;
            if (!(choices.items().get(0) instanceof Json.Obj choice)) throw new IllegalArgumentException();
            if (choice.fields().get("finish_reason") instanceof Json.Str reason) { finishSeen = true; finishReason = reason.value(); }
            Json deltaValue = choice.fields().get("delta");
            if (!(deltaValue instanceof Json.Obj delta)) return state == null;
            Json token = delta.fields().get("content");
            if (token instanceof Json.Str s && !s.value().isEmpty()) {
                if (content.length() + s.value().length() > maxBytes) { fail(ProviderError.of(ProviderError.TOO_LARGE, "rts.ai.provider.error.tooLarge"), ProviderState.PARTIAL); return false; }
                content.append(s.value()); try { sink.onDelta(s.value()); } catch (RuntimeException ignored) {}
            }
            Json toolCalls = delta.fields().get("tool_calls");
            if (toolCalls instanceof Json.Arr arr) {
                if (arr.items().size() > 64) throw new IllegalArgumentException();
                for (Json item : arr.items()) {
                    if (!(item instanceof Json.Obj tc)) continue;
                    int index = tc.fields().get("index") instanceof Json.Num number ? number.value().intValueExact() : drafts.size();
                    if (index < 0 || index >= 64) throw new IllegalArgumentException();
                    Draft d = drafts.computeIfAbsent(index, ignored -> new Draft());
                    if (tc.fields().get("id") instanceof Json.Str id) d.id = id.value();
                    if (tc.fields().get("function") instanceof Json.Obj fn) {
                        if (fn.fields().get("name") instanceof Json.Str name) d.name = name.value();
                        if (fn.fields().get("arguments") instanceof Json.Str args) {
                            if (d.args.length() + args.value().length() > 16_384) throw new IllegalArgumentException();
                            d.args.append(args.value());
                        }
                    }
                }
            }
            return state == null;
        } catch (RuntimeException invalid) { fail(ProviderError.of(ProviderError.BAD_RESPONSE, "rts.ai.provider.error.badResponse"), content.length() > 0 ? ProviderState.PARTIAL : ProviderState.FAILED); return false; }
    }
    public ProviderResult finish() { if (state == null) { if (cancel.isCancelled()) terminateCancelled(); else terminate(true); } return result(); }
    private void terminate(boolean eof) {
        if (state != null) return;
        if (cancel.isCancelled()) { terminateCancelled(); return; }
        boolean incomplete = false; List<ToolCall> complete = new ArrayList<>();
        for (Draft d : drafts.values()) {
            try { complete.add(new ToolCall(d.id, d.name, d.args.toString())); }
            catch (RuntimeException bad) { incomplete = true; }
        }
        if (!finishSeen) {
            error = ProviderError.of(ProviderError.STREAM_TRUNCATED, "rts.ai.provider.error.streamTruncated"); state = ProviderState.PARTIAL; endAndError(); return;
        }
        if (finishReason.equals("length") || finishReason.equals("content_filter")) {
            error = ProviderError.of(ProviderError.STREAM_TRUNCATED, "rts.ai.provider.error.streamTruncated"); state = ProviderState.PARTIAL; endAndError(); return;
        }
        if (incomplete) { error = ProviderError.of(ProviderError.TOOL_INCOMPLETE, "rts.ai.provider.error.toolIncomplete"); state = ProviderState.PARTIAL; endAndError(); return; }
        state = ProviderState.COMPLETED;
        for (ToolCall call : complete) { try { sink.onToolCall(call); } catch (RuntimeException ignored) {} }
        emittedEnd = true; try { sink.onEnd(state); } catch (RuntimeException ignored) {}
    }
    private void terminateCancelled() { if (state != null) return; error = ProviderError.of(ProviderError.CANCELLED, "rts.ai.provider.error.cancelled"); state = ProviderState.CANCELLED; endAndError(); }
    private void fail(ProviderError err, ProviderState partialOrFailed) { if (state != null) return; error = err; state = partialOrFailed; endAndError(); }
    private void endAndError() { try { sink.onError(error); } catch (RuntimeException ignored) {} if (!emittedEnd) { emittedEnd = true; try { sink.onEnd(state); } catch (RuntimeException ignored) {} } }
    public ProviderResult result() { return new ProviderResult(state == null ? ProviderState.UNCERTAIN : state, content.toString(), state == ProviderState.COMPLETED ? completedCalls() : List.of(), error); }
    private List<ToolCall> completedCalls() {
        List<ToolCall> calls = new ArrayList<>();
        for (Draft d : drafts.values()) try { calls.add(new ToolCall(d.id, d.name, d.args.toString())); } catch (RuntimeException ignored) {}
        return calls;
    }
}
