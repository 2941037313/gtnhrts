package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.world.WorldPos;
import java.util.Objects;

/** Read-only request-table identity: stable storage id, world position and table type. */
public record LpRequestTableRef(StorageId storageId, WorldPos pos, String tableType) {

    public LpRequestTableRef {
        Objects.requireNonNull(storageId, "storageId");
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(tableType, "tableType");
        if (tableType.isEmpty() || tableType.length() > 128
                || tableType.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) {
            throw new IllegalArgumentException("invalid tableType");
        }
    }

    public static StorageId storageIdFor(WorldPos pos, String tableType) {
        Objects.requireNonNull(pos, "pos");
        Objects.requireNonNull(tableType, "tableType");
        if (tableType.isEmpty() || tableType.length() > 128) {
            throw new IllegalArgumentException("invalid tableType");
        }
        return new StorageId("lp.request_table:" + pos.dimension() + ":" + pos.pos().x() + ","
                + pos.pos().y() + "," + pos.pos().z() + ":" + tableType.length() + ":" + tableType);
    }

    public static LpRequestTableRef of(WorldPos pos, String tableType) {
        return new LpRequestTableRef(storageIdFor(pos, tableType), pos, tableType);
    }
}
