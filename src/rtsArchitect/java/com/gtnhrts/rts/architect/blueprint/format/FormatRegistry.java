package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Built-in format registry with byte-sniffing dispatch; no filesystem access or overwrite API. */
public final class FormatRegistry {
    private final List<BlueprintFormat> formats;
    private final Map<String, BlueprintFormat> byId;
    private final Map<com.gtnhrts.rts.api.blueprint.BlueprintFormat, BlueprintFormat> byApi;
    public FormatRegistry() {
        List<BlueprintFormat> list = List.of(new R2JsonFormat(), new VanillaNbtFormat(),
                new SpongeSchematicFormat(), new LitematicFormat(), new BuildingGadgetsFormat());
        LinkedHashMap<String, BlueprintFormat> ids = new LinkedHashMap<>();
        EnumMap<com.gtnhrts.rts.api.blueprint.BlueprintFormat, BlueprintFormat> apis =
                new EnumMap<>(com.gtnhrts.rts.api.blueprint.BlueprintFormat.class);
        for (BlueprintFormat format : list) {
            ids.put(format.id(), format);
            apis.put(format.apiFormat(), format);
        }
        this.formats = list;
        this.byId = Collections.unmodifiableMap(ids);
        this.byApi = Collections.unmodifiableMap(apis);
    }
    public List<BlueprintFormat> formats() { return formats; }
    public Optional<BlueprintFormat> byId(String id) { return Optional.ofNullable(byId.get(id)); }
    public Optional<BlueprintFormat> byApiFormat(com.gtnhrts.rts.api.blueprint.BlueprintFormat format) {
        return Optional.ofNullable(byApi.get(format));
    }

    public FormatResult read(byte[] bytes, String fileName, FormatOptions options) {
        if (bytes == null || options == null) throw new IllegalArgumentException("bytes/options required");
        if (bytes.length > options.limits().maxBytes()) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("input exceeds BlueprintLimits.maxBytes"));
        }
        try {
            byte[] payload = ZipSafety.isZip(bytes) ? ZipSafety.extractSinglePayload(bytes, options) : bytes;
            return dispatch(payload, fileName, options);
        } catch (ZipSafety.ZipProblem problem) {
            return FormatSupport.fail(problem.diagnostic());
        }
    }
    private FormatResult dispatch(byte[] bytes, String fileName, FormatOptions options) {
        boolean gzip = ZipSafety.isGzip(bytes);
        byte[] deformed;
        try { deformed = gzip ? ZipSafety.gunzip(bytes, options) : bytes; }
        catch (ZipSafety.ZipProblem problem) { return FormatSupport.fail(problem.diagnostic()); }
        int first = firstNonWhitespace(deformed);
        if (first == '{') {
            String text = new String(deformed, StandardCharsets.UTF_8);
            if (text.contains("\"blueprintId\"") && text.contains("\"cells\"")) {
                return new R2JsonFormat().read(bytes, options);
            }
            return new BuildingGadgetsFormat().read(bytes, options);
        }
        if (gzip || first == 10) {
            try {
                NbtCodec.Root root = NbtCodec.decode(deformed, options.limits().maxNbtDepth(),
                        (int) Math.min(Integer.MAX_VALUE, options.maxUncompressedBytes()),
                        Math.max(1024, options.limits().maxBytes()));
                if ("Schematic".equals(root.name()) || (root.has("Version") && (root.has("Palette") || root.has("Blocks")))) {
                    return new SpongeSchematicFormat().read(bytes, options);
                }
                if (root.has("Regions") || root.has("Metadata") || "Litematic".equals(root.name())) {
                    return new LitematicFormat().read(bytes, options);
                }
                return new VanillaNbtFormat().read(bytes, options);
            } catch (NbtCodec.NbtException bad) {
                return FormatSupport.fail(bad.limit() ? FormatSupport.limitDiagnostic("sniff NBT: " + bad.getMessage())
                        : FormatSupport.corruptDiagnostic("sniff NBT: " + bad.getMessage()));
            }
        }
        return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("unrecognized or unsupported blueprint format"));
    }
    private static int firstNonWhitespace(byte[] bytes) {
        for (byte b : bytes) {
            int c = b & 0xff;
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') continue;
            return c;
        }
        return -1;
    }
    public FormatResult write(Blueprint blueprint, com.gtnhrts.rts.api.blueprint.BlueprintFormat target, FormatOptions options) {
        if (blueprint == null || target == null || options == null) throw new IllegalArgumentException("blueprint/target/options required");
        BlueprintFormat format = byApi.get(target);
        if (format == null || !format.canWrite()) {
            return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("target format is not writable: " + target));
        }
        return format.write(blueprint, options);
    }
}
