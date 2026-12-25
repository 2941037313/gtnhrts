package com.gtnhrts.rts.autocore.policy;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict canonical codec for v1 policy rules; unknown fields, types and bounds are rejected. */
public final class PolicyCodec implements Codec<PolicyRules> {
    public static final int DATA_VERSION = 1;
    public static final int MAX_BYTES = 1024 * 1024;
    public static final int MAX_RECORDS = 4096;
    private static final Set<String> ROOT_FIELDS = Set.of("regions", "storageRules", "machineRules", "settings");

    @Override
    public int dataVersion() {
        return DATA_VERSION;
    }

    @Override
    public Json encode(EncodeContext ctx, PolicyRules value) {
        if (value == null) throw new DataCodecException("$", "policy rules required");
        if (recordCount(value) > MAX_RECORDS) throw new DataCodecException("$", "too many policy records");
        LinkedHashMap<String, Json> root = new LinkedHashMap<>();
        List<Json> regions = new ArrayList<>();
        for (PolicyRegion r : value.regions()) {
            LinkedHashMap<String, Json> o = new LinkedHashMap<>();
            o.put("id", str(r.id()));
            o.put("kind", str(r.kind().name()));
            o.put("dimension", num(r.dimension()));
            o.put("minX", num(r.box().minX()));
            o.put("minY", num(r.box().minY()));
            o.put("minZ", num(r.box().minZ()));
            o.put("maxX", num(r.box().maxX()));
            o.put("maxY", num(r.box().maxY()));
            o.put("maxZ", num(r.box().maxZ()));
            o.put("targetMask", str(r.targetMask().name()));
            o.put("listMode", str(r.listMode().name()));
            o.put("enabled", new Json.Bool(r.enabled()));
            regions.add(new Json.Obj(o));
        }
        root.put("regions", new Json.Arr(regions));
        List<Json> storage = new ArrayList<>();
        for (StorageRule r : value.storageRules()) {
            LinkedHashMap<String, Json> o = new LinkedHashMap<>();
            o.put("storageKey", str(r.storageKey()));
            o.put("dimension", num(r.dimension()));
            o.put("listMode", str(r.listMode().name()));
            o.put("accessMode", str(r.accessMode().name()));
            storage.add(new Json.Obj(o));
        }
        root.put("storageRules", new Json.Arr(storage));
        List<Json> machines = new ArrayList<>();
        for (MachineRule r : value.machineRules()) {
            LinkedHashMap<String, Json> o = new LinkedHashMap<>();
            o.put("machineKey", str(r.machineKey()));
            o.put("dimension", num(r.dimension()));
            o.put("listMode", str(r.listMode().name()));
            machines.add(new Json.Obj(o));
        }
        root.put("machineRules", new Json.Arr(machines));
        List<Json> settings = new ArrayList<>();
        for (PolicySettings s : value.settings()) {
            LinkedHashMap<String, Json> o = new LinkedHashMap<>();
            o.put("dimension", num(s.dimension()));
            o.put("allowAe2Wireless", new Json.Bool(s.allowAe2Wireless()));
            o.put("allowLpRequestTable", new Json.Bool(s.allowLpRequestTable()));
            o.put("legacyMachineMode", str(s.legacyMachineMode()));
            settings.add(new Json.Obj(o));
        }
        root.put("settings", new Json.Arr(settings));
        Json.Obj result = new Json.Obj(root);
        if (estimateBytes(result) > MAX_BYTES) throw new DataCodecException("$", "encoded policy exceeds limit");
        return result;
    }

