package com.gtnhrts.rts.core.store;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;

public interface StoreBatch {

    <T> void put(DataKey key, Codec<T> codec, T value, String expectedChecksum);

    BatchResult commit();

    void cancel();

    record BatchResult(String changeSetId, int appliedCount) {}
}
