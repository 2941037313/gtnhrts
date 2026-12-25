package com.gtnhrts.rts.addons.ai.http;
import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.ext.ai.ToolRisk;
import com.gtnhrts.rts.api.ext.sec.*;
import com.gtnhrts.rts.core.migrate.ImportCodec;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
final class AiHttpPolicyTest {
    @Test void authIsConstantTimeStyleStrongAndRotatesWithoutExposingToken() {
        String[] token = {"gH7kL9mN2pQ4rS6tV8wX3yZ5aB7cD9eF"}; AuthGuard guard = new AuthGuard(() -> token[0]);
        assertTrue(AuthGuard.isStrongToken(token[0])); assertFalse(AuthGuard.isStrongToken("")); assertFalse(AuthGuard.isStrongToken("short"));
        assertFalse(AuthGuard.isStrongToken("aaaaaaaaaaaaaaaaaaaaaaaa")); assertFalse(AuthGuard.isStrongToken(" tokenWithLeadingSpace123"));
        assertTrue(guard.authorize("Bearer " + token[0], null)); assertTrue(guard.authorize(null, token[0]));
        assertFalse(guard.authorize("Bearer wrong-token", null)); assertFalse(guard.authorize("Basic " + token[0], null)); assertFalse(guard.authorize(null, null));
        token[0] = "mK4pR8sT2vW6xY9zA3cE7gJ5nQ1uB8dF"; assertFalse(guard.authorize("Bearer gH7kL9mN2pQ4rS6tV8wX3yZ5aB7cD9eF", null)); assertTrue(guard.authorize("Bearer mK4pR8sT2vW6xY9zA3cE7gJ5nQ1uB8dF", null));
        assertFalse(new AuthGuard(() -> null).authorize("Bearer x", null)); assertFalse(new AuthGuard(() -> { throw new IllegalStateException("secret-token-should-not-leak"); }).authorize("Bearer x", null));
    }
    @Test void routeWhitelistRejectsTraversalEncodingGetWritesAndCorsPreflight() {
        assertEquals(RouteTable.Route.HEALTH, RouteTable.resolve("GET", "/api/v1/health").route()); assertTrue(RouteTable.isPublicHealth("GET", "/api/v1/health"));
        assertEquals(RouteTable.Route.REQUEST, RouteTable.resolve("GET", "/api/v1/requests/r-1").route()); assertEquals("start_craft", RouteTable.resolve("POST", "/tool/start_craft").parameter());
        for (String p : List.of("/api/v1/../status", "/api/v1/%2e%2e/status", "/api/v1//status", "/api/v1/status\\..", "/api/v1/status%00", "/static/index.html", "/api/v1/%zz")) assertThrows(HttpApiError.class, () -> RouteTable.resolve("GET", p), p);
        assertEquals(405, assertThrows(HttpApiError.class, () -> RouteTable.resolve("GET", "/api/v1/tools/call")).status());
        assertEquals(405, assertThrows(HttpApiError.class, () -> RouteTable.resolve("POST", "/api/v1/status")).status());
        assertEquals(403, assertThrows(HttpApiError.class, () -> RouteTable.resolve("OPTIONS", "/api/v1/tools")).status());
        assertThrows(HttpApiError.class, () -> RouteTable.resolve("GET", "/api/v1/status?token=abc"));
        assertThrows(HttpApiError.class, () -> RouteTable.resolve("GET", "/api/v1/requests/..%2fadmin"));
        assertFalse(RouteTable.isWrite(RouteTable.Route.STATUS)); assertTrue(RouteTable.isWrite(RouteTable.Route.APPROVAL));
    }
    @Test void rateLimiterTokenBucketConcurrencyQueueAndRefillAreDeterministic() {
        RateLimiter limiter = new RateLimiter();
        assertEquals(RateLimiter.Admission.ALLOWED, limiter.tryAcquire("token-id", 0)); assertEquals(RateLimiter.Admission.ALLOWED, limiter.tryAcquire("token-id", 0));
        for (int i = 0; i < 6; i++) assertEquals(RateLimiter.Admission.QUEUED, limiter.tryAcquire("token-id", 0));
        assertEquals(2, limiter.active("token-id")); assertEquals(6, limiter.queued("token-id"));
        assertEquals(RateLimiter.Admission.RATE_LIMITED, limiter.tryAcquire("token-id", 0));
        assertTrue(limiter.release("token-id")); assertEquals(2, limiter.active("token-id")); assertEquals(5, limiter.queued("token-id"));
        assertTrue(limiter.takePromoted("token-id")); assertFalse(limiter.takePromoted("token-id"));
        assertEquals(RateLimiter.Admission.QUEUED, limiter.tryAcquire("token-id", 250));
        assertEquals(6, limiter.queued("token-id")); assertEquals(RateLimiter.Admission.RATE_LIMITED, limiter.tryAcquire("token-id", 260));
        assertEquals(RateLimiter.Admission.ALLOWED, limiter.tryAcquire("other-token", 0));
        for (int i = 0; i < 17; i++) limiter.release("token-id");
        assertEquals(0, limiter.active("token-id")); assertEquals(RateLimiter.Admission.ALLOWED, limiter.tryAcquire("token-id", 1000));
    }
    @Test void bodyReaderLimitsDepthStringFileInput() throws Exception {
        byte[] bytes = BodyReader.readLimited(new ByteArrayInputStream("{\"a\":1}".getBytes(StandardCharsets.UTF_8)), BodyReader.HARD_LIMIT);
        assertTrue(BodyReader.parseJson(bytes) instanceof Json.Obj); assertEquals("{\"a\":1}", CanonicalJson.stringify(BodyReader.parseJson(bytes)));
        BodyReader.requireJsonContentType("application/json; charset=utf-8"); assertThrows(IllegalArgumentException.class, () -> BodyReader.requireJsonContentType("text/plain"));
        BodyReader.validateChat(BodyReader.parseJson("{\"message\":\"hello\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> BodyReader.validateChat(BodyReader.parseJson("{\"message\":\"\"}".getBytes(StandardCharsets.UTF_8))));
        assertThrows(IllegalArgumentException.class, () -> BodyReader.parseJson(("{\"message\":\"" + "x".repeat(9000) + "\"}").getBytes(StandardCharsets.UTF_8)));
        StringBuilder deep = new StringBuilder(); for (int i = 0; i < 10; i++) deep.append('['); deep.append('0'); for (int i = 0; i < 10; i++) deep.append(']');
        assertThrows(IllegalArgumentException.class, () -> BodyReader.parseJson(deep.toString().getBytes(StandardCharsets.UTF_8)));
        byte[] oversized = new byte[BodyReader.SOFT_LIMIT + 1]; Arrays.fill(oversized, (byte) ' ');
        assertThrows(IllegalArgumentException.class, () -> BodyReader.parseJson(oversized));
        assertThrows(IOException.class, () -> BodyReader.readLimited(new ByteArrayInputStream(oversized), BodyReader.SOFT_LIMIT));
        assertThrows(IllegalArgumentException.class, () -> BodyReader.parseJson(new byte[]{(byte)0xff}));
    }
    @Test void legacyThirtyToolsExactlyMappedByRiskAndUnknownOrGetWriteRefused() {
        assertEquals(30, LegacyToolRoutes.all().size()); assertEquals(30, LegacyToolRoutes.all().stream().map(LegacyToolRoutes.Mapping::legacyName).distinct().count());
        assertEquals(12, LegacyToolRoutes.count(ToolRisk.READ_ONLY)); assertEquals(17, LegacyToolRoutes.count(ToolRisk.MUTATING) + LegacyToolRoutes.count(ToolRisk.DESTRUCTIVE)); assertEquals(1, LegacyToolRoutes.count(ToolRisk.CONTROL));
        assertEquals(1, LegacyToolRoutes.count(ToolRisk.DESTRUCTIVE));
        assertEquals(Map.of("query", "gear", "limit", "25"), LegacyToolRoutes.require("search_items").dto(Map.of("query", "gear", "limit", "25")).args());
        assertEquals(ToolRisk.READ_ONLY, LegacyToolRoutes.require("get_status").risk()); assertEquals(ToolRisk.CONTROL, LegacyToolRoutes.require("stop_all").risk());
        for (var mapping : LegacyToolRoutes.all()) {
            assertNotNull(mapping.schema()); assertTrue(mapping.targetCommand().matches("[a-z][A-Za-z0-9_.:-]+"));
            assertThrows(IllegalArgumentException.class, () -> mapping.dto(Map.of("unknownArgument", "x")), mapping.legacyName());
        }
        assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("walk_to").dto(Map.of("x", "1", "y", "9999", "z", "0")));
        assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("walk_to").dto(Map.of("x", "1", "y", "64", "z", "0", "speed", "2")));
        assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("crops_control").dto(Map.of("action", "destroy_all")));
        assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("plan_craft").dto(Map.of("recipe", "gear", "quantity", "many")));
        assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("plan_craft").dto(Map.of("quantity", "2")));
        assertEquals("true", LegacyToolRoutes.require("configure_storage").schema().normalize(new Json.Obj(Map.of("storage", new Json.Str("s1"), "enabled", new Json.Bool(true)))).get("enabled"));
        LegacyToolRoutes.Mapping plan = LegacyToolRoutes.require("plan_craft"); assertEquals("query.craft.preview", plan.targetCommand()); assertTrue(LegacyToolRoutes.getAllowed(plan));
        LegacyToolRoutes.Mapping resume = LegacyToolRoutes.require("resume_interrupted_job"); assertTrue(resume.taskKind().equals("resume_interrupted_job")); assertFalse(LegacyToolRoutes.getAllowed(resume));
        LegacyToolRoutes.Mapping stop = LegacyToolRoutes.require("stop_all"); assertTrue(stop.controlOnly()); assertEquals(ToolRisk.CONTROL, stop.risk()); assertFalse(LegacyToolRoutes.getAllowed(stop));
        assertEquals("RTS-AI-013", assertThrows(IllegalArgumentException.class, () -> LegacyToolRoutes.require("teleport_player")).getMessage());
        for (LegacyToolRoutes.Mapping m : LegacyToolRoutes.all()) assertFalse(m.targetCommand().startsWith("legacy.executor"));
    }
    @Test void auditAndErrorsOnlyExposeStableMetadata() {
        HttpAudit audit = new HttpAudit(2); String hash = ImportCodec.sha256("secret args".getBytes(StandardCharsets.UTF_8));
        audit.record(new HttpAudit.Entry("r1", "/api/v1/tools/call", "start_craft", ToolRisk.MUTATING, 202, "RTS-AI-015", 3, hash));
        audit.record(new HttpAudit.Entry("r2", "/api/v1/status", null, ToolRisk.CONTROL, 200, "RTS-AI-002", 1, null));
        audit.record(new HttpAudit.Entry("r3", "/api/v1/health", null, ToolRisk.CONTROL, 200, "RTS-AI-002", 0, null));
        assertEquals(2, audit.records().size()); assertTrue(audit.report().contains("r3")); assertFalse(audit.report().contains("secret args"));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("bad id", "/x", null, ToolRisk.CONTROL, 200, "RTS-AI-002", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new HttpAudit.Entry("r", "/x", null, ToolRisk.CONTROL, 200, "RTS-AI-002", 1, "not-a-hash"));
        HttpApiError e = HttpApiError.auth(); assertFalse(e.responseJson("r1").contains("token")); assertTrue(e.responseJson("r1").contains("\"code\":\"RTS-AI-007\""));
        assertFalse(HttpApiError.forbidden().responseJson(null).contains("Origin")); assertTrue(LegacyToolRoutes.all().size()==30 && ModuleGrant.class != null);
        ModuleGrant grant = new ModuleGrant("ai", Set.of(ModulePermission.AI_TOOL, ModulePermission.HTTP_ROUTE, ModulePermission.SECRET_READ));
        assertTrue(grant.allows(ModulePermission.HTTP_ROUTE)); assertThrows(IllegalArgumentException.class, () -> new ModuleGrant("other", Set.of(ModulePermission.HTTP_ROUTE)));
    }
}
