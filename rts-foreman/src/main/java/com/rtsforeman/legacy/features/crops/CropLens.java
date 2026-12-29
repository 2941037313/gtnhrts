package com.rtsforeman.legacy.features.crops;

import com.rtsforeman.legacy.world.BlockPos3;
import java.util.HashMap;
import java.util.Map;

/** 每株最多连续检查两次，避免网络延迟或保护区导致反复发送透镜聊天消息。 */
final class CropLens {
    private final Map<BlockPos3, Long> retryAfter = new HashMap<>();
    private long nextFetch;
    private boolean warned;

    void reset() {
        retryAfter.clear();
        nextFetch = 0;
        warned = false;
    }

    boolean canFetch(long now) {
        if (now < nextFetch) return false;
        nextFetch = now + 30000L;
        return true;
    }

    boolean shouldWarn() {
        if (warned) return false;
        warned = true;
        return true;
    }

    void clear(BlockPos3 pos) {
        retryAfter.remove(pos);
    }

    boolean tryInspect(BlockPos3 pos, long now) {
        Long until = retryAfter.get(pos);
        if (until != null && now < until) return false;
        // 第一次等待一次同步；第二次仍未鉴定则先处理别的地块。
        boolean retry = until != null && now - until < 5000L;
        retryAfter.put(pos, now + (retry ? 30000L : 450L));
        return true;
    }
}
