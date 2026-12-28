package com.gtnhrts.rts.core.migrate.legacy;

import com.gtnhrts.rts.api.data.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.*;

/** Read-only legacy flat JSON record decoder plus a manifest codec for neutral migration reports. */
public final class LegacyQueueCodec {
    private static final Pattern OBJECT = Pattern.compile("\\{[^{}]*}");
    private static final Pattern FIELD = Pattern.compile("\"([A-Za-z0-9_.-]+)\"\\s*:\\s*(?:\"((?:\\\\.|[^\"\\\\])*)\"|(-?[0-9]+)|(true|false))");
    private LegacyQueueCodec() { }
    public static List<Map<String, String>> parse(String text) {
        if (text == null) throw new IllegalArgumentException("legacy queue document required");
        List<Map<String, String>> out = new ArrayList<>();
        Matcher m = OBJECT.matcher(text);
        while (m.find()) {
            LinkedHashMap<String, String> fields = new LinkedHashMap<>();
            Matcher f = FIELD.matcher(m.group());
            while (f.find()) {
                String value = f.group(2) != null ? f.group(2).replace("\\\"", "\"").replace("\\\\", "\\")
                        : f.group(3) != null ? f.group(3) : f.group(4);
                fields.put(f.group(1), value);
            }
            if (!fields.isEmpty()) out.add(Collections.unmodifiableMap(fields));
        }
        if (out.isEmpty() && text.trim().startsWith("{") && text.contains("}")) {
            LinkedHashMap<String, String> fields = new LinkedHashMap<>();
            Matcher f = FIELD.matcher(text);
            while (f.find()) fields.put(f.group(1), f.group(2) != null ? f.group(2)
                    : f.group(3) != null ? f.group(3) : f.group(4));
            if (!fields.isEmpty()) out.add(Collections.unmodifiableMap(fields));
        }
        return List.copyOf(out);
    }
    public static Map<String, String> keyValues(String text, String separator) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (text == null) return out;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int at = line.indexOf(separator);
            if (at > 0) out.put(line.substring(0, at).trim(), line.substring(at + separator.length()).trim());
        }
        return out;
    }
    /** Neutral immutable manifest persisted only through P143 ImportContext.put. */
    public record Manifest(String schema, String sourceHash, List<String> lines) {
        public Manifest {
            Objects.requireNonNull(schema, "schema");
            Objects.requireNonNull(sourceHash, "sourceHash");
            lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
            if (schema.isBlank() || sourceHash.isBlank() || lines.size() > 512) throw new IllegalArgumentException("manifest");
        }
    }
    public static final class ManifestCodec implements Codec<Manifest> {
        @Override public int dataVersion() { return 1; }
        @Override public Json encode(EncodeContext ctx, Manifest value) {
            LinkedHashMap<String, Json> fields = new LinkedHashMap<>();
            fields.put("schema", new Json.Str(value.schema()));
            fields.put("sourceHash", new Json.Str(value.sourceHash()));
            fields.put("lines", new Json.Arr(value.lines().stream().map(Json.Str::new).map(l -> (Json) l).toList()));
            return new Json.Obj(fields);
        }
        @Override public Manifest decode(DecodeContext ctx, Json json) {
            if (!(json instanceof Json.Obj obj)) throw new DataCodecException("$", "object required");
            try {
                String schema = ((Json.Str) obj.fields().get("schema")).value();
                String hash = ((Json.Str) obj.fields().get("sourceHash")).value();
                List<String> lines = new ArrayList<>();
                for (Json item : ((Json.Arr) obj.fields().get("lines")).items()) lines.add(((Json.Str) item).value());
                return new Manifest(schema, hash, lines);
            } catch (RuntimeException invalid) { throw new DataCodecException("$", "invalid manifest"); }
        }
    }
}
