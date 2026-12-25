package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;

/** Read-only Litematic v4-v6 adapter with multi-region merge and bit-packed palette states. */
public final class LitematicFormat implements BlueprintFormat {
    public static final String ID = "litematic";
    @Override public String id() { return ID; }
    @Override public com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat() {
        return com.gtnhrts.rts.api.blueprint.BlueprintFormat.LITEMATIC;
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
            return FormatSupport.fail(bad.limit() ? FormatSupport.limitDiagnostic("Litematic NBT: " + bad.getMessage())
                    : FormatSupport.corruptDiagnostic("Litematic NBT: " + bad.getMessage()));
        }
        try {
            NbtTag versionTag = root.get("Version");
            if (versionTag == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic missing Version"));
            int version = versionTag.numericInt();
            if (version > 6) return FormatSupport.fail(FormatSupport.tooNewDiagnostic("Litematic version " + version + " is newer than supported"));
            if (version < 4) return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Litematic version " + version + " unsupported"));
            NbtTag regionsTag = root.get("Regions");
            if (regionsTag == null || regionsTag.type() != NbtTag.Type.COMPOUND) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic missing Regions compound"));
            }
            Map<String, NbtTag> regions = regionsTag.asCompound();
            if (regions.isEmpty()) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic has no regions"));
            if (regions.size() > options.maxRegions()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Litematic region count exceeds maxRegions"));
            TreeMap<String, NbtTag> sortedRegions = new TreeMap<>(regions);
            List<RegionInfo> parsed = new ArrayList<>();
            long totalVolume = 0L;
            long minX = Long.MAX_VALUE, minY = Long.MAX_VALUE, minZ = Long.MAX_VALUE;
            long maxX = Long.MIN_VALUE, maxY = Long.MIN_VALUE, maxZ = Long.MIN_VALUE;
            for (Map.Entry<String, NbtTag> re : sortedRegions.entrySet()) {
                if (re.getValue() == null || re.getValue().type() != NbtTag.Type.COMPOUND)
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic region must be compound"));
                Map<String, NbtTag> rc = re.getValue().asCompound();
                GridPos pos = vec3(rc.get("Position"), "Position");
                GridPos rawSize = vec3(rc.get("Size"), "Size");
                if (pos == null || rawSize == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic region missing Position/Size"));
                int width = Math.abs(rawSize.x()), height = Math.abs(rawSize.y()), length = Math.abs(rawSize.z());
                if (width <= 0 || height <= 0 || length <= 0) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic region has zero size"));
                if (width > options.limits().maxDimension() || height > options.limits().maxDimension() || length > options.limits().maxDimension())
                    return FormatSupport.fail(FormatSupport.limitDiagnostic("Litematic region dimension exceeds maxDimension"));
                long volume = (long) width * height * length;
                totalVolume += volume;
                if (totalVolume > options.limits().maxCells()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Litematic total volume exceeds maxCells"));
                int originX = pos.x() + Math.min(0, rawSize.x());
                int originY = pos.y() + Math.min(0, rawSize.y());
                int originZ = pos.z() + Math.min(0, rawSize.z());
                minX = Math.min(minX, originX); minY = Math.min(minY, originY); minZ = Math.min(minZ, originZ);
                maxX = Math.max(maxX, (long) originX + width); maxY = Math.max(maxY, (long) originY + height); maxZ = Math.max(maxZ, (long) originZ + length);
                List<NbtMapper.BlockStateText> palette = new ArrayList<>();
                NbtTag paletteTag = rc.get("BlockStatePalette");
                if (paletteTag == null || paletteTag.type() != NbtTag.Type.LIST || paletteTag.listElementType() != NbtTag.Type.COMPOUND)
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic region missing BlockStatePalette"));
                for (NbtTag p : paletteTag.asList()) {
                    if (p.type() != NbtTag.Type.COMPOUND) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic palette entry must be compound"));
                    Map<String, NbtTag> pc = p.asCompound();
                    String name = pc.get("Name") == null ? null : NbtMapper.primitiveText(pc.get("Name"));
                    NbtMapper.BlockStateText state = NbtMapper.parseBlockState(name);
                    if (state == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Litematic palette state: " + name));
                    Map<String, String> props = new LinkedHashMap<>(state.props());
                    NbtTag pt = pc.get("Properties");
                    if (pt != null && pt.type() == NbtTag.Type.COMPOUND) {
                        for (Map.Entry<String, NbtTag> e : pt.asCompound().entrySet()) {
                            String text = NbtMapper.primitiveText(e.getValue());
                            if (text == null) return FormatSupport.fail(FormatSupport.corruptDiagnostic("invalid Litematic property tag"));
                            props.put(e.getKey(), text);
                        }
                    }
                    palette.add(new NbtMapper.BlockStateText(state.blockId(), Collections.unmodifiableMap(props)));
                }
                if (palette.isEmpty()) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic palette is empty"));
                NbtTag statesTag = rc.get("BlockStates");
                if (statesTag == null || statesTag.type() != NbtTag.Type.LONG_ARRAY)
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic missing BlockStates long array"));
                long[] states = statesTag.asLongArray();
                int bits = palette.size() <= 1 ? 0 : 32 - Integer.numberOfLeadingZeros(palette.size() - 1);
                if (bits > 32) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic palette too large"));
                long requiredLongs = bits == 0 ? 0L : (volume * bits + 63L) / 64L;
                if (states.length < requiredLongs) return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic BlockStates is truncated"));
                Map<GridPos, NbtTag> blockEntities = new LinkedHashMap<>();
                NbtTag beTag = rc.get("BlockEntities");
                if (beTag != null && beTag.type() == NbtTag.Type.LIST) {
                    for (NbtTag be : beTag.asList()) {
                        if (be.type() != NbtTag.Type.COMPOUND) continue;
                        Map<String, NbtTag> bc = be.asCompound();
                        GridPos local = vec3(bc.get("pos"), "BlockEntity.pos");
                        NbtTag nbt = bc.get("nbt");
                        if (local != null && nbt != null && nbt.type() == NbtTag.Type.COMPOUND) blockEntities.put(local, nbt);
                    }
                }
                parsed.add(new RegionInfo(re.getKey(), originX, originY, originZ, width, height, length,
                        palette, states, bits, blockEntities));
            }
            long longW = maxX - minX, longH = maxY - minY, longL = maxZ - minZ;
            if (longW <= 0 || longH <= 0 || longL <= 0 || longW > options.limits().maxDimension()
                    || longH > options.limits().maxDimension() || longL > options.limits().maxDimension()) {
                return FormatSupport.fail(FormatSupport.limitDiagnostic("Litematic merged dimensions exceed maxDimension"));
            }
            GridPos size = new GridPos((int) longW, (int) longH, (int) longL);
            List<FormatDiagnostic> diagnostics = new ArrayList<>();
            List<BlueprintIssue> issues = new ArrayList<>();
            LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
            boolean overlap = false;
            for (RegionInfo region : parsed) {
                int index = 0;
                for (int y = 0; y < region.height; y++) for (int z = 0; z < region.length; z++) for (int x = 0; x < region.width; x++) {
                    int stateIndex = region.bits == 0 ? 0 : readPacked(region.states, index, region.bits);
                    index++;
                    if (stateIndex < 0 || stateIndex >= region.palette.size())
                        return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic block state index out of range"));
                    NbtMapper.BlockStateText state = region.palette.get(stateIndex);
                    GridPos local = new GridPos((int) (region.originX + x - minX), (int) (region.originY + y - minY),
                            (int) (region.originZ + z - minZ));
                    GridPos inRegion = new GridPos(x, y, z);
                    Map<String, String> config = new LinkedHashMap<>(), be = new LinkedHashMap<>();
                    NbtTag nbt = region.blockEntities.get(inRegion);
                    if (nbt != null) {
                        List<FormatDiagnostic> d1 = new ArrayList<>(), d2 = new ArrayList<>();
                        config.putAll(NbtMapper.configFromNbt(nbt.asCompound(), local, d1));
                        be.putAll(NbtMapper.beFieldsFromNbt(nbt.asCompound(), local, d2));
                        diagnostics.addAll(d1); diagnostics.addAll(d2);
                        for (FormatDiagnostic d : d1) if (d.code().equals(BlueprintIssues.WARN_BE_FIELD_DROPPED))
                            issues.add(new BlueprintIssue(d.code(), Optional.of(local), Severity.WARNING, d.detail()));
                        for (FormatDiagnostic d : d2) if (d.code().equals(BlueprintIssues.WARN_BE_FIELD_DROPPED))
                            issues.add(new BlueprintIssue(d.code(), Optional.of(local), Severity.WARNING, d.detail()));
                    }
                    NbtMapper.CleanCell cleaned = NbtMapper.clean(state.blockId(), 0, state.props(), config, be, options, local);
                    diagnostics.addAll(cleaned.diagnostics()); issues.addAll(cleaned.issues());
                    if (cells.put(local, cleaned.cell()) != null) overlap = true;
                }
            }
            if (overlap) {
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_REGION_OVERLAP, "region_overlap",
                        "multiple Litematic regions overlap; later region name wins"));
                issues.add(new BlueprintIssue(BlueprintIssues.WARN_REGION_OVERLAP, Optional.empty(), Severity.WARNING,
                        "regions overlap; later region name wins"));
            }
            if (cells.size() > options.limits().maxCells()) return FormatSupport.fail(FormatSupport.limitDiagnostic("Litematic cells exceed maxCells"));
            FormatSupport.capDiagnostics(diagnostics, options, 256);
            return FormatSupport.readBlueprint("litematic.litematic", com.gtnhrts.rts.api.blueprint.BlueprintFormat.LITEMATIC,
                    version, rawBytes, size, cells.values(), issues, diagnostics, options);
        } catch (RuntimeException bad) {
            if (bad instanceof IllegalStateException && bad.getMessage() != null && bad.getMessage().startsWith("decode-failed")) throw bad;
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("Litematic decode failed: " + bad.getMessage()));
        }
    }

