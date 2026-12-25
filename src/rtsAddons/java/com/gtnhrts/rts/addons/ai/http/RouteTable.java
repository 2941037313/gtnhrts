package com.gtnhrts.rts.addons.ai.http;

import java.util.Locale;

/** Strict whitelist router. Rejects traversal/encoded dots/slashes/control/query/oversized paths before routing. */
public final class RouteTable {
    public enum Route { HEALTH, STATUS, TOOLS, REQUEST, CHAT, CALL, APPROVAL, CANCEL, LEGACY_TOOL }
    public record Match(Route route, String parameter) {}
    private RouteTable() {}
    public static Match resolve(String method, String rawPath) {
        if (method == null || rawPath == null) throw HttpApiError.badRequest();
        if (method.equals("OPTIONS")) throw HttpApiError.forbidden();
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (rawPath.length() > 256 || rawPath.contains("?") || rawPath.contains("#") || rawPath.contains("\\") || rawPath.contains("//")
                || rawPath.contains("..") || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("%00")
                || rawPath.chars().anyMatch(c -> c < 0x20 || c == 0x7f || c == '%' && !rawPath.matches(".*%[0-9A-Fa-f]{2}.*"))) throw HttpApiError.badRequest();
        if (rawPath.equals("/api/v1/health")) { require(method, "GET"); return new Match(Route.HEALTH, ""); }
        if (rawPath.equals("/api/v1/status")) { require(method, "GET"); return new Match(Route.STATUS, ""); }
        if (rawPath.equals("/api/v1/tools")) { require(method, "GET"); return new Match(Route.TOOLS, ""); }
        if (rawPath.startsWith("/api/v1/requests/")) { require(method, "GET"); return new Match(Route.REQUEST, segment(rawPath, "/api/v1/requests/")); }
        if (rawPath.equals("/api/v1/chat")) { require(method, "POST"); return new Match(Route.CHAT, ""); }
        if (rawPath.equals("/api/v1/tools/call")) { require(method, "POST"); return new Match(Route.CALL, ""); }
        if (rawPath.startsWith("/api/v1/approvals/")) { require(method, "POST"); return new Match(Route.APPROVAL, segment(rawPath, "/api/v1/approvals/")); }
        if (rawPath.equals("/api/v1/cancel")) { require(method, "POST"); return new Match(Route.CANCEL, ""); }
        if (rawPath.startsWith("/tool/")) {
            String name = segment(rawPath, "/tool/");
            if (!method.equals("GET") && !method.equals("POST")) throw HttpApiError.route(405); return new Match(Route.LEGACY_TOOL, name);
        }
        throw HttpApiError.route(404);
    }
    private static void require(String method, String expected) { if (!method.equals(expected)) throw HttpApiError.route(405); }
    private static String segment(String rawPath, String prefix) {
        String value = rawPath.substring(prefix.length()); if (!value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw HttpApiError.badRequest(); return value;
    }
    public static boolean isWrite(Route route) { return route == Route.CHAT || route == Route.CALL || route == Route.APPROVAL || route == Route.CANCEL; }
    public static boolean isPublicHealth(String method, String rawPath) { return "GET".equals(method) && "/api/v1/health".equals(rawPath); }
}
