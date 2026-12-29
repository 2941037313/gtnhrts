package com.gtnhrts.compat;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

/** 手动打开终端时优先相信窗口实际绑定的位置。玩家转身或快捷键开窗会改变准星指向。 */
final class Ae2TerminalLocation {
    private Ae2TerminalLocation() {}

    static BlockPos3 resolve(BlockPos3 attached, boolean handheld, BlockPos3 lookedAt, boolean linkedWireless) {
        if (handheld) return WorldStation.AE2_WIRELESS_POS;
        if (attached != null) return attached;
        if (lookedAt != null) return lookedAt;
        // 尚未同步终端位置时不能凭空创建无线库存，否则下次取料会找不到无线终端。
        return linkedWireless ? WorldStation.AE2_WIRELESS_POS : null;
    }
}
