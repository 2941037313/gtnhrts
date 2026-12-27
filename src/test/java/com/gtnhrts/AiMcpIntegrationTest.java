package com.gtnhrts;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.ai.AiLocalApiServer;
import com.gtnhrts.ai.AiToolSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback requests with a recording game backend. No game, model, or external service required. */
class AiMcpIntegrationTest {
    private static final String INIT = """
            {"jsonrpc":"2.0","id":"game","method":"initialize","params":{"protocolVersion":"2025-06-18"}}
            """;
    private static final String CALL = """
            {"jsonrpc":"2.0","id":42,"method":"tools/call","params":{"name":"search_items","arguments":{"query":"钢杆"}}}
            """;
    private static final String LIST = """
            {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            """;
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final AtomicInteger calls = new AtomicInteger();
    private final AiLocalApiServer server = new AiLocalApiServer(new AiLocalApiServer.Backend() {
        public boolean isInWorld() { return true; }
        public String getModVersion() { return "test-local"; }
        public String executeTool(String name, JsonObject args) {
            calls.incrementAndGet();
            return switch (name) {
                case "take_screenshot" -> "{\"ok\":true,\"imageBase64\":\"AQID\",\"mimeType\":\"image/png\",\"width\":9}";
                case "get_status" -> "{\"ok\":true,\"stage\":3}";
                case "search_items" -> "{\"ok\":true,\"args\":" + args + "}";
                default -> "{\"ok\":false,\"error\":\"busy\"}";
            };
        }
        public JsonObject handleChat(String message) { throw new AssertionError("MCP must not invoke chat"); }
    });

    @BeforeEach void start() throws Exception { assertTrue(server.start(0, "")); }
    @AfterEach void stop() { server.stop(); }

