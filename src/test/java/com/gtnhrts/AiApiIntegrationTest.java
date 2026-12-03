package com.gtnhrts;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.gtnhrts.ai.AiLocalApiServer;
import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.ai.OpenAiCompatClient;
import com.gtnhrts.api.ui.AiChatLog;
import com.gtnhrts.api.ui.AiProviderPreset;
import com.gtnhrts.api.ui.AiUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java end-to-end integration tests for the GTNH-RTS AI API layer:
 * <ol>
 *   <li>OpenAI Function Calling tool schemas &amp; Chinese/English fuzzy GTNH item matching</li>
 *   <li>Full multi-round {@link OpenAiCompatClient} tool-calling loop ("我想要合成砖高炉" -> search_items -> start_craft)</li>
 *   <li>Localhost-only {@link AiLocalApiServer} REST endpoints + Bearer token authentication</li>
 * </ol>
 */
class AiApiIntegrationTest {

    @Test
    void toolSchemasAndFuzzySearchScoreChineseGtnhItems() {
        JsonArray tools = AiToolSchema.buildOpenAiToolsJson();
        assertEquals(26, tools.size(), "Expected all 26 GTNH-RTS AI tools");

        boolean hasStartCraft = false;
        boolean hasSearchItems = false;
        boolean hasConfigureStorage = false;
        boolean hasCrops = false;
        boolean hasBees = false;
        boolean hasTc4 = false;
        boolean hasOreSim = false;
        for (int i = 0; i < tools.size(); i++) {
            JsonObject t = tools.get(i).getAsJsonObject();
            assertEquals("function", t.get("type").getAsString());
            JsonObject fn = t.getAsJsonObject("function");
            String name = fn.get("name").getAsString();
            assertFalse(fn.get("description").getAsString().isEmpty());
            assertTrue(fn.get("parameters").isJsonObject());
            if ("start_craft".equals(name)) hasStartCraft = true;
            if ("search_items".equals(name)) hasSearchItems = true;
            if ("configure_storage".equals(name)) hasConfigureStorage = true;
            if ("crops_control".equals(name)) hasCrops = true;
            if ("bees_control".equals(name)) hasBees = true;
            if ("tc4_solve_research".equals(name)) hasTc4 = true;
            if ("oresim_mine_vein".equals(name)) hasOreSim = true;
        }
        assertTrue(hasStartCraft && hasSearchItems && hasConfigureStorage
                && hasCrops && hasBees && hasTc4 && hasOreSim);

        // Exact Chinese match for 砖高炉 (even with Minecraft § color formatting!) must beat partial matches
        int exactScore = AiToolSchema.scoreItemSearchMatch(
                "砖高炉", "§f砖高炉", "gregtech:gt.blockmachines", 140, true, 0);
        int partialScore = AiToolSchema.scoreItemSearchMatch(
                "砖高炉", "砖高炉配件", "gregtech:gt.blockcasings4", 15, true, 64);
        int missScore = AiToolSchema.scoreItemSearchMatch(
                "砖高炉", "铁块", "minecraft:iron_block", 0, true, 64);

        assertTrue(exactScore >= 10000, "Exact match should score >= 10000");
        assertTrue(exactScore > partialScore && partialScore > 0);
        assertEquals(0, missScore);

        // Multi-token match (e.g. "lv 组装机")
        int multiTok = AiToolSchema.scoreItemSearchMatch(
                "lv 组装机", "基础组装机 (LV)", "gregtech:gt.blockmachines", 211, true, 0);
        assertTrue(multiTok > 0);
    }

