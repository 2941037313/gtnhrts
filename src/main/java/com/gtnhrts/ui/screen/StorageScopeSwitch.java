package com.gtnhrts.ui.screen;

import java.util.function.Predicate;

/** 关闭确认框绑定打开时的世界实例与维度，重连同一服务器也必须重新确认。 */
record StorageScopeSwitch(Object session, String worldId, boolean enabled, boolean busy) {
    static final StorageScopeSwitch UNAVAILABLE = new StorageScopeSwitch(null, "", false, false);

    enum Result { UNAVAILABLE, STALE, BUSY, CONFIRM, ENABLED, DISABLED, FAILED }

    boolean available() {
        return session != null && !worldId.isEmpty();
    }

    Result change(StorageScopeSwitch live, boolean desired, boolean confirmed, Predicate<Boolean> save) {
        if (!available() || !live.available()) return Result.UNAVAILABLE;
        if (session != live.session || !worldId.equals(live.worldId) || enabled != live.enabled || desired == enabled) {
            return Result.STALE;
        }
        if (busy || live.busy) return Result.BUSY;
        if (!desired && !confirmed) return Result.CONFIRM;
        if (!save.test(desired)) return Result.FAILED;
        return desired ? Result.ENABLED : Result.DISABLED;
    }
}
