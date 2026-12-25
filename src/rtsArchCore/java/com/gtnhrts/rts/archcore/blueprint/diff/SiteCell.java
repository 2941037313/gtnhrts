package com.gtnhrts.rts.archcore.blueprint.diff;

import java.util.Map;
import java.util.Objects;

/**
 * Read-only site observation. config is the adapter's comparable machine configuration/direction
 * snapshot (including any BE data it needs); this package never interprets NBT.
 */
public record SiteCell(SiteStatus status, String blockId, int meta, Map<String,String> props,
        Map<String,String> config, boolean air, boolean replaceable, boolean inventoryDevice) {
    public SiteCell {
        Objects.requireNonNull(status); blockId = blockId == null ? "" : blockId;
        props = Map.copyOf(Objects.requireNonNull(props)); config = Map.copyOf(Objects.requireNonNull(config));
    }
    public static SiteCell emptyAir() { return new SiteCell(SiteStatus.AIR,"minecraft:air",0,Map.of(),Map.of(),true,false,false); }
    public static SiteCell present(String blockId,int meta,Map<String,String> props,Map<String,String> config,boolean replaceable,boolean inventoryDevice) {
        return new SiteCell(SiteStatus.PRESENT,blockId,meta,props,config,false,replaceable,inventoryDevice);
    }
    public static SiteCell replaceable(String blockId) { return new SiteCell(SiteStatus.PRESENT,blockId,0,Map.of(),Map.of(),false,true,false); }
    public static SiteCell of(SiteStatus status) { return new SiteCell(status,"",0,Map.of(),Map.of(),false,false,false); }
}
