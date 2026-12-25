package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;

/** Vanilla structure NBT + legacy 1.7.10 BlockState/meta reader and deterministic NBT exporter. */
public final class VanillaNbtFormat implements BlueprintFormat {
    public static final String ID = "vanilla_nbt";
    @Override public String id() { return ID; }
    @Override public com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat() {
        return com.gtnhrts.rts.api.blueprint.BlueprintFormat.VANILLA_NBT;
    }
    @Override public boolean canRead() { return true; }
    @Override public boolean canWrite() { return true; }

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
            return FormatSupport.fail(bad.limit() ? FormatSupport.limitDiagnostic("Vanilla NBT: " + bad.getMessage())
                    : FormatSupport.corruptDiagnostic("Vanilla NBT: " + bad.getMessage()));
        }
        try {
            if (root.has("palette") && root.has("blocks") && root.has("size")) return readModern(root, rawBytes, options);
            if (root.has("Blocks") && (root.has("Width") || root.has("width"))) return readLegacy(root, rawBytes, options);
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("unrecognized Vanilla structure NBT root"));
        } catch (RuntimeException bad) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla NBT decode failed: " + bad.getMessage()));
        }
    }

    private FormatResult readModern(NbtCodec.Root root, byte[] bytes, FormatOptions options) {
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        List<BlueprintIssue> issues = new ArrayList<>();
        GridPos size = pos3(root.get("size"), "size");
        if (size == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla NBT size must be three ints"));
        GridPos checked = FormatSupport.checkedSize(size.x(), size.y(), size.z(), options, "size");
        if (checked == null) return FormatSupport.fail(FormatSupport.limitDiagnostic("Vanilla NBT dimensions/cells exceed limits"));
        NbtTag paletteTag = root.get("palette");
        if (paletteTag.type() != NbtTag.Type.LIST || paletteTag.listElementType() != NbtTag.Type.COMPOUND) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla NBT palette must be compound list"));
        }
        List<NbtTag> palette = paletteTag.asList();
        if (palette.isEmpty() || palette.size() > options.limits().maxCells()) {
            return FormatSupport.fail(palette.isEmpty() ? FormatSupport.corruptDiagnostic("Vanilla NBT palette is empty")
                    : FormatSupport.limitDiagnostic("Vanilla NBT palette exceeds cell limit"));
        }
        List<PaletteEntry> entries = new ArrayList<>();
        for (NbtTag p : palette) {
            if (p.type() != NbtTag.Type.COMPOUND) return FormatSupport.fail(FormatSupport.corruptDiagnostic("palette entry must be compound"));
            Map<String, NbtTag> pc = p.asCompound();
            String name = pc.get("Name") == null ? null : NbtMapper.primitiveText(pc.get("Name"));
            NbtMapper.BlockStateText parsed = NbtMapper.parseBlockState(name);
            if (parsed == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid palette block state: " + name));
            Map<String, String> props = new LinkedHashMap<>(parsed.props());
            NbtTag propsTag = pc.get("Properties");
            if (propsTag != null && propsTag.type() == NbtTag.Type.COMPOUND) {
                for (Map.Entry<String, NbtTag> e : propsTag.asCompound().entrySet()) {
                    String text = NbtMapper.primitiveText(e.getValue());
                    if (text == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid palette property tag"));
                    props.put(e.getKey(), text);
                }
            }
            int meta = 0;
            if (pc.get("Meta") != null) {
                try { meta = pc.get("Meta").numericInt(); } catch (RuntimeException bad) { meta = 0; }
            }
            entries.add(new PaletteEntry(parsed.blockId(), meta, props));
        }
        NbtTag blocksTag = root.get("blocks");
        if (blocksTag.type() != NbtTag.Type.LIST || blocksTag.listElementType() != NbtTag.Type.COMPOUND) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla NBT blocks must be compound list"));
        }
        List<NbtTag> blocks = blocksTag.asList();
        if (blocks.size() > options.limits().maxCells()) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("Vanilla NBT blocks exceed maxCells"));
        }
        LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
        for (NbtTag block : blocks) {
            if (block.type() != NbtTag.Type.COMPOUND) return FormatSupport.fail(FormatSupport.corruptDiagnostic("block entry must be compound"));
            Map<String, NbtTag> bc = block.asCompound();
            GridPos pos = pos3(bc.get("pos"), "block pos");
            if (pos == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Vanilla block pos"));
            if (pos.x() < 0 || pos.y() < 0 || pos.z() < 0 || pos.x() >= checked.x() || pos.y() >= checked.y() || pos.z() >= checked.z()) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla block pos out of bounds: " + pos));
            }
            if (bc.get("state") == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla block missing state"));
            int state;
            try { state = bc.get("state").numericInt(); } catch (RuntimeException bad) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla block state index invalid"));
            }
            if (state < 0 || state >= entries.size()) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Vanilla block state index out of range"));
            PaletteEntry paletteEntry = entries.get(state);
            Map<String, String> config = new LinkedHashMap<>(), be = new LinkedHashMap<>();
            NbtTag nbtTag = bc.get("nbt");
            if (nbtTag != null && nbtTag.type() == NbtTag.Type.COMPOUND) {
                List<FormatDiagnostic> d1 = new ArrayList<>(), d2 = new ArrayList<>();
                config.putAll(NbtMapper.configFromNbt(nbtTag.asCompound(), pos, d1));
                be.putAll(NbtMapper.beFieldsFromNbt(nbtTag.asCompound(), pos, d2));
                diagnostics.addAll(d1); diagnostics.addAll(d2);
                // dropped diagnostics become soft issues too.
                for (FormatDiagnostic d : d1) if (d.code().equals(BlueprintIssues.WARN_BE_FIELD_DROPPED))
                    issues.add(new BlueprintIssue(d.code(), Optional.of(pos), Severity.WARNING, d.detail()));
                for (FormatDiagnostic d : d2) if (d.code().equals(BlueprintIssues.WARN_BE_FIELD_DROPPED))
                    issues.add(new BlueprintIssue(d.code(), Optional.of(pos), Severity.WARNING, d.detail()));
            }
            NbtMapper.CleanCell cleaned = NbtMapper.clean(paletteEntry.blockId, paletteEntry.meta,
                    paletteEntry.props, config, be, options, pos);
            diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
            if (cells.put(pos, cleaned.cell()) != null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("duplicate Vanilla block at " + pos));
        }
        NbtTag entities = root.get("entities");
        if (entities != null && entities.type() == NbtTag.Type.LIST && !entities.asList().isEmpty()) {
            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_ENTITIES_IGNORED, "entities_ignored", "Vanilla entities were not imported"));
            issues.add(new BlueprintIssue(BlueprintIssues.WARN_ENTITIES_IGNORED, Optional.empty(), Severity.WARNING, "entities ignored"));
        }
        FormatSupport.capDiagnostics(diagnostics, options, 256);
        return FormatSupport.readBlueprint("structure.nbt", com.gtnhrts.rts.api.blueprint.BlueprintFormat.VANILLA_NBT, 1,
                bytes, checked, cells.values(), issues, diagnostics, options);
    }

    private FormatResult readLegacy(NbtCodec.Root root, byte[] bytes, FormatOptions options) {
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        List<BlueprintIssue> issues = new ArrayList<>();
        int width = intTag(first(root, "Width", "width"), -1);
        int height = intTag(first(root, "Height", "height"), -1);
        int length = intTag(first(root, "Length", "length"), -1);
        GridPos checked = FormatSupport.checkedSize(width, height, length, options, "legacy size");
        if (checked == null) return FormatSupport.fail(FormatSupport.limitDiagnostic("legacy structure dimensions/cells exceed limits or are invalid"));
        NbtTag blocksTag = root.get("Blocks");
        if (blocksTag == null || blocksTag.type() != NbtTag.Type.BYTE_ARRAY) return FormatSupport.fail(FormatSupport.corruptDiagnostic("legacy Blocks must be a byte array"));
        byte[] blocks = blocksTag.asByteArray();
        int volume = width * height * length;
        if (blocks.length != volume) return FormatSupport.fail(FormatSupport.corruptDiagnostic("legacy Blocks length does not match volume"));
        byte[] data = new byte[volume];
        if (root.get("Data") != null) {
            if (root.get("Data").type() != NbtTag.Type.BYTE_ARRAY) return FormatSupport.fail(FormatSupport.corruptDiagnostic("legacy Data must be a byte array"));
            byte[] supplied = root.get("Data").asByteArray();
            if (supplied.length != volume) return FormatSupport.fail(FormatSupport.corruptDiagnostic("legacy Data length does not match volume"));
            data = supplied;
        }
        LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
        int index = 0;
        for (int y = 0; y < height; y++) for (int z = 0; z < length; z++) for (int x = 0; x < width; x++) {
            int id = blocks[index] & 0xff;
            int meta = data[index] & 0xff;
            index++;
            String mapped = NbtMapper.legacyBlockName(id);
            String rawId = mapped == null ? "legacy_unknown_" + id : mapped;
            GridPos local = new GridPos(x, y, z);
            NbtMapper.CleanCell cleaned = NbtMapper.clean(rawId, meta, Map.of(), Map.of(), Map.of(), options, local);
            diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
            cells.put(local, cleaned.cell());
        }
        diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_LEGACY_MIGRATED, "legacy_migrated", "legacy 1.7.10 Blocks/Data migrated"));
        issues.add(new BlueprintIssue(BlueprintIssues.WARN_LEGACY_MIGRATED, Optional.empty(), Severity.WARNING, "legacy Blocks/Data migrated"));
        if (root.has("Entities") || root.has("TileEntities")) {
            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_ENTITIES_IGNORED, "entities_ignored", "legacy entities/tile entities were not imported"));
            issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_UNAVAILABLE, Optional.empty(), Severity.WARNING, "legacy tile entities not imported; CONFIG_UNKNOWN"));
        }
        FormatSupport.capDiagnostics(diagnostics, options, 256);
        return FormatSupport.readBlueprint("legacy.nbt", com.gtnhrts.rts.api.blueprint.BlueprintFormat.VANILLA_NBT, 0,
                bytes, checked, cells.values(), issues, diagnostics, options);
    }

    @Override
    public FormatResult write(Blueprint blueprint, FormatOptions options) {
        if (blueprint == null || options == null) throw new IllegalArgumentException("blueprint/options required");
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        if (!FormatSupport.withinLimits(blueprint.size(), blueprint.cells().size(), options)) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("blueprint exceeds Vanilla NBT export limits"));
        }
        List<BlueprintCell> cells = new ArrayList<>(blueprint.cells().values());
        cells.sort(Comparator.comparingInt((BlueprintCell c) -> c.local().x())
                .thenComparingInt(c -> c.local().y()).thenComparingInt(c -> c.local().z()));
        TreeMap<String, PaletteEntry> paletteMap = new TreeMap<>();
        for (BlueprintCell cell : cells) {
            TreeMap<String, String> props = new TreeMap<>();
            for (Map.Entry<String, String> e : cell.props().entrySet())
                if (!BlueprintKeys.isForbidden(e.getKey())) props.put(e.getKey(), e.getValue());
            String name = NbtMapper.formatBlockState(cell.blockId(), props);
            String key = name + "\u0000" + cell.meta();
            paletteMap.putIfAbsent(key, new PaletteEntry(cell.blockId(), cell.meta(), props));
        }
        LinkedHashMap<String, Integer> paletteIndex = new LinkedHashMap<>();
        int index = 0;
        for (String key : paletteMap.keySet()) paletteIndex.put(key, index++);
        List<NbtTag> paletteTags = new ArrayList<>();
        for (Map.Entry<String, PaletteEntry> e : paletteMap.entrySet()) {
            PaletteEntry p = e.getValue();
            LinkedHashMap<String, NbtTag> entry = new LinkedHashMap<>();
            entry.put("Name", NbtTag.ofString(NbtMapper.formatBlockState(p.blockId, p.props)));
            if (!p.props.isEmpty()) {
                LinkedHashMap<String, NbtTag> propTags = new LinkedHashMap<>();
                for (Map.Entry<String, String> pe : p.props.entrySet()) propTags.put(pe.getKey(), NbtTag.ofString(pe.getValue()));
                entry.put("Properties", NbtTag.ofCompound(propTags));
            }
            if (p.meta != 0) entry.put("Meta", NbtTag.ofInt(p.meta));
            paletteTags.add(NbtTag.ofCompound(entry));
        }
        List<NbtTag> blockTags = new ArrayList<>();
        for (BlueprintCell cell : cells) {
            TreeMap<String, String> props = new TreeMap<>();
            for (Map.Entry<String, String> e : cell.props().entrySet())
                if (!BlueprintKeys.isForbidden(e.getKey())) props.put(e.getKey(), e.getValue());
            String key = NbtMapper.formatBlockState(cell.blockId(), props) + "\u0000" + cell.meta();
            LinkedHashMap<String, NbtTag> block = new LinkedHashMap<>();
            block.put("pos", intList(cell.local().x(), cell.local().y(), cell.local().z()));
            block.put("state", NbtTag.ofInt(paletteIndex.get(key)));
            LinkedHashMap<String, NbtTag> nbt = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : new TreeMap<>(cell.config()).entrySet()) {
                if (BlueprintKeys.isForbidden(e.getKey()) || !BlueprintKeys.isConfig(e.getKey())) {
                    diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped", "dropped field: " + e.getKey()));
                    continue;
                }
                nbt.put(e.getKey(), NbtTag.ofString(e.getValue()));
            }
            for (Map.Entry<String, String> e : new TreeMap<>(cell.beFields()).entrySet()) {
                if (BlueprintKeys.isForbidden(e.getKey()) || !BlueprintKeys.isAllowedBeField(e.getKey()) || BlueprintKeys.isConfig(e.getKey())
                        || BeFieldCodec.validationCode(e.getValue(), options.limits().maxNbtDepth()) != null) {
                    diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped", "dropped field: " + e.getKey()));
                    continue;
                }
                try { nbt.put(e.getKey(), NbtMapper.beFieldToNbt(e.getValue())); }
                catch (RuntimeException bad) {
                    diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_CONFIG_UNREADABLE, "config_unknown", "unreadable BE field: " + e.getKey()));
                }
            }
            if (!nbt.isEmpty()) block.put("nbt", NbtTag.ofCompound(nbt));
            blockTags.add(NbtTag.ofCompound(block));
        }
        LinkedHashMap<String, NbtTag> root = new LinkedHashMap<>();
        root.put("DataVersion", NbtTag.ofInt(0));
        root.put("size", intList(blueprint.size().x(), blueprint.size().y(), blueprint.size().z()));
        root.put("palette", NbtTag.ofList(NbtTag.Type.COMPOUND, paletteTags));
        root.put("blocks", NbtTag.ofList(NbtTag.Type.COMPOUND, blockTags));
        root.put("entities", NbtTag.ofList(NbtTag.Type.COMPOUND, List.of()));
        byte[] nbt = NbtCodec.encode("", root);
        if (nbt.length > options.maxUncompressedBytes()) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("Vanilla NBT export exceeds maxUncompressedBytes"));
        }
        byte[] gzip = ZipSafety.gzip(nbt);
        if (gzip.length > options.limits().maxBytes()) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("Vanilla NBT export exceeds maxBytes"));
        }
        FormatSupport.capDiagnostics(diagnostics, options, 256);
        return FormatResult.writeSuccess(gzip, diagnostics);
    }

    private record PaletteEntry(String blockId, int meta, Map<String, String> props) { }
    private static NbtTag first(NbtCodec.Root root, String a, String b) { return root.has(a) ? root.get(a) : root.get(b); }
    private static int intTag(NbtTag tag, int fallback) {
        if (tag == null) return fallback;
        try { return tag.numericInt(); } catch (RuntimeException bad) { return fallback; }
    }
    private static GridPos pos3(NbtTag tag, String label) {
        if (tag == null || tag.type() != NbtTag.Type.LIST || tag.listElementType() != NbtTag.Type.INT) return null;
        List<NbtTag> list = tag.asList();
        if (list.size() != 3) return null;
        return new GridPos(list.get(0).asInt(), list.get(1).asInt(), list.get(2).asInt());
    }
    private static NbtTag intList(int a, int b, int c) {
        return NbtTag.ofList(NbtTag.Type.INT, List.of(NbtTag.ofInt(a), NbtTag.ofInt(b), NbtTag.ofInt(c)));
    }
}
