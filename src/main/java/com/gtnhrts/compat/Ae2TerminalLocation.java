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

    private record Link(String key) {
        @Override public String toString() { return "AE2 wireless link"; }
    }
}
