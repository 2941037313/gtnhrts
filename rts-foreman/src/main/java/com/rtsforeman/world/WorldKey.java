package com.rtsforeman.world;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

/**
 * 世界键（存档 / 服务器）解析：与 gtnhrts {@code StorageCacheStore.resolveCurrentWorldKey}（L31–50）及其
 * sanitize（L52–90）完全同算法。
 *
 * <p>必须逐字节一致：账本文件名是 {@code config/rtsforeman/stations-<worldKey>.json}
 * （例如 {@code stations-sp_______1__1d6c6837.json}），算法变了旧账本就找不到了。</p>
 */
public final class WorldKey {

    private WorldKey() {}

    public static String resolveCurrentWorldKey(Minecraft mc) {
        if (mc == null) return "unknown";
        if (mc.isIntegratedServerRunning() && mc.getIntegratedServer() != null) {
            String folder = mc.getIntegratedServer().getFolderName();
            if (folder != null && !folder.isEmpty()) {
                return "sp_" + sanitize(folder);
            }
        }
        ServerData sd = mc.func_147104_D();
        if (sd != null && sd.serverIP != null && !sd.serverIP.isEmpty()) {
            return "mp_" + sanitize(sd.serverIP);
        }
        if (mc.theWorld != null && mc.theWorld.getWorldInfo() != null) {
            String wn = mc.theWorld.getWorldInfo().getWorldName();
            if (wn != null && !wn.isEmpty()) {
                return "local_" + sanitize(wn);
            }
        }
        return "local_default";
    }

    private static String sanitize(String raw) {
        return sanitizeWorldKeyComponent(raw);
    }

    /** 非 ASCII 字符被替换为下划线时追加确定性 8 位 FNV-1a 哈希后缀（中文存档名不撞车）。 */
    public static String sanitizeWorldKeyComponent(String raw) {
        if (raw == null || raw.isEmpty()) return "default";
        StringBuilder sb = new StringBuilder(raw.length());
        boolean hadReplacedChar = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
                hadReplacedChar = true;
            }
        }
        if (!hadReplacedChar) {
            String res = sb.toString();
            return res.length() > 64 ? res.substring(0, 64) : res;
        }
        int hash = 0x811c9dc5;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            hash ^= (c & 0xFF);
            hash *= 0x01000193;
            hash ^= ((c >>> 8) & 0xFF);
            hash *= 0x01000193;
        }
        String suffix = String.format("_%08x", hash);
        int maxStem = Math.max(1, 64 - suffix.length());
        String stem = sb.length() > maxStem ? sb.substring(0, maxStem) : sb.toString();
        return stem + suffix;
    }
}
