package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintModel;
import com.gtnhrts.rts.architect.blueprint.format.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Strict P009 codec for library root; content codec wraps canonical P082 R2 JSON in strict JSON fields. */
public final class BlueprintLibraryCodec implements Codec<BlueprintLibrary> {
    public static final int DATA_VERSION = 1;
    private static final Set<String> ROOT_FIELDS = Set.of("libraryRevision", "assets", "orphanAssets", "histories");
    private static final Set<String> META_FIELDS = Set.of("assetId", "name", "description", "tags", "format", "sourceName",
            "sourceHash", "cellCount", "missingCount", "createdAt", "updatedAt");
    private static final Set<String> ASSET_FIELDS = Set.of("meta", "currentVersion", "versions", "deletedAt");
    private static final Set<String> VERSION_FIELDS = Set.of("version", "createdAt", "sourceHash", "contentDigest", "origin", "current");
    private static final Set<String> HISTORY_FIELDS = Set.of("undo", "redo");
    private static final Set<String> OP_FIELDS = Set.of("op", "assetId", "oldName", "newName", "oldTags", "newTags",
            "oldDescription", "newDescription", "oldVersion", "newVersion");
    private static final Set<String> CONTENT_FIELDS = Set.of("format", "formatVersion", "payload");
    private final BlueprintLibraryCodec.ContentCodec contentCodec = new ContentCodec();

    public Codec<Blueprint> contentCodec() { return contentCodec; }
    @Override public int dataVersion() { return DATA_VERSION; }

    @Override
    public Json encode(EncodeContext ctx, BlueprintLibrary value) {
        Objects.requireNonNull(value, "value");
        try {
            LinkedHashMap<String, Json> root = new LinkedHashMap<>();
            root.put("libraryRevision", num(value.index().libraryRevision()));
            List<Json> assets = new ArrayList<>();
            for (BlueprintAsset asset : value.index().assets().values()) assets.add(encodeAsset(asset));
            root.put("assets", new Json.Arr(assets));
            List<Json> orphans = new ArrayList<>();
            for (String orphan : value.index().orphanAssets()) orphans.add(new Json.Str(orphan));
            root.put("orphanAssets", new Json.Arr(orphans));
            LinkedHashMap<String, Json> histories = new LinkedHashMap<>();
            for (Map.Entry<String, EditHistory> e : value.histories().entrySet()) {
                if (e.getValue().empty()) continue;
                LinkedHashMap<String, Json> h = new LinkedHashMap<>();
                h.put("undo", new Json.Arr(encodeOps(e.getValue().undoStack())));
                h.put("redo", new Json.Arr(encodeOps(e.getValue().redoStack())));
                histories.put(e.getKey(), new Json.Obj(h));
            }
            root.put("histories", new Json.Obj(histories));
            return new Json.Obj(root);
        } catch (DataCodecException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new DataCodecException("library", failure.getMessage() == null ? "invalid library" : failure.getMessage());
        }
    }
    private Json encodeAsset(BlueprintAsset asset) {
        BlueprintAssetMeta m = asset.meta();
        LinkedHashMap<String, Json> meta = new LinkedHashMap<>();
        meta.put("assetId", new Json.Str(m.assetId()));
        meta.put("name", new Json.Str(m.name()));
        meta.put("description", new Json.Str(m.description()));
        List<Json> tags = new ArrayList<>();
        for (String tag : m.tags()) tags.add(new Json.Str(tag));
        meta.put("tags", new Json.Arr(tags));
        meta.put("format", new Json.Str(m.format().name()));
        meta.put("sourceName", new Json.Str(m.sourceName()));
        meta.put("sourceHash", new Json.Str(m.sourceHash()));
        meta.put("cellCount", num(m.cellCount()));
        meta.put("missingCount", num(m.missingCount()));
        meta.put("createdAt", new Json.Str(m.createdAt()));
        meta.put("updatedAt", new Json.Str(m.updatedAt()));
        List<Json> versions = new ArrayList<>();
        for (BlueprintVersion v : asset.versions()) {
            LinkedHashMap<String, Json> vo = new LinkedHashMap<>();
            vo.put("version", num(v.version()));
            vo.put("createdAt", new Json.Str(v.createdAt()));
            vo.put("sourceHash", new Json.Str(v.sourceHash()));
            vo.put("contentDigest", new Json.Str(v.contentDigest()));
            vo.put("origin", new Json.Str(v.origin()));
            vo.put("current", new Json.Bool(v.current()));
            versions.add(new Json.Obj(vo));
        }
        LinkedHashMap<String, Json> out = new LinkedHashMap<>();
        out.put("meta", new Json.Obj(meta));
        out.put("currentVersion", num(asset.currentVersion()));
        out.put("versions", new Json.Arr(versions));
        out.put("deletedAt", asset.deletedAt().<Json>map(Json.Str::new).orElse(new Json.Nil()));
        return new Json.Obj(out);
    }
    private List<Json> encodeOps(List<BlueprintEditOp> ops) {
        List<Json> out = new ArrayList<>();
        for (BlueprintEditOp op : ops) {
            LinkedHashMap<String, Json> o = new LinkedHashMap<>();
            o.put("op", new Json.Str(op.op().name()));
            o.put("assetId", new Json.Str(op.assetId()));
            o.put("oldName", new Json.Str(op.oldName()));
            o.put("newName", new Json.Str(op.newName()));
            o.put("oldTags", strings(op.oldTags()));
            o.put("newTags", strings(op.newTags()));
            o.put("oldDescription", new Json.Str(op.oldDescription()));
            o.put("newDescription", new Json.Str(op.newDescription()));
            o.put("oldVersion", num(op.oldVersion()));
            o.put("newVersion", num(op.newVersion()));
            out.add(new Json.Obj(o));
        }
        return out;
    }
    private static Json strings(List<String> values) {
        List<Json> out = new ArrayList<>();
        for (String value : values) out.add(new Json.Str(value));
        return new Json.Arr(out);
    }
    private static Json num(long value) { return new Json.Num(BigDecimal.valueOf(value)); }

