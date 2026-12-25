package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** R2 native JSON exporter/importer: complete deterministic model with privacy allow-list. */
public final class R2JsonFormat implements BlueprintFormat {
    public static final String ID = "r2_json";
    public static final String FORMAT_TAG = "R2_JSON";
    @Override public String id() { return ID; }
    @Override public com.gtnhrts.rts.api.blueprint.BlueprintFormat apiFormat() {
        return com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON;
    }
    @Override public boolean canRead() { return true; }
    @Override public boolean canWrite() { return true; }

    @Override
    public FormatResult read(byte[] bytes, FormatOptions options) {
        if (bytes == null || options == null) throw new IllegalArgumentException("bytes/options required");
        if (bytes.length > options.limits().maxBytes()) return FormatSupport.fail(FormatSupport.limitDiagnostic("R2 JSON exceeds maxBytes"));
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        List<BlueprintIssue> issues = new ArrayList<>();
        try {
            String text;
            try {
                CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
                text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException bad) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("R2 JSON is not valid UTF-8"));
            }
            Object rootObj = JsonSupport.parse(text, options.limits().maxNbtDepth(), options.limits().maxBytes());
            if (!(rootObj instanceof Map<?, ?>)) return FormatSupport.fail(FormatSupport.corruptDiagnostic("R2 JSON root must be an object"));
            Map<String, Object> root = JsonSupport.object(rootObj);
            if (root.containsKey("format") && !FORMAT_TAG.equals(root.get("format"))) {
                return FormatSupport.fail(FormatSupport.corruptDiagnostic("R2 JSON format tag mismatch"));
            }
            int containerVersion = root.containsKey("formatVersion") ? JsonSupport.objectInt(root, "formatVersion") : 1;
            if (containerVersion > BlueprintLimits.R2_BLUEPRINT_FORMAT_VERSION) {
                return FormatSupport.fail(FormatSupport.tooNewDiagnostic("R2 JSON formatVersion is newer than supported"));
            }
            if (containerVersion < 1) return FormatSupport.fail(FormatSupport.unsupportedDiagnostic("R2 JSON formatVersion unsupported"));
            String blueprintId = root.containsKey("blueprintId") ? JsonSupport.requireString(root, "blueprintId") : "";
            String name = root.containsKey("name") ? JsonSupport.requireString(root, "name") : "";
            Map<String, Object> sizeObj = asObject(root.get("size"), "size");
            int sx = JsonSupport.objectInt(sizeObj, "x"), sy = JsonSupport.objectInt(sizeObj, "y"), sz = JsonSupport.objectInt(sizeObj, "z");
            GridPos size = FormatSupport.checkedSize(sx, sy, sz, options, "R2 JSON size");
            if (size == null) return FormatSupport.fail(FormatSupport.limitDiagnostic("R2 JSON dimensions or cell volume exceed limits"));
            com.gtnhrts.rts.api.blueprint.BlueprintFormat metaFormat = com.gtnhrts.rts.api.blueprint.BlueprintFormat.R2_JSON;
            int metaVersion = 1;
            String sourceName = ZipSafety.sanitizeFileName("r2.json");
            String sourceHash = BlueprintDigest.sha256(bytes);
            if (root.get("meta") != null) {
                Map<String, Object> meta = asObject(root.get("meta"), "meta");
                sourceName = ZipSafety.sanitizeFileName(JsonSupport.string(meta, "sourceName"));
                String fmt = JsonSupport.string(meta, "format");
                if (fmt != null) {
                    try { metaFormat = com.gtnhrts.rts.api.blueprint.BlueprintFormat.valueOf(fmt); }
                    catch (IllegalArgumentException bad) { return FormatSupport.fail(FormatSupport.corruptDiagnostic("unknown meta format: " + fmt)); }
                }
                metaVersion = meta.containsKey("formatVersion") ? JsonSupport.objectInt(meta, "formatVersion") : 1;
                String hash = JsonSupport.string(meta, "sourceHash");
                if (hash != null && !hash.isBlank()) sourceHash = hash;
            }
            Map<String, Object> anchorObj = root.get("anchor") == null ? Map.of() : asObject(root.get("anchor"), "anchor");
            GridPos pivot = anchorObj.get("pivot") == null ? new GridPos(0, 0, 0) : pos(anchorObj.get("pivot"), "pivot");
            Optional<GridPos> controller = Optional.empty();
            if (anchorObj.get("controllerCell") != null) controller = Optional.of(pos(anchorObj.get("controllerCell"), "controllerCell"));
            BlueprintAnchor anchor = new BlueprintAnchor(new Pivot(pivot), controller);
            List<Object> cellArray = root.get("cells") == null ? List.of() : asArray(root.get("cells"), "cells");
            if (cellArray.size() > options.limits().maxCells()) {
                return FormatSupport.fail(FormatSupport.limitDiagnostic("R2 JSON cells exceed maxCells"));
            }
            LinkedHashMap<GridPos, BlueprintCell> cells = new LinkedHashMap<>();
            for (Object cellObj : cellArray) {
                Map<String, Object> c = asObject(cellObj, "cell");
                GridPos local = pos(c.get("local"), "local");
                String blockId = JsonSupport.requireString(c, "blockId");
                int meta = c.containsKey("meta") ? JsonSupport.objectInt(c, "meta") : 0;
                Map<String, String> rawProps = stringMap(c.get("props"), "props");
                Map<String, String> rawConfig = stringMap(c.get("config"), "config");
                Map<String, String> rawBe = stringMap(c.get("beFields"), "beFields");
                List<StructureRole> roles = new ArrayList<>();
                if (c.get("roles") != null) {
                    for (Object roleObj : asArray(c.get("roles"), "roles")) {
                        if (!(roleObj instanceof String role)) return FormatSupport.fail(FormatSupport.corruptDiagnostic("role must be a string"));
                        try { roles.add(StructureRole.valueOf(role)); }
                        catch (IllegalArgumentException bad) {
                            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_ROLE_DEFAULTED, "role_defaulted", "unknown role " + role));
                            issues.add(new BlueprintIssue(BlueprintIssues.WARN_ROLE_DEFAULTED, Optional.of(local), Severity.WARNING,
                                    "unknown role dropped: " + role));
                        }
                    }
                }
                Map<String, String> props = filterForbidden(rawProps, local, diagnostics, issues);
                Map<String, String> config = filterForbidden(rawConfig, local, diagnostics, issues);
                Map<String, String> be = new TreeMap<>();
                for (Map.Entry<String, String> e : new TreeMap<>(rawBe).entrySet()) {
                    if (BlueprintKeys.isForbidden(e.getKey()) || !BlueprintKeys.isAllowedBeField(e.getKey())
                            || BeFieldCodec.validationCode(e.getValue(), options.limits().maxNbtDepth()) != null) {
                        diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped", "dropped field: " + e.getKey()));
                        issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_FIELD_DROPPED, Optional.of(local), Severity.WARNING,
                                "dropped field: " + e.getKey()));
                    } else be.put(e.getKey(), e.getValue());
                }
                BlueprintCell cell = new BlueprintCell(local, blockId, meta, props, config, be, roles);
                if (cells.put(local, cell) != null) {
                    return FormatSupport.fail(FormatSupport.corruptDiagnostic("duplicate R2 JSON cell at " + local));
                }
            }
            BlueprintBuilder builder = new BlueprintBuilder(options.limits())
                    .blueprintId(blueprintId).name(name).format(metaFormat).formatVersion(metaVersion)
                    .sourceName(sourceName).sourceHash(sourceHash).size(size).anchor(anchor);
            for (BlueprintCell cell : cells.values()) builder.cell(cell);
            for (BlueprintIssue issue : issues) builder.issue(issue);
            Blueprint built = builder.build();
            Set<String> known = new LinkedHashSet<>();
            for (FormatDiagnostic d : diagnostics) known.add(d.code() + "|" + d.detail());
            for (BlueprintIssue issue : built.issues()) {
                if (issue.severity() != Severity.BLOCKER) continue;
                String key = issue.code() + "|" + issue.detail();
                if (known.add(key)) diagnostics.add(FormatDiagnostic.of(issue.code(), Severity.BLOCKER, "blueprint_invalid", issue.detail()));
            }
            FormatSupport.capDiagnostics(diagnostics, options, 256);
            return FormatResult.readSuccess(built, diagnostics);
        } catch (JsonSupport.JsonException bad) {
            return FormatSupport.fail(bad.limit()
                    ? FormatSupport.limitDiagnostic("R2 JSON: " + bad.getMessage())
                    : FormatSupport.corruptDiagnostic("R2 JSON: " + bad.getMessage()));
        } catch (RuntimeException bad) {
            return FormatSupport.fail(FormatSupport.corruptDiagnostic("R2 JSON decode failed: " + bad.getMessage()));
        }
    }

    @Override
    public FormatResult write(Blueprint blueprint, FormatOptions options) {
        if (blueprint == null || options == null) throw new IllegalArgumentException("blueprint/options required");
        GridPos size = blueprint.size();
        if (!FormatSupport.withinLimits(size, blueprint.cells().size(), options)) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("blueprint exceeds export limits"));
        }
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        out.append("{\"format\":").append(JsonSupport.quote(FORMAT_TAG))
                .append(",\"formatVersion\":").append(BlueprintLimits.R2_BLUEPRINT_FORMAT_VERSION)
                .append(",\"blueprintId\":").append(JsonSupport.quote(blueprint.blueprintId()))
                .append(",\"name\":").append(JsonSupport.quote(blueprint.name())).append(",\"meta\":{")
                .append("\"sourceName\":").append(JsonSupport.quote(blueprint.meta().sourceName()))
                .append(",\"format\":").append(JsonSupport.quote(blueprint.meta().format().name()))
                .append(",\"formatVersion\":").append(blueprint.meta().formatVersion())
                .append(",\"sourceHash\":").append(JsonSupport.quote(blueprint.meta().sourceHash())).append("}");
        out.append(",\"size\":{\"x\":").append(size.x()).append(",\"y\":").append(size.y()).append(",\"z\":").append(size.z()).append("}");
        BlueprintAnchor anchor = blueprint.anchor();
        out.append(",\"anchor\":{\"pivot\":{\"x\":").append(anchor.pivot().local().x())
                .append(",\"y\":").append(anchor.pivot().local().y()).append(",\"z\":").append(anchor.pivot().local().z()).append("}");
        if (anchor.controllerCell().isPresent()) {
            GridPos c = anchor.controllerCell().get();
            out.append(",\"controllerCell\":{\"x\":").append(c.x()).append(",\"y\":").append(c.y()).append(",\"z\":").append(c.z()).append("}");
        } else out.append(",\"controllerCell\":null");
        out.append("},\"cells\":[");
        List<BlueprintCell> cells = new ArrayList<>(blueprint.cells().values());
        cells.sort(Comparator.comparingInt((BlueprintCell c) -> c.local().x())
                .thenComparingInt(c -> c.local().y()).thenComparingInt(c -> c.local().z()));
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) out.append(',');
            BlueprintCell cell = sanitizeForExport(cellForExport(cells.get(i), diagnostics), options);
            writeCell(out, blueprint.cells(), cell, options);
        }
        out.append("]}");
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > options.limits().maxBytes()) {
            return FormatSupport.fail(FormatSupport.limitDiagnostic("R2 JSON export exceeds maxBytes"));
        }
        FormatSupport.capDiagnostics(diagnostics, options, 256);
        return FormatResult.writeSuccess(bytes, diagnostics);
    }
    private static BlueprintCell cellForExport(BlueprintCell cell, List<FormatDiagnostic> diagnostics) {
        return cell;
    }
    private static BlueprintCell sanitizeForExport(BlueprintCell cell, FormatOptions options) {
        TreeMap<String, String> props = new TreeMap<>(), config = new TreeMap<>(), be = new TreeMap<>();
        for (Map.Entry<String, String> e : cell.props().entrySet())
            if (!BlueprintKeys.isForbidden(e.getKey())) props.put(e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : cell.config().entrySet())
            if (!BlueprintKeys.isForbidden(e.getKey())) config.put(e.getKey(), e.getValue());
        for (Map.Entry<String, String> e : cell.beFields().entrySet())
            if (!BlueprintKeys.isForbidden(e.getKey()) && BlueprintKeys.isAllowedBeField(e.getKey())
                    && BeFieldCodec.validationCode(e.getValue(), options.limits().maxNbtDepth()) == null)
                be.put(e.getKey(), e.getValue());
        return new BlueprintCell(cell.local(), cell.blockId(), cell.meta(), props, config, be, cell.roles());
    }
    private static void writeCell(StringBuilder out, Map<GridPos, BlueprintCell> original, BlueprintCell cell, FormatOptions options) {
        GridPos local = cell.local();
        out.append("{\"local\":{\"x\":").append(local.x()).append(",\"y\":").append(local.y()).append(",\"z\":").append(local.z())
                .append("},\"blockId\":").append(JsonSupport.quote(cell.blockId())).append(",\"meta\":").append(cell.meta());
        writeStringMap(out, "props", cell.props());
        writeStringMap(out, "config", cell.config());
        writeStringMap(out, "beFields", cell.beFields());
        out.append(",\"roles\":[");
        List<StructureRole> roles = BlueprintRoles.normalize(cell.roles());
        for (int i = 0; i < roles.size(); i++) {
            if (i > 0) out.append(',');
            out.append(JsonSupport.quote(roles.get(i).name()));
        }
        out.append("]}");
    }
    private static void writeStringMap(StringBuilder out, String name, Map<String, String> map) {
        out.append(",\"").append(name).append("\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : new TreeMap<>(map).entrySet()) {
            if (!first) out.append(',');
            first = false;
            out.append(JsonSupport.quote(e.getKey())).append(':').append(JsonSupport.quote(e.getValue()));
        }
        out.append('}');
    }
    private static Map<String, String> filterForbidden(Map<String, String> raw, GridPos local,
            List<FormatDiagnostic> diagnostics, List<BlueprintIssue> issues) {
        TreeMap<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : raw.entrySet()) {
            if (BlueprintKeys.isForbidden(e.getKey())) {
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped", "dropped field: " + e.getKey()));
                issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_FIELD_DROPPED, Optional.of(local), Severity.WARNING,
                        "dropped field: " + e.getKey()));
            } else out.put(e.getKey(), e.getValue());
        }
        return out;
    }
    private static Map<String, Object> asObject(Object value, String label) {
        if (!(value instanceof Map<?, ?>)) throw new JsonSupport.JsonException(label + " must be an object", false);
        return JsonSupport.object(value);
    }
    private static List<Object> asArray(Object value, String label) {
        if (!(value instanceof List<?>)) throw new JsonSupport.JsonException(label + " must be an array", false);
        return JsonSupport.array(value);
    }
    private static GridPos pos(Object value, String label) {
        Map<String, Object> o = asObject(value, label);
        return new GridPos(JsonSupport.objectInt(o, "x"), JsonSupport.objectInt(o, "y"), JsonSupport.objectInt(o, "z"));
    }
    private static Map<String, String> stringMap(Object value, String label) {
        if (value == null) return Map.of();
        Map<String, Object> raw = asObject(value, label);
        TreeMap<String, String> out = new TreeMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            if (!(e.getValue() instanceof String s)) throw new JsonSupport.JsonException(label + " values must be strings", false);
            out.put(e.getKey(), s);
        }
        return out;
    }
}