    @Test
    void openAiCompatClientExecutesMultiRoundToolCallingAgainstMockLlmServer() throws Exception {
        AtomicInteger callCount = new AtomicInteger(0);
        HttpServer mockLlm = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        mockLlm.createContext("/v1/chat/completions", ex -> {
            String reqBody = readUtf8(ex.getRequestBody());
            JsonObject reqJson = new JsonParser().parse(reqBody).getAsJsonObject();
            assertTrue(reqJson.has("tools") && reqJson.getAsJsonArray("tools").size() == 26);

            int round = callCount.incrementAndGet();
            String resp;
            if (round == 1) {
                // Round 1: LLM decides to search for 砖高炉
                resp = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,"
                        + "\"tool_calls\":[{\"id\":\"call_search_1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"search_items\",\"arguments\":\"{\\\"query\\\":\\\"砖高炉\\\"}\"}}]}}]}";
            } else if (round == 2) {
                // Verify round 2 received tool result containing gregtech:gt.blockmachines
                assertTrue(reqBody.contains("gregtech:gt.blockmachines"));
                resp = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,"
                        + "\"tool_calls\":[{\"id\":\"call_craft_2\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"start_craft\",\"arguments\":\"{\\\"registryId\\\":\\\"gregtech:gt.blockmachines\\\",\\\"meta\\\":140,\\\"count\\\":1}\"}}]}}]}";
            } else {
                // Round 3: Final Chinese confirmation (tool result is JSON-encoded string inside role=tool message)
                assertTrue(reqBody.contains("started") && reqBody.contains("砖高炉"));
                resp = "{\"choices\":[{\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"已为您调用模组启动自动合成 1 个砖高炉！\"}}]}";
            }
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
            ex.close();
        });
        mockLlm.start();

        try {
            String baseUrl = "http://127.0.0.1:" + mockLlm.getAddress().getPort() + "/v1";
            OpenAiCompatClient.ChatOutcome outcome = OpenAiCompatClient.runConversation(
                    baseUrl,
                    "",
                    "mock-gpt",
                    AiToolSchema.buildDefaultSystemPrompt("玩家坐标:(0,64,0)", ""),
                    Collections.emptyList(),
                    "我想要合成一个砖高炉",
                    6,
                    (toolName, args) -> {
                        if ("search_items".equals(toolName)) {
                            return "{\"ok\":true,\"matches\":[{\"name\":\"砖高炉\",\"registryId\":\"gregtech:gt.blockmachines\",\"meta\":140,\"craftable\":true}]}";
                        }
                        if ("start_craft".equals(toolName)) {
                            assertEquals("gregtech:gt.blockmachines", args.get("registryId").getAsString());
                            assertEquals(140, args.get("meta").getAsInt());
                            assertEquals(1, args.get("count").getAsInt());
                            return "{\"ok\":true,\"started\":true,\"targetName\":\"砖高炉\",\"count\":1}";
                        }
                        return "{\"ok\":false}";
                    });

            assertTrue(outcome.success, "Expected successful multi-round tool conversation: " + outcome.error);
            assertEquals(2, outcome.executedTools.size());
            assertEquals("search_items", outcome.executedTools.get(0).name);
            assertEquals("start_craft", outcome.executedTools.get(1).name);
            assertTrue(outcome.reply.contains("砖高炉"));
        } finally {
            mockLlm.stop(0);
        }
    }

    @Test
    void localApiServerServesHealthToolsStatusToolCallChatAndBearerAuth() throws Exception {
        AiLocalApiServer api = new AiLocalApiServer(new AiLocalApiServer.Backend() {
            @Override
            public boolean isInWorld() {
                return true;
            }

            @Override
            public String getModVersion() {
                return "0.1.0-test";
            }

            @Override
            public String executeTool(String toolName, JsonObject arguments) {
                JsonObject o = new JsonObject();
                o.addProperty("ok", true);
                o.addProperty("tool", toolName);
                o.add("receivedArgs", arguments);
                return o.toString();
            }

            @Override
            public JsonObject handleChat(String message) {
                JsonObject o = new JsonObject();
                o.addProperty("ok", true);
                o.addProperty("reply", "已收到: " + message);
                return o;
            }
        });
        api.start(0, "secret-token-123");
        try {
            int port = api.getBoundPort();
            assertTrue(port > 0);
            String base = "http://127.0.0.1:" + port;

            // 1. Health endpoint works without auth
            HttpResp health = httpRequest("GET", base + "/api/v1/health", null, null);
            assertEquals(200, health.code);
            assertTrue(health.body.contains("\"inWorld\":true"));

            // 2. Protected endpoint rejects missing token (401)
            HttpResp unauth = httpRequest("GET", base + "/api/v1/tools", null, null);
            assertEquals(401, unauth.code);

            // 3. Tools discovery succeeds with Bearer token
            HttpResp toolsResp = httpRequest("GET", base + "/api/v1/tools", "Bearer secret-token-123", null);
            assertEquals(200, toolsResp.code);
            JsonObject toolsJson = new JsonParser().parse(toolsResp.body).getAsJsonObject();
            assertEquals(26, toolsJson.getAsJsonArray("tools").size());

            // 4. POST /api/v1/tools/call dispatches start_craft cleanly
            HttpResp callResp = httpRequest("POST", base + "/api/v1/tools/call", "Bearer secret-token-123",
                    "{\"name\":\"start_craft\",\"arguments\":{\"query\":\"砖高炉\",\"count\":1}}");
            assertEquals(200, callResp.code);
            assertTrue(callResp.body.contains("\"tool\":\"start_craft\""));
            assertTrue(callResp.body.contains("砖高炉"));

            // 5. POST /api/v1/tool/start_craft shorthand works too
            HttpResp shortResp = httpRequest("POST", base + "/api/v1/tool/start_craft", "Bearer secret-token-123",
                    "{\"query\":\"砖高炉\",\"count\":2}");
            assertEquals(200, shortResp.code);
            assertTrue(shortResp.body.contains("\"count\":2"));

            // 6. POST /api/v1/chat forwards natural language
            HttpResp chatResp = httpRequest("POST", base + "/api/v1/chat", "Bearer secret-token-123",
                    "{\"message\":\"帮我合成砖高炉\"}");
            assertEquals(200, chatResp.code);
            assertTrue(chatResp.body.contains("已收到: 帮我合成砖高炉"));
        } finally {
            api.stop();
        }
    }

