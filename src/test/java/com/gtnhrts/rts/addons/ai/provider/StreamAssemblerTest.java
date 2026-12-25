package com.gtnhrts.rts.addons.ai.provider;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
final class StreamAssemblerTest {
    private static String delta(String content) { return "{\"choices\":[{\"delta\":{\"content\":\"" + content + "\"}}]}"; }
    private static final String TOOL_PART1 = "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"ai.read\",\"arguments\":\"{\\\"target\\\":\"}}]}}]}";
    private static final String TOOL_PART2 = "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"x\\\"}\"}}]},\"finish_reason\":\"tool_calls\"}]}";
    @Test void fragmentedUtf8DeltaAndToolArgumentsAssembleOnlyWhenComplete() {
        var sink = new ProviderTestSupport.Sink(); CancelToken cancel = new CancelToken();
        String sse = ProviderTestSupport.sse(delta("Hel"), delta("lo 世界"), TOOL_PART1, TOOL_PART2, "[DONE]");
        StreamAssembler a = new StreamAssembler(4096, sink, cancel);
        for (byte b : sse.getBytes(StandardCharsets.UTF_8)) a.accept(new byte[]{b});
        ProviderResult r = a.finish();
        assertEquals(ProviderState.COMPLETED, r.state()); assertNull(r.error()); assertEquals("Hello 世界", r.content());
        assertEquals(1, r.toolCalls().size()); assertEquals("call_1", r.toolCalls().get(0).id());
        assertEquals("ai.read", r.toolCalls().get(0).name()); assertEquals("{\"target\":\"x\"}", r.toolCalls().get(0).argumentsJson());
        assertEquals(java.util.List.of("Hel", "lo 世界"), sink.deltas); assertEquals(java.util.List.of(ProviderState.COMPLETED), sink.states); assertTrue(sink.errors.isEmpty());
        assertEquals(1, sink.calls.size()); assertFalse(sink.calls.get(0).argumentsJson().contains("\u0000"));
        assertEquals(r, a.result());
    }
    @Test void truncatedOrInvalidToolArgumentsNeverReachSink() {
        var sink = new ProviderTestSupport.Sink(); CancelToken cancel = new CancelToken(); StreamAssembler cut = new StreamAssembler(4096, sink, cancel);
        String incomplete = "data: " + TOOL_PART1 + "\n\n";
        cut.accept(incomplete.getBytes(StandardCharsets.UTF_8)); ProviderResult r = cut.finish();
        assertEquals(ProviderState.PARTIAL, r.state()); assertEquals(ProviderError.STREAM_TRUNCATED, r.error().code()); assertTrue(r.toolCalls().isEmpty()); assertTrue(sink.calls.isEmpty());
        var badSink = new ProviderTestSupport.Sink(); StreamAssembler bad = new StreamAssembler(4096, badSink, new CancelToken());
        String invalidComplete = "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"ai.read\",\"arguments\":\"{\\\"target\\\":\"}}]},\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
        bad.accept(invalidComplete.getBytes(StandardCharsets.UTF_8)); ProviderResult br = bad.finish();
        assertEquals(ProviderState.PARTIAL, br.state()); assertEquals(ProviderError.TOOL_INCOMPLETE, br.error().code()); assertTrue(br.toolCalls().isEmpty()); assertTrue(badSink.calls.isEmpty());
    }
    @Test void sizeAndMalformedLimitsPreservePartialButNeverComplete() {
        var sink = new ProviderTestSupport.Sink(); StreamAssembler limited = new StreamAssembler(512, sink, new CancelToken());
        assertTrue(limited.accept(("data: " + delta("prefix") + "\n\n").getBytes(StandardCharsets.UTF_8)));
        assertFalse(limited.accept(("data: " + delta("x".repeat(600)) + "\n\n").getBytes(StandardCharsets.UTF_8)));
        ProviderResult tooLarge = limited.finish(); assertEquals(ProviderState.PARTIAL, tooLarge.state()); assertEquals(ProviderError.TOO_LARGE, tooLarge.error().code());
        assertEquals("prefix", tooLarge.content()); assertFalse(sink.states.contains(ProviderState.COMPLETED));
        var badSink = new ProviderTestSupport.Sink(); StreamAssembler malformed = new StreamAssembler(512, badSink, new CancelToken());
        malformed.accept("data: {broken\n\n".getBytes(StandardCharsets.UTF_8)); ProviderResult bad = malformed.finish();
        assertEquals(ProviderState.FAILED, bad.state()); assertEquals(ProviderError.BAD_RESPONSE, bad.error().code()); assertTrue(bad.toolCalls().isEmpty());
        var lengthSink = new ProviderTestSupport.Sink(); StreamAssembler clipped = new StreamAssembler(2048, lengthSink, new CancelToken());
        clipped.accept(("data: " + delta("partial answer") + "\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\n").getBytes(StandardCharsets.UTF_8));
        ProviderResult length = clipped.finish(); assertEquals(ProviderState.PARTIAL, length.state()); assertEquals("partial answer", length.content()); assertEquals(ProviderError.STREAM_TRUNCATED, length.error().code());
    }
    @Test void cancellationDropsLateTokensAndPreservesPartialTextOnly() {
        var sink = new ProviderTestSupport.Sink(); CancelToken token = new CancelToken(); StreamAssembler a = new StreamAssembler(2048, sink, token);
        assertTrue(a.accept(("data: " + delta("saved partial") + "\n\n").getBytes(StandardCharsets.UTF_8)));
        assertTrue(token.cancel()); assertFalse(a.accept(("data: " + delta("late token") + "\n\n").getBytes(StandardCharsets.UTF_8)));
        ProviderResult r = a.finish(); assertEquals(ProviderState.CANCELLED, r.state()); assertEquals("saved partial", r.content());
        assertEquals(ProviderError.CANCELLED, r.error().code()); assertEquals(java.util.List.of("saved partial"), sink.deltas);
        assertEquals(java.util.List.of(ProviderState.CANCELLED), sink.states); assertTrue(r.toolCalls().isEmpty());
    }
}