    private HttpResponse<String> send(String route, String body, String... headers) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getBoundPort() + route))
                .timeout(Duration.ofSeconds(5));
        if (body != null) b.POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json");
        if (headers.length > 0) b.headers(headers);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject rpc(String body) throws Exception {
        var response = send("/mcp", body);
        assertEquals(200, response.statusCode(), response.body());
        return new JsonParser().parse(response.body()).getAsJsonObject();
    }

    @Test void negotiatesVersionsAndServesTheSameToolSchemasAsTheLocalApi() throws Exception {
        var init = rpc(INIT);
        assertEquals("game", init.get("id").getAsString());
        var result = init.getAsJsonObject("result");
        assertEquals("2025-06-18", result.get("protocolVersion").getAsString());
        assertEquals("test-local", result.getAsJsonObject("serverInfo").get("version").getAsString());
        assertEquals("2025-11-25", rpc(INIT.replace("2025-06-18", "future"))
                .getAsJsonObject("result").get("protocolVersion").getAsString());
        assertEquals(400, send("/mcp", LIST, "MCP-Protocol-Version", "unsupported").statusCode());
        var tools = rpc(LIST).getAsJsonObject("result").getAsJsonArray("tools");
        var schema = AiToolSchema.buildOpenAiToolsJson();
        var names = new HashSet<String>();
        assertEquals(schema.size(), tools.size());
        for (int i = 0; i < schema.size(); i++) {
            var fn = schema.get(i).getAsJsonObject().getAsJsonObject("function");
            var mcp = tools.get(i).getAsJsonObject();
            assertEquals(fn.get("name"), mcp.get("name"));
            assertEquals(fn.get("parameters"), mcp.get("inputSchema"));
            assertEquals(fn.get("description"), mcp.get("description"));
            assertTrue(names.add(mcp.get("name").getAsString()));
        }
        assertTrue(names.containsAll(java.util.Set.of("take_screenshot", "get_held_item", "get_hotbar_items",
                "get_inventory_items", "reload_patterns", "get_patterns", "get_recipe_sources", "diagnose_recipe",
                "get_failure_log", "get_craft_queue", "get_task_info")));
        assertTrue(send("/api/v1/health", null).body().contains("\"mcpEndpoint\":\"/mcp\""));
        assertTrue(send("/api/v1/status", null).body().contains("\"stage\":3"));
        assertEquals(1, calls.get());
    }

    @Test void nativeToolsRunOnceAndImagesAreSeparatedFromMetadata() throws Exception {
        var value = rpc(CALL);
        assertEquals(42, value.get("id").getAsInt());
        assertTrue(value.toString().contains("钢杆"));
        var shot = rpc(CALL.replace("search_items", "take_screenshot")).getAsJsonObject("result");
        assertFalse(shot.get("isError").getAsBoolean());
        var content = shot.getAsJsonArray("content");
        assertEquals("image", content.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("AQID", content.get(0).getAsJsonObject().get("data").getAsString());
        assertFalse(content.get(1).toString().contains("AQID"));
        assertTrue(content.get(1).toString().contains("width"));
        assertTrue(rpc(CALL.replace("search_items", "get_task_info")).getAsJsonObject("result").get("isError").getAsBoolean());
        assertEquals(3, calls.get());
    }

    @Test void notificationsBadParametersAndUnknownMethodsNeverTriggerGameplay() throws Exception {
        var note = send("/mcp", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertEquals(202, note.statusCode());
        assertEquals("", note.body());
        assertEquals(202, send("/mcp", CALL.replace("\"id\":42,", "")).statusCode());
        assertEquals(405, send("/mcp", null).statusCode());
        assertEquals(404, send("/mcp/extra", CALL).statusCode());
        assertEquals(400, send("/mcp", "{").statusCode());
        assertEquals(413, send("/mcp", " ".repeat(1_048_577)).statusCode());
        assertTrue(rpc(CALL.replace("search_items", "unknown")).has("error"));
        assertTrue(rpc(CALL.replace("{\"query\":\"钢杆\"}", "[]")).has("error"));
        assertTrue(rpc(CALL.replace("tools/call", "unknown")).has("error"));
        assertTrue(rpc(CALL.replace("42", "true")).has("error"));
        assertEquals(0, calls.get());
    }

    @Test void resourceAndLegacyBatchHaveDefinedScopes() throws Exception {
        String uri = "gtnhrts://status";
        String read = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"resources/read\",\"params\":{\"uri\":\"" + uri + "\"}}";
        assertTrue(rpc(LIST.replace("tools/list", "resources/list")).toString().contains(uri));
        assertTrue(rpc(read).getAsJsonObject("result").toString().contains("inWorld=true"));
        assertTrue(rpc(read.replace(uri, "other")).has("error"));
        String batch = "[" + CALL + "," + LIST.replace("tools/list", "ping") + "]";
        assertEquals(400, send("/mcp", batch, "MCP-Protocol-Version", "2025-11-25").statusCode());
        var answer = send("/mcp", batch, "MCP-Protocol-Version", "2025-03-26");
        assertEquals(2, new JsonParser().parse(answer.body()).getAsJsonArray().size());
        assertEquals(1, calls.get());
    }

    @Test void localClientsCanConnectDirectlyAndBothRoutesHonorUserAuthAndBrowserOrigin() throws Exception {
        assertEquals(200, send("/mcp", CALL).statusCode());
        var allowed = send("/mcp", LIST, "Origin", "http://localhost:49152");
        assertEquals("http://localhost:49152", allowed.headers().firstValue("Access-Control-Allow-Origin").orElse(""));
        assertEquals(403, send("/mcp", CALL, "Origin", "https://example.org").statusCode());
        assertEquals(403, send("/api/v1/status", null, "Origin", "https://example.org").statusCode());
        assertEquals(1, calls.get());
        server.stop();
        assertFalse(server.isRunning());
        assertTrue(server.start(0, "example-only"));
        assertEquals(401, send("/mcp", CALL).statusCode());
        assertEquals(401, send("/api/v1/status", null).statusCode());
        assertEquals(200, send("/mcp", CALL, "Authorization", "Bearer example-only").statusCode());
        assertEquals(200, send("/mcp", CALL, "X-API-Key", "example-only").statusCode());
        assertEquals(3, calls.get());
    }
}
