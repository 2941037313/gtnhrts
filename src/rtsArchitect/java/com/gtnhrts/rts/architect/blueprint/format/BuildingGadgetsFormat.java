package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Read-only Building Gadgets JSON adapter covering legacy row-major and new positioned templates. */
public final class BuildingGadgetsFormat implements BlueprintFormat {
    public static final String ID = "building_gadgets_json";
    @Override public String id() { return ID; }
    @Override public com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat() {
        return com.gtnhrts.rts.api.blueprint.BlueprintFormat.BUILDING_GADGETS_JSON;
    }
    @Override public boolean canRead() { return true; }
    @Override public boolean canWrite() { return false; }

    @Override
    public FormatResult read(byte[] rawBytes, FormatOptions options) {
        if (rawBytes == null || options == null) throw new IllegalArgumentException("bytes/options required");
        if (rawBytes.length > options.maxUncompressedBytes()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Building Gadgets JSON exceeds maxUncompressedBytes"));
        try {
            String text;
            try {
                CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
                text = decoder.decode(ByteBuffer.wrap(rawBytes)).toString();
            } catch (CharacterCodingException bad) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets JSON is not valid UTF-8"));
            }
            Object parsed = JsonSupport.parse(text, options.limits().maxNbtDepth(), options.limits().maxBytes());
            if (!(parsed instanceof Map<?, ?>)) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets root must be an object"));
            Map<String, Object> root = JsonSupport.object(parsed);
            int version = root.containsKey("version") ? JsonSupport.objectInt(root, "version") : 0;
            if (version > 1) return FormatSupport.fail(FormatSupport.tooNewDiagnostic("Building Gadgets JSON version " + version + " is newer than supported"));
            if (version < 0) return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Building Gadgets JSON version unsupported"));
            int width, height, length;
            if (root.get("size") != null) {
                List<Object> sizeList = list(root.get("size"), "size");
                if (sizeList.size() != 3) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets size must have three integers"));
                width = JsonSupport.integer(sizeList.get(0), "size[0]");
                height = JsonSupport.integer(sizeList.get(1), "size[1]");
                length = JsonSupport.integer(sizeList.get(2), "size[2]");
            } else {
                if (!root.containsKey("width") || !root.containsKey("height") || !root.containsKey("length"))
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets template missing size/width/height/length"));
                width = JsonSupport.objectInt(root, "width");
                height = JsonSupport.objectInt(root, "height");
                length = JsonSupport.objectInt(root, "length");
            }
            if (width <= 0 || height <= 0 || length <= 0) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets dimensions must be positive"));
            GridPos size = FormatSupport.checkedSize(width, height, length, options, "Building Gadgets size");
            if (size == null) return FormatSupport.fail(FormatSupport.limitDiagnostic("Building Gadgets dimensions/cells exceed limits"));
            if (!(root.get("blocks") instanceof List<?> rawBlocksObj)) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets template missing blocks array"));
            }
            List<Object> rawBlocks = JsonSupport.array(rawBlocksObj);
            if (rawBlocks.size() > options.limits().maxCells()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Building Gadgets blocks exceed maxCells"));
            List<FormatDiagnostic> diagnostics = new ArrayList<>();
            List<BlueprintIssue> issues = new ArrayList<>();
            LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
            long volume = (long) width * height * length;
            boolean rowMajorStrings = !rawBlocks.isEmpty() && rawBlocks.get(0) instanceof String;
            if (rowMajorStrings) {
                if (rawBlocks.size() != volume) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets row-major block array length must equal volume"));
                int index = 0;
                for (int y = 0; y < height; y++) for (int z = 0; z < length; z++) for (int x = 0; x < width; x++) {
                    Object entry = rawBlocks.get(index++);
                    if (!(entry instanceof String stateText)) return FormatSupport.fail(FormatSupport.corruptDiagnostic("mixed Building Gadgets block encodings"));
                    GridPos local = new GridPos(x, y, z);
                    NbtMapper.BlockStateText state = NbtMapper.parseBlockState(stateText);
                    if (state == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Building Gadgets block state"));
                    NbtMapper.CleanCell cleaned = NbtMapper.clean(state.blockId(), 0, state.props(), Map.of(), Map.of(), options, local);
                    diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
                    cells.put(local, cleaned.cell());
                }
            } else {
                for (Object rawBlock : rawBlocks) {
                    if (!(rawBlock instanceof Map<?, ?>)) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets block entry must be an object"));
                    Map<String, Object> block = JsonSupport.object(rawBlock);
                    GridPos local;
                    if (block.get("pos") != null) {
                        if (block.get("pos") instanceof List<?> posList) {
                            List<Object> p = JsonSupport.array(posList);
                            if (p.size() != 3) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets pos must have three ints"));
                            local = new GridPos(JsonSupport.integer(p.get(0), "pos[0]"), JsonSupport.integer(p.get(1), "pos[1]"),
                                    JsonSupport.integer(p.get(2), "pos[2]"));
                        } else if (block.get("pos") instanceof Map<?, ?> posMap) {
                            Map<String, Object> p = JsonSupport.object(posMap);
                            local = new GridPos(JsonSupport.objectInt(p, "x"), JsonSupport.objectInt(p, "y"), JsonSupport.objectInt(p, "z"));
                        } else return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Building Gadgets pos"));
                    } else if (block.get("x") != null) {
                        local = new GridPos(JsonSupport.objectInt(block, "x"), JsonSupport.objectInt(block, "y"), JsonSupport.objectInt(block, "z"));
                    } else return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets block missing pos"));
                    if (local.x() < 0 || local.y() < 0 || local.z() < 0 || local.x() >= width || local.y() >= height || local.z() >= length) {
                        return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets block pos out of bounds"));
                    }
                    String stateText = JsonSupport.string(block, "state");
                    if (stateText == null) stateText = JsonSupport.string(block, "block");
                    if (stateText == null) stateText = JsonSupport.string(block, "blockState");
                    NbtMapper.BlockStateText state = NbtMapper.parseBlockState(stateText);
                    if (state == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets block missing valid state"));
                    int meta = block.containsKey("meta") ? JsonSupport.objectInt(block, "meta") : 0;
                    NbtMapper.CleanCell cleaned = NbtMapper.clean(state.blockId(), meta, state.props(), Map.of(), Map.of(), options, local);
                    diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
                    if (cells.put(local, cleaned.cell()) != null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("duplicate Building Gadgets block at " + local));
                }
            }
            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_UNAVAILABLE, "config_unknown",
                    "Building Gadgets JSON has no block entity config; CONFIG_UNKNOWN"));
            issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_UNAVAILABLE, Optional.empty(), Severity.WARNING,
                    "block entity config unknown"));
            FormatSupport.capDiagnostics(diagnostics, options, 256);
            return FormatSupport.readBlueprint("template.json", com.gtnhrts.rts.api.blueprint.BlueprintFormat.BUILDING_GADGETS_JSON,
                    version, rawBytes, size, cells.values(), issues, diagnostics, options);
        } catch (JsonSupport.JsonException bad) {
            return FormatSupport.fail(bad.limit() ? FormatSupport.limitDiagnostic("Building Gadgets JSON: " + bad.getMessage())
                    : FormatSupport.corruptDiagnostic("Building Gadgets JSON: " + bad.getMessage()));
        } catch (RuntimeException bad) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Building Gadgets decode failed: " + bad.getMessage()));
        }
    }

    @Override
    public FormatResult write(Blueprint blueprint, FormatOptions options) {
        return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Building Gadgets JSON export is not supported (import-only)"));
    }
    private static List<Object> list(Object value, String label) {
        if (!(value instanceof List<?> raw)) throw new JsonSupport.JsonException(label + " must be an array", false);
        return JsonSupport.array(raw);
    }
}
