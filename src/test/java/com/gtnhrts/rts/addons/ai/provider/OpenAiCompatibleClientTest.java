package com.gtnhrts.rts.addons.ai.provider;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.testkit.McTestClock;
import java.io.*;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
final class OpenAiCompatibleClientTest {
    private static OpenAiCompatibleClient client(ProviderConfig cfg, ProviderTestSupport.Secrets secrets, ProviderTestSupport.Transport transport) {
        return new OpenAiCompatibleClient(cfg, secrets, transport, new ProviderTestSupport.Sleeper(), Clock.fixed(java.time.Instant.EPOCH, java.time.ZoneOffset.UTC));
    }
    @Test void unconfiguredMissingKeyAndSuccessfulRequestUseSecretOnlyInHeader() {
        var secrets = new ProviderTestSupport.Secrets(); var transport = new ProviderTestSupport.Transport();
        var sink = new ProviderTestSupport.Sink();
        ProviderResult off = client(ProviderConfig.defaults(), secrets, transport).chat(ProviderTestSupport.request(false, true), new CancelToken(), sink);
        assertEquals(ProviderState.NOT_CONFIGURED, off.state()); assertEquals(ProviderError.NOT_CONFIGURED, off.error().code()); assertEquals(0, secrets.reads); assertTrue(transport.requests.isEmpty());
        ProviderResult missing = client(ProviderTestSupport.config("http://127.0.0.1:18080/v1/"), secrets, transport).chat(ProviderTestSupport.request(false, true), null, new ProviderTestSupport.Sink());
        assertEquals(ProviderState.FAILED, missing.state()); assertEquals(ProviderError.MISSING_KEY, missing.error().code()); assertEquals(1, secrets.reads); assertTrue(transport.requests.isEmpty());
        String key = "sk-private-test-RAW_KEY_131"; secrets.values.put("rts.ai.apiKey", key);
        transport.responses.add(ProviderTestSupport.json(200, ProviderTestSupport.successJson("answer")));
        ProviderResult ok = client(ProviderTestSupport.config("http://127.0.0.1:18080/v1/"), secrets, transport).chat(ProviderTestSupport.request(false, true), new CancelToken(), sink);
        assertEquals(ProviderState.COMPLETED, ok.state()); assertEquals("answer", ok.content()); assertEquals(1, ok.toolCalls().size());
        assertEquals("Bearer " + key, transport.requests.get(0).headers().get("Authorization"));
        assertEquals("http://127.0.0.1:18080/v1/chat/completions", transport.requests.get(0).uri().toString());
        assertTrue(transport.requests.get(0).body().contains("\"model\":\"gpt-test\"")); assertTrue(transport.requests.get(0).body().contains("\"stream\":false"));
        assertFalse(transport.requests.get(0).body().contains(key)); assertEquals(ProviderState.COMPLETED, sink.states.get(sink.states.size() - 1)); assertEquals(1, sink.calls.size());
        for (Object output : Arrays.asList(ok, ok.error(), sink.deltas, sink.calls, sink.states, sink.errors)) {
            String text = String.valueOf(output); assertFalse(text.contains(key)); assertFalse(text.contains("Bearer")); assertFalse(text.contains("Authorization"));
        }
        secrets.values.put("rts.ai.apiKey", "sk-rotated-RAW_KEY_132"); transport.responses.add(ProviderTestSupport.json(200, ProviderTestSupport.successJson("second")));
        ProviderResult rotated = client(ProviderTestSupport.config("http://127.0.0.1:18080/v1/"), secrets, transport).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.COMPLETED, rotated.state()); assertEquals("Bearer sk-rotated-RAW_KEY_132", transport.requests.get(1).headers().get("Authorization")); assertEquals(3, secrets.reads);
        assertFalse(transport.requests.get(1).headers().get("Authorization").contains(key));
    }
    @Test void streamAndNonStreamProduceEquivalentCompleteContentAndToolCalls() {
        var secrets = new ProviderTestSupport.Secrets(); secrets.values.put("rts.ai.apiKey", "fake-key");
        var t1 = ProviderTestSupport.Transport.replies(ProviderTestSupport.json(200, ProviderTestSupport.successJson("answer")));
        var s1 = new ProviderTestSupport.Sink(); ProviderResult non = new OpenAiCompatibleClient(ProviderTestSupport.config("http://localhost:9000/v1"), secrets, t1, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), s1);
        String d1 = "{\"choices\":[{\"delta\":{\"content\":\"ans\"}}]}"; String d2 = "{\"choices\":[{\"delta\":{\"content\":\"wer\"}}]}";
        String delta = "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"ai.read\",\"arguments\":\"{\\\"target\\\":\"}}]}}]}";
        String finish = "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"x\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}";
        String sse = ProviderTestSupport.sse(d1, d2, delta, finish, "[DONE]");
        var t2 = ProviderTestSupport.Transport.replies(ProviderTestSupport.bytes(200, sse.getBytes(StandardCharsets.UTF_8), Map.of("Content-Type", "text/event-stream")));
        var s2 = new ProviderTestSupport.Sink(); ProviderResult stream = new OpenAiCompatibleClient(ProviderTestSupport.config("http://localhost:9000/v1/chat/completions"), secrets, t2, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(true, true), new CancelToken(), s2);
        assertEquals(ProviderState.COMPLETED, non.state()); assertEquals(ProviderState.COMPLETED, stream.state());
        assertEquals(non.content(), stream.content()); assertEquals(non.toolCalls(), stream.toolCalls());
        assertEquals(List.of("ans", "wer"), s2.deltas); assertEquals(1, s2.calls.size()); assertEquals(ProviderState.COMPLETED, s2.states.get(0));
        assertTrue(t2.requests.get(0).body().contains("\"stream\":true")); assertEquals("text/event-stream", t2.requests.get(0).headers().get("Accept"));
        assertEquals("http://localhost:9000/v1/chat/completions", t2.requests.get(0).uri().toString());
    }
    @Test void readOnlyRetriesAreBoundedAndCancelableButWritesNeverRetry() {
        var secrets = new ProviderTestSupport.Secrets(); secrets.values.put("rts.ai.apiKey", "fake-key");
        var sleeper = new ProviderTestSupport.Sleeper();
        var transport = ProviderTestSupport.Transport.replies(ProviderTestSupport.bytes(429, "busy".getBytes(StandardCharsets.UTF_8), Map.of("Retry-After", "1")),
                new IOException("connection reset"), ProviderTestSupport.json(200, ProviderTestSupport.successJson("after-retry")));
        ProviderResult ok = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, transport, sleeper, Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.COMPLETED, ok.state()); assertEquals(3, transport.requests.size()); assertEquals(List.of(1000L, 200L), sleeper.delays);
        var writeTransport = ProviderTestSupport.Transport.replies(ProviderTestSupport.json(429, "{}")); var writeSleeper = new ProviderTestSupport.Sleeper();
        ProviderResult write = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, writeTransport, writeSleeper, Clock.systemUTC()).chat(ProviderTestSupport.request(false, false), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.FAILED, write.state()); assertEquals(ProviderError.RATE_LIMIT, write.error().code()); assertTrue(write.error().retryable()); assertEquals(1, writeTransport.requests.size()); assertTrue(writeSleeper.delays.isEmpty());
        var limited = ProviderTestSupport.Transport.replies(ProviderTestSupport.json(500, "SERVER_BODY_MUST_NOT_LEAK"), ProviderTestSupport.json(500, "{}"), ProviderTestSupport.json(500, "{}"));
        ProviderResult exhausted = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, limited, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderError.SERVER, exhausted.error().code()); assertEquals(3, limited.requests.size()); assertFalse(exhausted.toString().contains("SERVER_BODY"));
        var cancel = new CancelToken(); cancel.cancel(); ProviderTestSupport.Sleeper never = new ProviderTestSupport.Sleeper();
        ProviderResult cancelled = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, transport, never, Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), cancel, new ProviderTestSupport.Sink());
        assertEquals(ProviderState.CANCELLED, cancelled.state()); assertEquals(3, transport.requests.size()); assertTrue(never.delays.isEmpty());
    }
    @Test void httpErrorsAreSanitizedNoRetryForAuthRedirectBadJsonAndRetryAfterIsClamped() {
        var secrets = new ProviderTestSupport.Secrets(); secrets.values.put("rts.ai.apiKey", "fake-key-RAW");
        for (Object[] c : List.of(new Object[]{401, ProviderError.AUTH}, new Object[]{302, ProviderError.REDIRECT}, new Object[]{400, ProviderError.BAD_RESPONSE}, new Object[]{404, ProviderError.BAD_RESPONSE})) {
            var t = ProviderTestSupport.Transport.replies(ProviderTestSupport.bytes((int)c[0], "UPSTREAM_SECRET_BODY_131".getBytes(StandardCharsets.UTF_8), Map.of()));
            var s = new ProviderTestSupport.Sleeper(); var sink = new ProviderTestSupport.Sink();
            ProviderResult r = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, t, s, Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), sink);
            assertEquals(ProviderState.FAILED, r.state()); assertEquals(c[1], r.error().code()); assertEquals(1, t.requests.size()); assertTrue(s.delays.isEmpty()); assertFalse(r.toString().contains("UPSTREAM_SECRET_BODY")); assertFalse(sink.errors.toString().contains("UPSTREAM_SECRET_BODY"));
        }
        var bad = ProviderTestSupport.Transport.replies(ProviderTestSupport.json(200, "{not-json"));
        ProviderResult badResult = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, bad, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderError.BAD_RESPONSE, badResult.error().code()); assertEquals(1, bad.requests.size());
        var limited = ProviderTestSupport.Transport.replies(ProviderTestSupport.bytes(429, new byte[0], Map.of("Retry-After", "999999")), ProviderTestSupport.bytes(429, new byte[0], Map.of("Retry-After", "not-a-number")), ProviderTestSupport.json(200, ProviderTestSupport.successJson("ok")));
        var sleeper = new ProviderTestSupport.Sleeper();
        ProviderResult ok = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, limited, sleeper, Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.COMPLETED, ok.state()); assertEquals(List.of(10000L, 200L), sleeper.delays);
    }
    @Test void cancelDuringStreamTimeoutAndSizeCapNeverReportCompleted() {
        var secrets = new ProviderTestSupport.Secrets(); secrets.values.put("rts.ai.apiKey", "fake-key");
        CancelToken cancel = new CancelToken(); String delta = "{\"choices\":[{\"delta\":{\"content\":\"saved\"}}]}";
        byte[] first = ("data: " + delta + "\n\n").getBytes(StandardCharsets.UTF_8);
        InputStream cutting = new ByteArrayInputStream(first) {
            int calls;
            @Override public synchronized int read(byte[] b, int off, int len) {
                if (calls++ > 0) { cancel.cancel(); return -1; }
                return super.read(b, off, len);
            }
        };
        var t = new ProviderTestSupport.Transport((req, cancelToken) -> new ProviderTransport.Response(200, Map.of(), cutting)); var sink = new ProviderTestSupport.Sink();
        ProviderResult cancelled = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, t, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(true, true), cancel, sink);
        assertEquals(ProviderState.CANCELLED, cancelled.state()); assertEquals("saved", cancelled.content()); assertEquals(List.of("saved"), sink.deltas); assertTrue(sink.calls.isEmpty()); assertEquals(ProviderError.CANCELLED, cancelled.error().code());
        McTestClock clock = new McTestClock(1000);
        var timeoutTransport = new ProviderTestSupport.Transport((req, cancelToken) -> { clock.advanceMillis(6000); return ProviderTestSupport.json(200, ProviderTestSupport.successJson("late")); });
        ProviderResult timedOut = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, timeoutTransport, new ProviderTestSupport.Sleeper(), clock).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.FAILED, timedOut.state()); assertEquals(ProviderError.TIMEOUT, timedOut.error().code()); assertEquals(1, timeoutTransport.requests.size());
        var huge = ProviderTestSupport.Transport.replies(ProviderTestSupport.json(200, ProviderTestSupport.successJson("x".repeat(3000))));
        ProviderResult capped = new OpenAiCompatibleClient(ProviderTestSupport.config("http://127.0.0.1:18080/v1"), secrets, huge, new ProviderTestSupport.Sleeper(), Clock.systemUTC()).chat(ProviderTestSupport.request(false, true), new CancelToken(), new ProviderTestSupport.Sink());
        assertEquals(ProviderState.FAILED, capped.state()); assertEquals(ProviderError.TOO_LARGE, capped.error().code()); assertTrue(capped.content().isEmpty());
    }
}
