package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;

/** Read-only Sponge schematic v2/v3 adapter (gzip NBT + palette/VarInt block data). */
public final class SpongeSchematicFormat implements BlueprintFormat {
    public static final String ID = "sponge_schematic";
    @Override public String id() { return ID; }
    @Override public com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat() {
        return com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM;
    }
    @Override public boolean canRead() { return true; }
    @Override public boolean canWrite() { return false; }

    @Override
    public FormatResult read(byte[] rawBytes, FormatOptions options) {
        if (rawBytes == null || options == null) throw new IllegalArgumentException("bytes/options required");
        byte[] bytes;
        try { bytes = ZipSafety.unwrapGzipIfNeeded(rawBytes, options); }
        catch (ZipSafety.ZipProblem problem) { return FormatSupport.fail(problem.diagnostic()); }
        NbtCodec.Root root;
        try {
            root = NbtCodec.decode(bytes, options.limits().maxNbtDepth(),
                    (int) Math.min(Integer.MAX_VALUE, options.maxUncompressedBytes()),
                    Math.max(1024, options.limits().maxBytes()));
        } catch (NbtCodec.NbtException bad) {
            return FormatSupport.fail(bad.limit() ? FormatSupport.limitDiagnostic("Sponge NBT: " + bad.getMessage())
                    : FormatSupport.corruptDiagnostic("Sponge NBT: " + bad.getMessage()));
        }
        try {
            NbtTag versionTag = root.get("Version");
            if (versionTag == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge schematic missing Version"));
            int version = versionTag.numericInt();
            if (version > 3) return FormatSupport.fail(FormatSupport.tooNewDiagnostic("Sponge schematic version " + version + " is newer than supported"));
            if (version < 2) return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Sponge schematic version " + version + " unsupported"));
            int width = sizeInt(root.get("Width"), "Width");
            int height = sizeInt(root.get("Height"), "Height");
            int length = sizeInt(root.get("Length"), "Length");
            if (width <= 0 || height <= 0 || length <= 0) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge schematic dimensions must be positive"));
            GridPos size = FormatSupport.checkedSize(width, height, length, options, "Sponge size");
            if (size == null) return FormatSupport.fail(FormatSupport.limitDiagnostic("Sponge schematic dimensions/cells exceed limits"));
            NbtTag paletteTag;
            NbtTag dataTag;
            if (version == 2) {
                paletteTag = root.get("Palette"); dataTag = root.get("BlockData");
            } else {
                NbtTag blocks = root.get("Blocks");
                if (blocks == null || blocks.type() != NbtTag.Type.COMPOUND) {
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge v3 missing Blocks compound"));
                }
                paletteTag = blocks.asCompound().get("Palette"); dataTag = blocks.asCompound().get("Data");
            }
            if (paletteTag == null || paletteTag.type() != NbtTag.Type.COMPOUND) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge schematic missing Palette"));
            }
            if (dataTag == null || dataTag.type() != NbtTag.Type.BYTE_ARRAY) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge schematic missing block data"));
            }
            Map<Integer, NbtMapper.BlockStateText> palette = new LinkedHashMap<>();
            for (Map.Entry<String, NbtTag> entry : paletteTag.asCompound().entrySet()) {
                NbtMapper.BlockStateText state = NbtMapper.parseBlockState(entry.getKey());
                if (state == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Sponge palette state: " + entry.getKey()));
                int id;
                try { id = entry.getValue().numericInt(); } catch (RuntimeException bad) {
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge palette id must be numeric"));
                }
                if (id < 0 || palette.put(id, state) != null) {
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("duplicate or negative Sponge palette id"));
                }
            }
            byte[] data = dataTag.asByteArray();
            long volume = (long) width * height * length;
            if (volume > options.limits().maxCells()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Sponge volume exceeds maxCells"));
            List<FormatDiagnostic> diagnostics = new ArrayList<>();
            List<BlueprintIssue> issues = new ArrayList<>();
            LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
            int cursor = 0;
            for (int y = 0; y < height; y++) for (int z = 0; z < length; z++) for (int x = 0; x < width; x++) {
                VarIntResult var = readVarInt(data, cursor);
                if (var == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("truncated or oversized Sponge VarInt"));
                cursor = var.next;
                NbtMapper.BlockStateText state = palette.get(var.value);
                if (state == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge palette id not found: " + var.value));
                GridPos local = new GridPos(x, y, z);
                NbtMapper.CleanCell cleaned = NbtMapper.clean(state.blockId(), 0, state.props(), Map.of(), Map.of(), options, local);
                diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
                cells.put(local, cleaned.cell());
            }
            if (cursor != data.length) return FormatSupport.fail(FormatSupport.corruptDiagnostic("trailing bytes in Sponge block data"));
            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_UNAVAILABLE, "config_unknown",
                    "Sponge schematic has no block entity config; CONFIG_UNKNOWN"));
            issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_UNAVAILABLE, Optional.empty(), Severity.WARNING,
                    "block entity config unknown"));
            FormatSupport.capDiagnostics(diagnostics, options, 256);
            return FormatSupport.readBlueprint("schematic.schem", com.gtnhrts.rts.api.blueprint.BlueprintFormat.SPONGE_SCHEM,
                    version, rawBytes, size, cells.values(), issues, diagnostics, options);
        } catch (RuntimeException bad) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Sponge schematic decode failed: " + bad.getMessage()));
        }
    }

    @Override
    public FormatResult write(Blueprint blueprint, FormatOptions options) {
        return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Sponge schematic export is not supported (import-only)"));
    }

    private record VarIntResult(int value, int next) { }
    private static VarIntResult readVarInt(byte[] data, int start) {
        int value = 0, pos = start;
        for (int i = 0; i < 5; i++) {
            if (pos >= data.length) return null;
            int b = data[pos++] & 0xff;
            value |= (b & 0x7f) << (7 * i);
            if ((b & 0x80) == 0) return new VarIntResult(value, pos);
        }
        return null;
    }
    private static int sizeInt(NbtTag tag, String label) {
        if (tag == null) throw new IllegalArgumentException("missing " + label);
        return tag.numericInt();
    }
}
