package com.gtnhrts.rts.addons.bees.driver.data;

import com.gtnhrts.rts.addons.bees.driver.BeeDriverDiagnostics;
import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector;
import com.gtnhrts.rts.addons.bees.driver.BeeHiveInspector.Issue;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskKinds;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Strict, bounded deterministic text codec for bee driver records; no Gson/MC/files. */
public final class BeeRunCodec {
    public enum Failure { CORRUPT, TOO_NEW }

    public static final class CodecException extends IllegalArgumentException {
        private final Failure failure;
        public CodecException(Failure failure, String detail) {
            super(detail);
            this.failure = java.util.Objects.requireNonNull(failure, "failure");
        }
        public Failure failure() { return failure; }
        public String code() { return BeeDriverDiagnostics.RECORD_INVALID; }
    }

    private static final List<String> HEADER = List.of("schemaVersion", "runKey", "mode", "rounds", "replans",
            "collected", "phase", "lastCode", "updatedAtTick", "check.count");

    private BeeRunCodec() { }

    public static String encode(BeeRunRecord record) {
        java.util.Objects.requireNonNull(record, "record");
        StringBuilder out = new StringBuilder(512);
        field(out, "schemaVersion", Integer.toString(record.schemaVersion()));
        field(out, "runKey", record.runKey());
        field(out, "mode", record.mode().name());
        field(out, "rounds", Integer.toString(record.rounds()));
        field(out, "replans", Integer.toString(record.replans()));
        field(out, "collected", Integer.toString(record.collected()));
        field(out, "phase", record.phase());
        field(out, "lastCode", record.lastCode());
        field(out, "updatedAtTick", Long.toString(record.updatedAtTick()));
        field(out, "check.count", Integer.toString(record.checks().size()));
        int index = 0;
        for (BeeRunRecord.Check check : record.checks()) {
            StringBuilder value = new StringBuilder();
            value.append(check.hiveId()).append('|').append(check.dimension()).append('|').append(check.x())
                    .append('|').append(check.y()).append('|').append(check.z()).append('|').append(check.loaded())
                    .append('|').append(check.kind().name()).append('|').append(check.state().name()).append('|')
                    .append(check.conclusion().name()).append('|');
            if (check.issues().isEmpty()) value.append('-');
            else for (int i = 0; i < check.issues().size(); i++) {
                if (i > 0) value.append(',');
                value.append(check.issues().get(i).name());
            }
            value.append('|').append(check.units()).append('|').append(check.observedProducts()).append('|')
                    .append(check.observedAtTick());
            field(out, "check." + index, value.toString());
            index++;
        }
        if (out.length() > 65_536) throw new IllegalArgumentException("run record too large");
        return out.toString();
    }

    public static BeeRunRecord decode(String text) {
        if (text == null || text.isEmpty() || text.length() > 65_536) throw corrupt("empty_or_large");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\0' || c < 0x20 && c != '\n') throw corrupt("control_char");
        }
        String[] lines = text.split("\n", -1);
        if (lines.length == 0 || !lines[0].startsWith("schemaVersion=")) throw corrupt("schema_first");
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (String line : lines) {
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) throw corrupt("line_format");
            String key = line.substring(0, eq);
            String value = line.substring(eq + 1);
            if (key.isEmpty() || key.length() > 64) throw corrupt("key");
            if (values.put(key, value) != null) throw corrupt("duplicate");
        }
        int schema;
        try { schema = Integer.parseInt(required(values, "schemaVersion")); }
        catch (NumberFormatException invalid) { throw corrupt("schema_number"); }
        if (schema > BeeRunRecord.CURRENT_SCHEMA) throw new CodecException(Failure.TOO_NEW, "schema_too_new");
        if (schema < 1) throw corrupt("schema_old");
        for (String header : HEADER) required(values, header);
        int checkCount;
        try { checkCount = Integer.parseInt(required(values, "check.count")); }
        catch (NumberFormatException invalid) { throw corrupt("check_count"); }
        if (checkCount < 0 || checkCount > 32) throw corrupt("check_count_range");
        List<BeeRunRecord.Check> checks = new ArrayList<>();
        for (int i = 0; i < checkCount; i++) checks.add(parseCheck(required(values, "check." + i)));
        for (String key : values.keySet()) {
            if (HEADER.contains(key)) continue;
            if (key.startsWith("check.")) {
                try {
                    int index = Integer.parseInt(key.substring("check.".length()));
                    if (index >= 0 && index < checkCount) continue;
                } catch (NumberFormatException invalid) { }
            }
            throw corrupt("unknown_field");
        }
        try {
            return new BeeRunRecord(schema, required(values, "runKey"), BeeTaskKinds.Mode.valueOf(required(values, "mode")),
                    parseInt(required(values, "rounds")), parseInt(required(values, "replans")),
                    parseInt(required(values, "collected")), required(values, "phase"), values.get("lastCode"),
                    parseLong(required(values, "updatedAtTick")), checks);
        } catch (CodecException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw corrupt("record_validation");
        }
    }

    private static BeeRunRecord.Check parseCheck(String raw) {
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 13) throw corrupt("check_fields");
        try {
            EnumSet<Issue> issues = EnumSet.noneOf(Issue.class);
            if (!"-".equals(parts[9])) {
                for (String token : parts[9].split(",", -1)) {
                    Issue issue = Issue.valueOf(token);
                    if (!issues.add(issue)) throw corrupt("duplicate_issue");
                }
            }
            boolean loaded;
            if ("true".equals(parts[5])) loaded = true;
            else if ("false".equals(parts[5])) loaded = false;
            else throw corrupt("check_bool");
            return new BeeRunRecord.Check(parts[0], parseInt(parts[1]), parseInt(parts[2]), parseInt(parts[3]),
                    parseInt(parts[4]), loaded, BeeHiveKind.valueOf(parts[6]), BeeHiveState.valueOf(parts[7]),
                    BeeHiveInspector.Conclusion.valueOf(parts[8]), new ArrayList<>(issues), parseInt(parts[10]),
                    parseInt(parts[11]), parseLong(parts[12]));
        } catch (CodecException failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw corrupt("check_value");
        }
    }

    private static String required(Map<String, String> values, String key) {
        String value = values.get(key);
        if (value == null) throw corrupt("missing_field");
        return value;
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value); } catch (NumberFormatException invalid) { throw corrupt("integer"); }
    }

    private static long parseLong(String value) {
        try { return Long.parseLong(value); } catch (NumberFormatException invalid) { throw corrupt("long"); }
    }

    private static CodecException corrupt(String detail) { return new CodecException(Failure.CORRUPT, detail); }

    private static void field(StringBuilder out, String key, String value) {
        out.append(key).append('=').append(value).append('\n');
    }
}