    @Override
    public FormatResult write(Blueprint blueprint, FormatOptions options) {
        return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("Litematic export is not supported (import-only)"));
    }

    private record RegionInfo(String name, int originX, int originY, int originZ, int width, int height,
            int length, List<NbtMapper.BlockStateText> palette, long[] states, int bits,
            Map<GridPos, NbtTag> blockEntities) { }
    private static int readPacked(long[] states, int index, int bits) {
        long bitIndex = (long) index * bits;
        int start = (int) (bitIndex >>> 6);
        int offset = (int) (bitIndex & 63L);
        if (start < 0 || start >= states.length) throw new IllegalArgumentException("packed state index out of bounds");
        long value = states[start] >>> offset;
        if (offset + bits > 64) {
            if (start + 1 >= states.length) throw new IllegalArgumentException("packed state spans missing long");
            value |= states[start + 1] << (64 - offset);
        }
        long mask = (1L << bits) - 1L;
        return (int) (value & mask);
    }
    private static GridPos vec3(NbtTag tag, String label) {
        if (tag == null || tag.type() != NbtTag.Type.COMPOUND) return null;
        Map<String, NbtTag> c = tag.asCompound();
        NbtTag x = c.get("x"), y = c.get("y"), z = c.get("z");
        if (x == null || y == null || z == null) return null;
        return new GridPos(x.numericInt(), y.numericInt(), z.numericInt());
    }
}
