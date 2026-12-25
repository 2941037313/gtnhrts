package com.gtnhrts.rts.autocore.recipe.favorite;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Immutable preview shown/confirmed before an explicit file export; bytes are defensively copied. */
public final class FavoriteExportPreview {

    private final FavoriteExport export;
    private final byte[] bytes;
    private final String json;

    FavoriteExportPreview(FavoriteExport export, byte[] bytes) {
        this.export = export;
        this.bytes = bytes.clone();
        this.json = new String(bytes, StandardCharsets.UTF_8);
    }

    public FavoriteExport export() {
        return export;
    }

    public List<FavoriteEntry> entries() {
        return export.entries();
    }

    public int entryCount() {
        return export.entries().size();
    }

    public String checksum() {
        return export.checksum();
    }

    public int byteLength() {
        return bytes.length;
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    public String json() {
        return json;
    }
}
