package com.gtnhrts.features.mining;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Locale;

/** 联机勘探存档的地址键。只看当前连接，不做域名解析，不把不同域名合并到同一 IP。 */
public final class SurveyServer {
    public static final String UNKNOWN = "mp:unknown";
    private static final int DEFAULT_PORT = 25565;

    private SurveyServer() {}

    static String key(String listed, SocketAddress remote) {
        String host = listed == null ? "" : listed.trim();
        int port = DEFAULT_PORT;
        if (host.isEmpty()) {
            if (!(remote instanceof InetSocketAddress socket)) return UNKNOWN;
            host = socket.getHostString();
            port = socket.getPort();
        } else {
            int first = host.indexOf(':');
            int split = host.startsWith("[") ? host.indexOf(']') + 1
                    : first == host.lastIndexOf(':') ? first : -1;
            if (split == 0) return UNKNOWN;
            if (split > 0 && split < host.length()) {
                if (host.charAt(split) != ':') return UNKNOWN;
                try {
                    port = Integer.parseInt(host.substring(split + 1).trim());
                } catch (NumberFormatException malformed) {
                    return UNKNOWN;
                }
                host = host.substring(0, split).trim();
            }
        }
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (host.isEmpty() || port < 1 || port > 65535) return UNKNOWN;
        if (host.indexOf(':') >= 0) host = "[" + host + "]";
        return "mp:" + host.toLowerCase(Locale.ROOT) + (port == DEFAULT_PORT ? "" : ":" + port);
    }

    /** 旧文件直接使用服务器列表里的原字符串。只在新键不存在时回读显式默认端口的记录。 */
    public static String legacy(String world) {
        if (world == null || !world.startsWith("mp:") || world.length() <= 3 || UNKNOWN.equals(world)) return null;
        String host = world.substring(3);
        return host.indexOf(':') < 0 || host.endsWith("]") ? world + ":" + DEFAULT_PORT : null;
    }
}
