package com.gtnhrts.compat;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

/** 准星和持有物品都无法证明窗口来源。无线窗口还须能从同一网络再次打开。 */
final class Ae2TerminalLocation {
    private Ae2TerminalLocation() {}

    static BlockPos3 resolve(BlockPos3 attached, Object openedLink, Object selectedLink) {
        if (attached != null) return attached;
        return openedLink != null && openedLink.equals(selectedLink) ? WorldStation.AE2_WIRELESS_POS : null;
    }

    static Object link(String key) {
        return key == null || key.isEmpty() ? null : new Link(key);
    }

    /** 本地缓存只比较终端是否仍绑定到同一个网络，不保存连接键。 */
    static String cacheTag(Object identity) {
        if (!(identity instanceof Link link)) return "";
        try {
            byte[] bytes = link.key.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            return "";
        }
    }

    private record Link(String key) {
        @Override public String toString() { return "AE2 wireless link"; }
    }
}
