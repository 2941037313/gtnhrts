package com.rtsforeman.legacy.craftorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * 合成树工单包内的小工具（空安全 JSON 读取 / 字符串拼接）。仅包内使用。
 */
final class CraftOrderUtil {
    private CraftOrderUtil() {}

    static String str(JsonObject o, String key, String def) {
        if (o == null || key == null) return def;
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
            return e.getAsString();
        } catch (Throwable ignored) {
            return def;
        }
    }

    static int integer(JsonObject o, String key, int def) {
        if (o == null || key == null) return def;
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
            return e.getAsInt();
        } catch (Throwable ignored) {
            return def;
        }
    }

    static boolean bool(JsonObject o, String key, boolean def) {
        if (o == null || key == null) return def;
        try {
            JsonElement e = o.get(key);
            if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
            return e.getAsBoolean();
        } catch (Throwable ignored) {
            return def;
        }
    }

    static JsonObject obj(JsonObject o, String key) {
        if (o == null || key == null) return null;
        try {
            JsonElement e = o.get(key);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static JsonArray arr(JsonObject o, String key) {
        if (o == null || key == null) return null;
        try {
            JsonElement e = o.get(key);
            return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回第一个非 null / 非空白的字符串；都为空白时返回 ""。 */
    static String firstNonEmpty(String... values) {
        if (values != null) {
            for (String v : values) {
                if (v != null && !v.trim().isEmpty()) return v;
            }
        }
        return "";
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    /** 异常一句话摘要（给 detail / lastError 用，不抛异常）。 */
    static String brief(Throwable t) {
        if (t == null) return "unknown";
        String msg = "";
        try {
            msg = t.getMessage();
        } catch (Throwable ignored) {
        }
        String s = t.getClass().getSimpleName() + (msg == null || msg.isEmpty() ? "" : ": " + msg);
        return oneLine(s, 300);
    }

    static String oneLine(String s, int max) {
        if (s == null) return "";
        String out = s.replace('\n', ' ').replace('\r', ' ').replace('§', ' ').trim();
        if (max > 0 && out.length() > max) out = out.substring(0, Math.max(0, max - 1)) + "…";
        return out;
    }
}