    @Override
    public PolicyRules decode(DecodeContext ctx, Json json) {
        Map<String, Json> root = object(json, "$", ROOT_FIELDS);
        List<PolicyRegion> regions = new ArrayList<>();
        List<Json> regionNodes = array(root.get("regions"), "$.regions", MAX_RECORDS);
        for (int i = 0; i < regionNodes.size(); i++) {
            String path = "$.regions[" + i + "]";
            Map<String, Json> o = object(regionNodes.get(i), path, Set.of("id", "kind", "dimension",
                    "minX", "minY", "minZ", "maxX", "maxY", "maxZ", "targetMask", "listMode", "enabled"));
            try {
                regions.add(new PolicyRegion(string(o.get("id"), path + ".id"),
                        enumValue(RegionKind.class, string(o.get("kind"), path + ".kind"), path + ".kind"),
                        integer(o.get("dimension"), path + ".dimension"),
                        new PolicyBox(integer(o.get("minX"), path + ".minX"),
                                integer(o.get("minY"), path + ".minY"),
                                integer(o.get("minZ"), path + ".minZ"),
                                integer(o.get("maxX"), path + ".maxX"),
                                integer(o.get("maxY"), path + ".maxY"),
                                integer(o.get("maxZ"), path + ".maxZ")),
                        enumValue(TargetMask.class, string(o.get("targetMask"), path + ".targetMask"),
                                path + ".targetMask"),
                        enumValue(ListMode.class, string(o.get("listMode"), path + ".listMode"),
                                path + ".listMode"),
                        bool(o.get("enabled"), path + ".enabled")));
            } catch (IllegalArgumentException invalid) {
                throw new DataCodecException(path, "invalid policy region");
            }
        }
        List<StorageRule> storage = new ArrayList<>();
        List<Json> storageNodes = array(root.get("storageRules"), "$.storageRules", MAX_RECORDS);
        for (int i = 0; i < storageNodes.size(); i++) {
            String path = "$.storageRules[" + i + "]";
            Map<String, Json> o = object(storageNodes.get(i), path,
                    Set.of("storageKey", "dimension", "listMode", "accessMode"));
            try {
                storage.add(new StorageRule(string(o.get("storageKey"), path + ".storageKey"),
                        integer(o.get("dimension"), path + ".dimension"),
                        enumValue(ListMode.class, string(o.get("listMode"), path + ".listMode"),
                                path + ".listMode"),
                        enumValue(AccessMode.class, string(o.get("accessMode"), path + ".accessMode"),
                                path + ".accessMode")));
            } catch (IllegalArgumentException invalid) {
                throw new DataCodecException(path, "invalid storage rule");
            }
        }
        List<MachineRule> machines = new ArrayList<>();
        List<Json> machineNodes = array(root.get("machineRules"), "$.machineRules", MAX_RECORDS);
        for (int i = 0; i < machineNodes.size(); i++) {
            String path = "$.machineRules[" + i + "]";
            Map<String, Json> o = object(machineNodes.get(i), path, Set.of("machineKey", "dimension", "listMode"));
            try {
                machines.add(new MachineRule(string(o.get("machineKey"), path + ".machineKey"),
                        integer(o.get("dimension"), path + ".dimension"),
                        enumValue(ListMode.class, string(o.get("listMode"), path + ".listMode"),
                                path + ".listMode")));
            } catch (IllegalArgumentException invalid) {
                throw new DataCodecException(path, "invalid machine rule");
            }
        }
        List<PolicySettings> settings = new ArrayList<>();
        List<Json> settingNodes = array(root.get("settings"), "$.settings", MAX_RECORDS);
        for (int i = 0; i < settingNodes.size(); i++) {
            String path = "$.settings[" + i + "]";
            Map<String, Json> o = object(settingNodes.get(i), path,
                    Set.of("dimension", "allowAe2Wireless", "allowLpRequestTable", "legacyMachineMode"));
            try {
                settings.add(new PolicySettings(integer(o.get("dimension"), path + ".dimension"),
                        bool(o.get("allowAe2Wireless"), path + ".allowAe2Wireless"),
                        bool(o.get("allowLpRequestTable"), path + ".allowLpRequestTable"),
                        string(o.get("legacyMachineMode"), path + ".legacyMachineMode")));
            } catch (IllegalArgumentException invalid) {
                throw new DataCodecException(path, "invalid policy settings");
            }
        }
        if ((long) regions.size() + storage.size() + machines.size() + settings.size() > MAX_RECORDS) {
            throw new DataCodecException("$", "too many policy records");
        }
        try {
            return new PolicyRules(regions, storage, machines, settings);
        } catch (IllegalArgumentException invalid) {
            throw new DataCodecException("$", "invalid or duplicate policy rule");
        }
    }

    private static int recordCount(PolicyRules rules) {
        return rules.regions().size() + rules.storageRules().size() + rules.machineRules().size()
                + rules.settings().size();
    }

    private static long estimateBytes(Json value) {
        if (value instanceof Json.Obj obj) {
            long sum = 2;
            for (Map.Entry<String, Json> e : obj.fields().entrySet()) {
                sum += e.getKey().length() + 4L + estimateBytes(e.getValue());
                if (sum > MAX_BYTES) return sum;
            }
            return sum;
        }
        if (value instanceof Json.Arr arr) {
            long sum = 2;
            for (Json item : arr.items()) {
                sum += 1 + estimateBytes(item);
                if (sum > MAX_BYTES) return sum;
            }
            return sum;
        }
        if (value instanceof Json.Str str) return str.value().length() * 2L + 2L;
        if (value instanceof Json.Num num) return num.value().toString().length() + 1L;
        if (value instanceof Json.Bool) return 4L;
        return 4L;
    }

    private static Json.Str str(String value) {
        return new Json.Str(value);
    }

    private static Json.Num num(int value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    private static Map<String, Json> object(Json value, String path, Set<String> required) {
        if (!(value instanceof Json.Obj obj)) throw new DataCodecException(path, "object required");
        for (String key : required) {
            if (!obj.fields().containsKey(key)) throw new DataCodecException(path + "." + key, "missing field");
        }
        for (String key : obj.fields().keySet()) {
            if (!required.contains(key)) throw new DataCodecException(path + "." + key, "unknown field");
        }
        return obj.fields();
    }

    private static List<Json> array(Json value, String path, int limit) {
        if (!(value instanceof Json.Arr arr)) throw new DataCodecException(path, "array required");
        if (arr.items().size() > limit) throw new DataCodecException(path, "too many items");
        return arr.items();
    }

    private static String string(Json value, String path) {
        if (!(value instanceof Json.Str str)) throw new DataCodecException(path, "string required");
        if (str.value().length() > 128) throw new DataCodecException(path, "string too long");
        return str.value();
    }

    private static boolean bool(Json value, String path) {
        if (!(value instanceof Json.Bool bool)) throw new DataCodecException(path, "boolean required");
        return bool.value();
    }

    private static int integer(Json value, String path) {
        if (!(value instanceof Json.Num num)) throw new DataCodecException(path, "integer required");
        try {
            return num.value().intValueExact();
        } catch (ArithmeticException invalid) {
            throw new DataCodecException(path, "integer out of range");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String text, String path) {
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException invalid) {
            throw new DataCodecException(path, "unknown enum value");
        }
    }
}
