package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.Blueprint;

/** SPI implemented by every R2 blueprint reader/exporter. */
public interface BlueprintFormat {
    String id();
    com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat();
    boolean canRead();
    boolean canWrite();
    FormatResult read(byte[] bytes, FormatOptions options);
    FormatResult write(Blueprint blueprint, FormatOptions options);
}
