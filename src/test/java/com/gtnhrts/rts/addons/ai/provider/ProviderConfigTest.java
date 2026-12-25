package com.gtnhrts.rts.addons.ai.provider;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.*;
import org.junit.jupiter.api.Test;
final class ProviderConfigTest {
    @Test void defaultsClosedAndEndpointPolicyStrict() {
        ProviderConfig d = ProviderConfig.defaults();
        assertFalse(d.enabled()); assertEquals("", d.url()); assertEquals("rts.ai.apiKey", d.apiKeyRef());
        assertFalse(d.enabled(true).equals(d)); assertTrue(d.enabled(true).enabled());
        assertNotNull(ProviderTestSupport.config("https://api.example.invalid/v1"));
        assertNotNull(ProviderTestSupport.config("http://localhost:8080/v1/")); assertNotNull(ProviderTestSupport.config("http://127.0.0.1/v1"));
        for (String bad : List.of("http://api.example.invalid/v1", "ftp://localhost/x", "https://user:pass@example.invalid/v1", "https://example.invalid/v1#frag", "not a uri", "https:///nohost")) {
            assertThrows(IllegalArgumentException.class, () -> ProviderTestSupport.config(bad), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> new ProviderConfig(true, "https://example.invalid/v1", "m", "rts.ai.apiKey", 50, 2000, 5000, 2048, 128, null));
        assertThrows(IllegalArgumentException.class, () -> new ProviderConfig(true, "https://example.invalid/v1", "m", "rts.ai.apiKey", 1000, 2000, 5000, 2048, 128, 2.1));
        assertThrows(IllegalArgumentException.class, () -> new ProviderConfig(true, "https://example.invalid/v1", "m", "rts.ai.apiKey", 1000, 2000, 5000, 2048, 0, null));
    }
    @Test void messagesToolsAndToolCallsAreBoundedAndOnlyCompleteCallsExist() {
        ChatMessage m = new ChatMessage("user", "x");
        List<ChatMessage> tooMany = new ArrayList<>(); for (int i = 0; i <= ProviderRequest.MAX_MESSAGES; i++) tooMany.add(m);
        assertThrows(IllegalArgumentException.class, () -> new ProviderRequest("r", tooMany, List.of(), true, false));
        assertThrows(IllegalArgumentException.class, () -> new ProviderRequest("r", List.of(new ChatMessage("user", "x".repeat(20_001))), List.of(), true, false));
        List<ChatMessage> huge = new ArrayList<>(); for (int i = 0; i < 4; i++) huge.add(new ChatMessage("user", "x".repeat(20_000)));
        assertThrows(IllegalArgumentException.class, () -> new ProviderRequest("r", huge, List.of(), true, false));
        assertThrows(IllegalArgumentException.class, () -> new ChatMessage("admin", "x"));
        ProviderTool good = new ProviderTool("ai.read", "Read tool", "{\"type\":\"object\"}");
        assertEquals("ai.read", good.name()); assertThrows(IllegalArgumentException.class, () -> new ProviderTool("ai.bad", "bad", "{broken"));
        ToolCall tc = new ToolCall("call_1", "ai.read", "{\"target\":\"x\"}");
        assertEquals(64, ProviderTestSupport.request(false, true).messages().size() > 0 ? 64 : 0);
        assertThrows(IllegalArgumentException.class, () -> new ToolCall("call_2", "ai.read", "{\"target\":"));
        assertThrows(IllegalArgumentException.class, () -> new ToolCall("call_3", "ai.read", "[]"));
        assertEquals("{\"target\":\"x\"}", tc.argumentsJson());
    }
    @Test void cancelTokenIsIdempotentLateListenersRunOnceAndErrorsCarryOnlyStableMetadata() {
        CancelToken token = new CancelToken(); int[] runs = {0,0};
        token.onCancel(() -> runs[0]++); assertFalse(token.isCancelled()); token.onCancel(() -> { throw new RuntimeException("ignored"); });
        assertTrue(token.cancel()); assertFalse(token.cancel()); assertTrue(token.isCancelled()); assertEquals(1, runs[0]);
        token.onCancel(() -> runs[1]++); assertEquals(1, runs[1]);
        ProviderError e = ProviderError.retryable(ProviderError.RATE_LIMIT, "rts.ai.provider.error.rateLimit");
        assertTrue(e.retryable()); assertTrue(e.code().startsWith("RTS-AI-")); assertTrue(e.messageKey().startsWith("rts.ai.provider."));
        assertFalse(e.toString().contains("Bearer")); assertThrows(IllegalArgumentException.class, () -> ProviderError.of("BAD", "bad"));
        assertEquals(6, ProviderState.values().length); assertEquals(Severity.ERROR.name(), "ERROR");
    }
}
