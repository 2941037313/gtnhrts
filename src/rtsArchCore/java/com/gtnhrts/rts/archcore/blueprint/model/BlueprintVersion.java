package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.BlueprintFormat;
import java.util.Objects;

/** Pure format/version read/write matrix; no parser or serializer is implemented here. */
public final class BlueprintVersion {
    public enum Compatibility { READ_WRITE, READ_ONLY, UNSUPPORTED, TOO_NEW }
    public record Check(BlueprintFormat format, int version, Compatibility compatibility, boolean readable, boolean writable, String code) {
        public Check { Objects.requireNonNull(format); Objects.requireNonNull(compatibility); }
        public boolean valid() { return code == null && readable; }
    }
    private BlueprintVersion() { }
    public static Check classify(BlueprintFormat format, int version) {
        if (format == null) return new Check(BlueprintFormat.R2_JSON, version, Compatibility.UNSUPPORTED, false, false, BlueprintIssues.FORMAT_UNSUPPORTED);
        return switch (format) {
            case R2_JSON -> result(format, version, version == 1, version == 1, 1, 1);
            case VANILLA_NBT -> result(format, version, version == 0 || version == 1, version == 1, 0, 1);
            case SPONGE_SCHEM -> result(format, version, version == 2 || version == 3, false, 2, 3);
            case LITEMATIC -> result(format, version, version >= 4 && version <= 6, false, 4, 6);
            case BUILDING_GADGETS_JSON -> result(format, version, version == 0 || version == 1, false, 0, 1);
        };
    }
    private static Check result(BlueprintFormat f, int v, boolean readable, boolean writable, int min, int max) {
        if (v > max) return new Check(f, v, Compatibility.TOO_NEW, false, false, BlueprintIssues.FORMAT_TOO_NEW);
        if (v < min) return new Check(f, v, Compatibility.UNSUPPORTED, false, false, BlueprintIssues.FORMAT_UNSUPPORTED);
        return new Check(f, v, readable && writable ? Compatibility.READ_WRITE : Compatibility.READ_ONLY, readable, writable, null);
    }
    public static boolean canRead(BlueprintFormat format, int version) { return classify(format, version).readable(); }
    public static boolean canWrite(BlueprintFormat format, int version) { return classify(format, version).writable(); }
    public static String code(BlueprintFormat format, int version) { return classify(format, version).code(); }
    public static int currentWriteVersion(BlueprintFormat format) {
        if (format == null) throw new IllegalArgumentException("format");
        return switch (format) { case R2_JSON, VANILLA_NBT -> 1; default -> throw new IllegalArgumentException("format is import-only"); };
    }
}