    @Override
    public BlueprintLibrary decode(DecodeContext ctx, Json json) {
        Objects.requireNonNull(json, "json");
        try {
            Fields root = fields(json, ROOT_FIELDS, "library");
            long revision = longVal(root.get("libraryRevision"), "libraryRevision", 0L, Long.MAX_VALUE);
            List<Json> assetArray = array(root.get("assets"), "assets");
            LinkedHashMap<String, BlueprintAsset> assets = new LinkedHashMap<>();
            for (int i = 0; i < assetArray.size(); i++) {
                BlueprintAsset asset = decodeAsset(assetArray.get(i), "assets[" + i + "]");
                if (assets.put(asset.meta().assetId(), asset) != null) throw invalid("assets[" + i + "].meta.assetId", "duplicate assetId");
            }
            List<Json> orphanArray = array(root.get("orphanAssets"), "orphanAssets");
            TreeSet<String> orphans = new TreeSet<>();
            for (int i = 0; i < orphanArray.size(); i++) {
                String name = str(orphanArray.get(i), "orphanAssets[" + i + "]");
                if (name.isBlank() || name.length() > 128) throw invalid("orphanAssets[" + i + "]", "invalid orphan name");
                if (!orphans.add(name)) throw invalid("orphanAssets[" + i + "]", "duplicate orphan");
            }
            if (!(root.get("histories") instanceof Json.Obj historyObj)) throw invalid("histories", "object required");
            TreeMap<String, EditHistory> histories = new TreeMap<>();
            for (Map.Entry<String, Json> e : historyObj.fields().entrySet()) {
                String assetId = e.getKey();
                BlueprintAsset asset = assets.get(assetId);
                if (asset == null) throw invalid("histories." + assetId, "history references unknown asset");
                if (asset.deleted()) throw invalid("histories." + assetId, "deleted asset must have empty history");
                Fields h = fields(e.getValue(), HISTORY_FIELDS, "histories." + assetId);
                List<BlueprintEditOp> undo = decodeOps(array(h.get("undo"), "histories." + assetId + ".undo"), "histories." + assetId + ".undo", assetId);
                List<BlueprintEditOp> redo = decodeOps(array(h.get("redo"), "histories." + assetId + ".redo"), "histories." + assetId + ".redo", assetId);
                EditHistory hist = new EditHistory(undo, redo);
                if (!hist.empty()) histories.put(assetId, hist);
            }
            return new BlueprintLibrary(new BlueprintLibraryIndex(revision, assets, orphans), histories);
        } catch (DataCodecException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new DataCodecException("library", failure.getMessage() == null ? "invalid library payload" : failure.getMessage());
        }
    }
    private BlueprintAsset decodeAsset(Json json, String path) {
        Fields a = fields(json, ASSET_FIELDS, path);
        Fields m = fields(a.get("meta"), META_FIELDS, path + ".meta");
        String assetId = str(m.get("assetId"), path + ".meta.assetId");
        String name = str(m.get("name"), path + ".meta.name");
        String description = str(m.get("description"), path + ".meta.description");
        List<String> tags = stringList(array(m.get("tags"), path + ".meta.tags"), path + ".meta.tags");
        if (name.isBlank() || name.length() > BlueprintLibraryLimits.MAX_NAME_CHARS) throw invalid(path + ".meta.name", "name out of range");
        if (description.length() > BlueprintLibraryLimits.MAX_DESCRIPTION_CHARS) throw invalid(path + ".meta.description", "description too long");
        if (tags.size() > BlueprintLibraryLimits.MAX_TAGS) throw invalid(path + ".meta.tags", "too many tags");
        for (String tag : tags) if (tag.isBlank() || tag.length() > BlueprintLibraryLimits.MAX_TAG_CHARS) throw invalid(path + ".meta.tags", "tag out of range");
        com.gtnhrts.rts.api.blueprint.BlueprintFormat format;
        try { format = com.gtnhrts.rts.api.blueprint.BlueprintFormat.valueOf(str(m.get("format"), path + ".meta.format")); }
        catch (IllegalArgumentException bad) { throw invalid(path + ".meta.format", "unknown format"); }
        String sourceName = str(m.get("sourceName"), path + ".meta.sourceName");
        String sourceHash = str(m.get("sourceHash"), path + ".meta.sourceHash");
        if (sourceHash.isBlank()) throw invalid(path + ".meta.sourceHash", "blank sourceHash");
        int cellCount = intVal(m.get("cellCount"), path + ".meta.cellCount", 0, BlueprintLibraryLimits.MAX_CELLS);
        int missingCount = intVal(m.get("missingCount"), path + ".meta.missingCount", 0, cellCount);
        String createdAt = str(m.get("createdAt"), path + ".meta.createdAt");
        String updatedAt = str(m.get("updatedAt"), path + ".meta.updatedAt");
        if (!createdAt.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z") || !updatedAt.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z"))
            throw invalid(path + ".meta.createdAt", "timestamps must be UTC seconds");
        BlueprintAssetMeta meta;
        try {
            meta = new BlueprintAssetMeta(assetId, name, description, tags, format, sourceName, sourceHash, cellCount, missingCount, createdAt, updatedAt);
        } catch (IllegalArgumentException bad) { throw invalid(path + ".meta", bad.getMessage() == null ? "invalid meta" : bad.getMessage()); }
        int currentVersion = intVal(a.get("currentVersion"), path + ".currentVersion", 1, Integer.MAX_VALUE);
        List<Json> versionArray = array(a.get("versions"), path + ".versions");
        if (versionArray.isEmpty() || versionArray.size() > BlueprintLibraryLimits.MAX_VERSIONS_PER_ASSET)
            throw invalid(path + ".versions", "versions count out of range");
        List<BlueprintVersion> versions = new ArrayList<>();
        for (int i = 0; i < versionArray.size(); i++) {
            String vp = path + ".versions[" + i + "]";
            Fields v = fields(versionArray.get(i), VERSION_FIELDS, vp);
            int number = intVal(v.get("version"), vp + ".version", 1, Integer.MAX_VALUE);
            String vCreated = str(v.get("createdAt"), vp + ".createdAt");
            String vHash = str(v.get("sourceHash"), vp + ".sourceHash");
            String digest = str(v.get("contentDigest"), vp + ".contentDigest");
            String origin = str(v.get("origin"), vp + ".origin");
            boolean current = bool(v.get("current"), vp + ".current");
            if (!vCreated.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z")) throw invalid(vp + ".createdAt", "bad timestamp");
            if (vHash.isBlank() || digest.isBlank() || origin.isBlank()) throw invalid(vp, "blank version field");
            try { versions.add(new BlueprintVersion(number, vCreated, vHash, digest, origin, current)); }
            catch (IllegalArgumentException bad) { throw invalid(vp, bad.getMessage() == null ? "invalid version" : bad.getMessage()); }
        }
        Optional<String> deletedAt;
        Json del = a.get("deletedAt");
        if (del instanceof Json.Nil) deletedAt = Optional.empty();
        else if (del instanceof Json.Str s && !s.value().isBlank() && s.value().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z")) deletedAt = Optional.of(s.value());
        else throw invalid(path + ".deletedAt", "must be null or UTC timestamp");
        try { return new BlueprintAsset(meta, currentVersion, versions, deletedAt); }
        catch (IllegalArgumentException bad) { throw invalid(path, bad.getMessage() == null ? "invalid asset" : bad.getMessage()); }
    }
    private List<BlueprintEditOp> decodeOps(List<Json> array, String path, String expectedAssetId) {
        if (array.size() > BlueprintLibraryLimits.MAX_UNDO_DEPTH) throw invalid(path, "history depth exceeds maximum");
        List<BlueprintEditOp> out = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            String opPath = path + "[" + i + "]";
            Fields f = fields(array.get(i), OP_FIELDS, opPath);
            BlueprintEditOp.Op op;
            try { op = BlueprintEditOp.Op.valueOf(str(f.get("op"), opPath + ".op")); }
            catch (IllegalArgumentException bad) { throw invalid(opPath + ".op", "unknown edit op"); }
            String assetId = str(f.get("assetId"), opPath + ".assetId");
            if (!expectedAssetId.equals(assetId)) throw invalid(opPath + ".assetId", "history asset mismatch");
            String oldName = str(f.get("oldName"), opPath + ".oldName");
            String newName = str(f.get("newName"), opPath + ".newName");
            List<String> oldTags = stringList(array(f.get("oldTags"), opPath + ".oldTags"), opPath + ".oldTags");
            List<String> newTags = stringList(array(f.get("newTags"), opPath + ".newTags"), opPath + ".newTags");
            if (oldTags.size() > 16 || newTags.size() > 16) throw invalid(opPath, "too many tags in op");
            String oldDescription = str(f.get("oldDescription"), opPath + ".oldDescription");
            String newDescription = str(f.get("newDescription"), opPath + ".newDescription");
            int oldVersion = intVal(f.get("oldVersion"), opPath + ".oldVersion", 0, Integer.MAX_VALUE);
            int newVersion = intVal(f.get("newVersion"), opPath + ".newVersion", 0, Integer.MAX_VALUE);
            try { out.add(new BlueprintEditOp(op, assetId, oldName, newName, oldTags, newTags, oldDescription, newDescription, oldVersion, newVersion)); }
            catch (IllegalArgumentException bad) { throw invalid(opPath, bad.getMessage() == null ? "invalid edit op" : bad.getMessage()); }
        }
        return out;
    }
    private static Fields fields(Json json, Set<String> expected, String path) {
        if (!(json instanceof Json.Obj obj)) throw invalid(path, "object required");
        if (!obj.fields().keySet().equals(expected)) {
            Set<String> unknown = new TreeSet<>(obj.fields().keySet()); unknown.removeAll(expected);
            Set<String> missing = new TreeSet<>(expected); missing.removeAll(obj.fields().keySet());
            throw invalid(path, unknown.isEmpty() ? "missing fields: " + missing : "unknown fields: " + unknown);
        }
        return new Fields(obj.fields(), path);
    }
    private record Fields(Map<String, Json> values, String path) { Json get(String name) { return values.get(name); } }
    private static List<Json> array(Json json, String path) {
        if (!(json instanceof Json.Arr arr)) throw invalid(path, "array required");
        return arr.items();
    }
    private static String str(Json json, String path) {
        if (!(json instanceof Json.Str s)) throw invalid(path, "string required");
        return s.value();
    }
    private static boolean bool(Json json, String path) {
        if (!(json instanceof Json.Bool b)) throw invalid(path, "boolean required");
        return b.value();
    }
    private static List<String> stringList(List<Json> array, String path) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) out.add(str(array.get(i), path + "[" + i + "]"));
        return out;
    }
    private static long longVal(Json json, String path, long min, long max) {
        if (!(json instanceof Json.Num num)) throw invalid(path, "number required");
        BigDecimal value = num.value();
        long result;
        try { result = value.longValueExact(); } catch (ArithmeticException bad) { throw invalid(path, "integer required"); }
        if (result < min || result > max) throw invalid(path, "number out of range");
        return result;
    }
    private static int intVal(Json json, String path, int min, int max) {
        long value = longVal(json, path, min, max);
        return (int) value;
    }
    private static DataCodecException invalid(String path, String message) { return new DataCodecException(path, message); }

    /** Strict content codec: base64 payload must decode to valid canonical P082 R2 JSON and valid P079 blueprint. */
    public static final class ContentCodec implements Codec<Blueprint> {
        private static final R2JsonFormat R2 = new R2JsonFormat();
        @Override public int dataVersion() { return DATA_VERSION; }
        @Override public Json encode(EncodeContext ctx, Blueprint value) {
            Objects.requireNonNull(value, "value");
            if (!BlueprintModel.isValid(value)) throw new DataCodecException("blueprint", "blueprint model has blocking issues");
            FormatResult written = R2.write(value, FormatOptions.standard());
            if (!written.success() || written.encodedBytes() == null) throw new DataCodecException("blueprint", "R2 encode failed");
            byte[] bytes = written.encodedBytes();
            if (bytes.length > BlueprintLibraryLimits.MAX_BLUEPRINT_BYTES) throw new DataCodecException("blueprint", "content exceeds 16MiB");
            LinkedHashMap<String, Json> root = new LinkedHashMap<>();
            root.put("format", new Json.Str("R2_JSON"));
            root.put("formatVersion", new Json.Num(BigDecimal.ONE));
            root.put("payload", new Json.Str(Base64.getEncoder().encodeToString(bytes)));
            return new Json.Obj(root);
        }
        @Override public Blueprint decode(DecodeContext ctx, Json json) {
            Fields root;
            try { root = fields(json, CONTENT_FIELDS, "content"); } catch (DataCodecException e) { throw e; }
            if (!"R2_JSON".equals(str(root.get("format"), "content.format"))) throw invalid("content.format", "R2_JSON required");
            if (intVal(root.get("formatVersion"), "content.formatVersion", 1, 1) != 1) throw invalid("content.formatVersion", "unsupported version");
            String payload = str(root.get("payload"), "content.payload");
            byte[] bytes;
            try { bytes = Base64.getDecoder().decode(payload); }
            catch (IllegalArgumentException bad) { throw invalid("content.payload", "invalid base64"); }
            if (bytes.length > BlueprintLibraryLimits.MAX_BLUEPRINT_BYTES) throw invalid("content.payload", "content exceeds 16MiB");
            FormatResult read = R2.read(bytes, FormatOptions.standard());
            if (!read.success() || read.blueprint().isEmpty()) throw invalid("content.payload", read.diagnostics().isEmpty() ? "R2 decode failed" : read.diagnostics().get(0).detail());
            Blueprint value = read.blueprint().get();
            if (!BlueprintModel.isValid(value)) throw invalid("content.payload", "blueprint model has blocking issues");
            return value;
        }
    }
}