    @Test
    void aiUiApiModelsPresetsChatLogConnectionTestAndCancellationWorkCleanly() throws Exception {
        // 1. No chat command binding exists anymore
        assertFalse(Files.exists(Paths.get("src/main/java/com/gtnhrts/ai/AiChatCommand.java")),
                "AiChatCommand should be removed so AI is driven strictly via UI API");
        String proxySrc = new String(Files.readAllBytes(
                Paths.get("src/main/java/com/gtnhrts/ClientProxy.java")), StandardCharsets.UTF_8);
        assertFalse(proxySrc.contains("ClientCommandHandler"),
                "ClientProxy must not register chat commands");

        // 2. All 26 tool descriptors & provider presets are well-formed
        List<AiUiApi.ToolDescriptor> descs = AiUiApi.extractToolDescriptors();
        assertEquals(26, descs.size());
        for (AiUiApi.ToolDescriptor td : descs) {
            assertFalse(td.name.isEmpty());
            assertFalse(td.description.isEmpty());
            assertTrue(td.parametersSchemaJson.startsWith("{"));
        }
        assertTrue(AiProviderPreset.values().length >= 7);
        assertFalse(AiProviderPreset.OLLAMA_LOCAL.requiresApiKey);
        assertTrue(AiProviderPreset.DEEPSEEK.requiresApiKey);

        // 3. AiChatLog monotonic IDs + bounded capacity
        AiChatLog log = new AiChatLog(20);
        AiChatLog.Message m1 = log.append(AiChatLog.Role.USER, "帮我合成砖高炉");
        AiChatLog.Message m2 = log.appendToolCall("start_craft", "{\"query\":\"砖高炉\"}", "{\"ok\":true}");
        AiChatLog.Message m3 = log.appendAssistant("已启动合成", Collections.emptyList());
        assertTrue(m1.id < m2.id && m2.id < m3.id);
        assertEquals(3, log.size());
        assertEquals("start_craft", m2.toolName);
        log.clear();
        assertEquals(0, log.size());

        // 4. UiActionResult helper
        UiActionResult okRes = UiActionResult.ok("done");
        assertTrue(okRes.ok && "OK".equals(okRes.code));
        assertFalse(UiActionResult.notInWorld().ok);

        // 5. Connection test + live progress listener + cancellation against mock server
        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        mock.createContext("/v1/chat/completions", ex -> {
            String resp = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"OK\"}}]}";
            byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
            ex.close();
        });
        mock.start();
        try {
            String baseUrl = "http://127.0.0.1:" + mock.getAddress().getPort() + "/v1";
            OpenAiCompatClient.ConnectionTestResult conn =
                    OpenAiCompatClient.testConnection(baseUrl, "", "mock-model");
            assertTrue(conn.ok, "Expected connection probe to pass: " + conn.message);
            assertTrue(conn.message.contains("OK"));

            // Pre-cancelled turn aborts before hitting network
            AtomicBoolean cancelled = new AtomicBoolean(true);
            List<String> phases = new ArrayList<>();
            OpenAiCompatClient.ChatOutcome aborted = OpenAiCompatClient.runConversation(
                    baseUrl, "", "mock-model", "sys", Collections.emptyList(), "hello", 4,
                    (n, a) -> "{}", cancelled::get,
                    new OpenAiCompatClient.TurnListener() {
                        @Override
                        public void onPhaseChanged(String phaseText) {
                            phases.add(phaseText);
                        }
                    });
            assertFalse(aborted.success);
            assertTrue(aborted.error.contains("取消"));
            assertTrue(phases.isEmpty());
        } finally {
            mock.stop(0);
        }
    }

    private static final class HttpResp {
        final int code;
        final String body;
        HttpResp(int code, String body) { this.code = code; this.body = body; }
    }

    private static HttpResp httpRequest(String method, String urlStr, String authHeader, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(5000);
        if (authHeader != null) conn.setRequestProperty("Authorization", authHeader);
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String body = readUtf8(is);
        conn.disconnect();
        return new HttpResp(code, body);
    }

    private static String readUtf8(InputStream is) throws java.io.IOException {
        if (is == null) return "";
        try (InputStream in = is; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
