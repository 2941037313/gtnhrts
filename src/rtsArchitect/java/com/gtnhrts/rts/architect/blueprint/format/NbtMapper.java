package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.BeFieldCodec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys;
import java.util.*;

/** 1.7.10 state/meta, block-state strings, BE allow-list and config projection helpers. */
public final class NbtMapper {
    public static final String UNKNOWN_BLOCK_ID = "gtnhrts:unknown_block";
    private static final Map<Integer, String> LEGACY;
    static {
        LinkedHashMap<Integer, String> m = new LinkedHashMap<>();
        m.put(0, "minecraft:air"); m.put(1, "minecraft:stone"); m.put(2, "minecraft:grass_block");
        m.put(3, "minecraft:dirt"); m.put(4, "minecraft:cobblestone"); m.put(5, "minecraft:oak_planks");
        m.put(7, "minecraft:bedrock"); m.put(8, "minecraft:flowing_water"); m.put(9, "minecraft:water");
        m.put(10, "minecraft:flowing_lava"); m.put(11, "minecraft:lava"); m.put(12, "minecraft:sand");
        m.put(13, "minecraft:gravel"); m.put(14, "minecraft:gold_ore"); m.put(15, "minecraft:iron_ore");
        m.put(16, "minecraft:coal_ore"); m.put(17, "minecraft:oak_log"); m.put(18, "minecraft:oak_leaves");
        m.put(20, "minecraft:glass"); m.put(45, "minecraft:bricks"); m.put(54, "minecraft:chest");
        m.put(61, "minecraft:furnace"); m.put(64, "minecraft:crafting_table"); m.put(79, "minecraft:ice");
        m.put(82, "minecraft:clay"); m.put(85, "minecraft:oak_fence"); m.put(98, "minecraft:stone_bricks");
        LEGACY = Collections.unmodifiableMap(m);
    }
    private NbtMapper() { }

    public static Set<String> standardKnownBlocks() {
        LinkedHashSet<String> known = new LinkedHashSet<>(LEGACY.values());
        known.addAll(Set.of("minecraft:granite","minecraft:diorite","minecraft:andesite","minecraft:oak_slab",
                "minecraft:stone_brick_stairs","minecraft:glass_pane","minecraft:iron_block","minecraft:gold_block",
                "minecraft:diamond_block","minecraft:emerald_block","minecraft:obsidian","minecraft:torch",
                "minecraft:rail","minecraft:redstone_block","minecraft:hopper","minecraft:barrel",
                "minecraft:blast_furnace","minecraft:smoker","minecraft:white_wool","minecraft:oak_trapdoor"));
        return Collections.unmodifiableSet(known);
    }
    public static String legacyBlockName(int id) { return LEGACY.get(id); }

    public record BlockStateText(String blockId, Map<String, String> props) { }
    public static BlockStateText parseBlockState(String text) {
        if (text == null) return null;
        String value = text.trim();
        if (value.isEmpty()) return null;
        int open = value.indexOf('[');
        String id;
        Map<String, String> props = new LinkedHashMap<>();
        if (open < 0) {
            id = value;
            if (value.indexOf(']') >= 0) return null;
        } else {
            if (!value.endsWith("]") || value.indexOf(']') != value.length() - 1) return null;
            id = value.substring(0, open).trim();
            String body = value.substring(open + 1, value.length() - 1).trim();
            if (!body.isEmpty()) {
                for (String pair : body.split(",", -1)) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0 || eq == pair.length() - 1) return null;
                    String key = pair.substring(0, eq).trim();
                    String val = pair.substring(eq + 1).trim();
                    if (key.isEmpty() || val.isEmpty() || key.indexOf('=') >= 0) return null;
                    props.put(key, val);
                }
            }
        }
        if (!validId(id)) return null;
        return new BlockStateText(id, Collections.unmodifiableMap(props));
    }
    public static boolean validId(String id) {
        if (id == null) return false;
        int colon = id.indexOf(':');
        if (colon <= 0 || colon == id.length() - 1 || id.indexOf(':', colon + 1) >= 0) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c == ':' || c == '_' || c == '-' || c == '.' || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) continue;
            if (id.startsWith("minecraft:") || id.startsWith("gtnhrts:") || id.startsWith("test:") || id.startsWith("mod:")) {
                if (c == '/' || (c >= 'A' && c <= 'Z')) continue;
            }
            return false;
        }
        return true;
    }
    public static String formatBlockState(String blockId, Map<String, String> props) {
        if (props == null || props.isEmpty()) return blockId;
        List<String> keys = new ArrayList<>(new TreeMap<>(props).keySet());
        StringBuilder out = new StringBuilder(blockId).append('[');
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) out.append(',');
            out.append(keys.get(i)).append('=').append(props.get(keys.get(i)));
        }
        return out.append(']').toString();
    }

    public record CleanCell(BlueprintCell cell, List<BlueprintIssue> issues, List<FormatDiagnostic> diagnostics) { }
    public static CleanCell clean(String rawBlockId, int meta, Map<String, String> rawProps,
            Map<String, String> rawConfig, Map<String, String> rawBeFields, FormatOptions options, GridPos local) {
        List<BlueprintIssue> issues = new ArrayList<>();
        List<FormatDiagnostic> diagnostics = new ArrayList<>();
        String blockId = rawBlockId == null || rawBlockId.isBlank() ? UNKNOWN_BLOCK_ID : rawBlockId;
        if (!options.isKnownBlock(blockId) && !UNKNOWN_BLOCK_ID.equals(blockId)) {
            diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.UNSUPPORTED_STATE, "unknown_block",
                    "unknown block id: " + blockId));
            issues.add(new BlueprintIssue(BlueprintIssues.UNSUPPORTED_STATE, Optional.of(local), Severity.WARNING,
                    "unknown block id: " + blockId));
            blockId = UNKNOWN_BLOCK_ID;
        }
        TreeMap<String, String> props = new TreeMap<>();
        if (rawProps != null) for (Map.Entry<String, String> e : rawProps.entrySet()) {
            String key = e.getKey(); String value = e.getValue();
            if (key == null || value == null) continue;
            if (BlueprintKeys.isForbidden(key)) {
                drop(diagnostics, issues, local, key);
            } else if (!BlueprintKeys.isAllowedProp(key)) {
                // Preserve unknown direction/property instead of guessing; validator will keep it visible as blocked state.
                props.put(key, value);
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.UNSUPPORTED_STATE, "unknown_property",
                        "unknown property: " + key));
                issues.add(new BlueprintIssue(BlueprintIssues.UNSUPPORTED_STATE, Optional.of(local), Severity.WARNING,
                        "unknown property preserved: " + key));
            } else props.put(key, value);
        }
        TreeMap<String, String> config = new TreeMap<>();
        if (rawConfig != null) for (Map.Entry<String, String> e : rawConfig.entrySet()) {
            String key = e.getKey(); String value = e.getValue();
            if (key == null || value == null) continue;
            if (BlueprintKeys.isForbidden(key) || !BlueprintKeys.isConfig(key)) {
                drop(diagnostics, issues, local, key); continue;
            }
            config.put(key, value);
        }
        TreeMap<String, String> be = new TreeMap<>();
        if (rawBeFields != null) for (Map.Entry<String, String> e : rawBeFields.entrySet()) {
            String key = e.getKey(); String value = e.getValue();
            if (key == null || value == null) continue;
            if (BlueprintKeys.isForbidden(key) || !BlueprintKeys.isAllowedBeField(key) || BlueprintKeys.isConfig(key)
                    || BeFieldCodec.validationCode(value, options.limits().maxNbtDepth()) != null) {
                drop(diagnostics, issues, local, key); continue;
            }
            be.put(key, value);
        }
        BlueprintCell cell = new BlueprintCell(local, blockId, Math.max(0, Math.min(meta, 32767)),
                props, config, be, List.of(StructureRole.ANY));
        return new CleanCell(cell, List.copyOf(issues), List.copyOf(diagnostics));
    }
    private static void drop(List<FormatDiagnostic> diagnostics, List<BlueprintIssue> issues, GridPos local, String key) {
        diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped",
                "dropped field: " + key));
        issues.add(new BlueprintIssue(BlueprintIssues.WARN_BE_FIELD_DROPPED, Optional.of(local), Severity.WARNING,
                "dropped field: " + key));
    }

    public static Map<String, String> configFromNbt(Map<String, NbtTag> nbt, GridPos local,
            List<FormatDiagnostic> diagnostics) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (nbt == null) return out;
        for (Map.Entry<String, NbtTag> e : new TreeMap<>(nbt).entrySet()) {
            String key = e.getKey();
            if (BlueprintKeys.isForbidden(key)) {
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped",
                        "forbidden field: " + key)); continue;
            }
            if (!BlueprintKeys.isConfig(key)) continue;
            String text = primitiveText(e.getValue());
            if (text != null) out.put(key, text);
            else diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_CONFIG_UNREADABLE, "config_unknown",
                    "unreadable config tag: " + key));
        }
        return out;
    }
    public static Map<String, String> beFieldsFromNbt(Map<String, NbtTag> nbt, GridPos local,
            List<FormatDiagnostic> diagnostics) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        if (nbt == null) return out;
        for (Map.Entry<String, NbtTag> e : new TreeMap<>(nbt).entrySet()) {
            String key = e.getKey();
            if (BlueprintKeys.isForbidden(key)) {
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_BE_FIELD_DROPPED, "be_field_dropped",
                        "forbidden field: " + key)); continue;
            }
            if (!BlueprintKeys.isAllowedBeField(key) || BlueprintKeys.isConfig(key)) continue;
            String typed = tagToBeField(e.getValue());
            if (typed == null) {
                diagnostics.add(FormatDiagnostic.warning(BlueprintIssues.WARN_CONFIG_UNREADABLE, "config_unknown",
                        "unreadable BE field: " + key)); continue;
            }
            out.put(key, typed);
        }
        return out;
    }
    public static String primitiveText(NbtTag tag) {
        if (tag == null) return null;
        return switch (tag.type()) {
            case STRING -> tag.asString();
            case BYTE -> Byte.toString(tag.asByte());
            case SHORT -> Short.toString(tag.asShort());
            case INT -> Integer.toString(tag.asInt());
            case LONG -> Long.toString(tag.asLong());
            case FLOAT -> Float.toString(tag.asFloat());
            case DOUBLE -> Double.toString(tag.asDouble());
            default -> null;
        };
    }
    public static String tagToBeField(NbtTag tag) {
        try {
            BeFieldCodec.Tagged tagged = nbtToTagged(tag, 1, 32);
            return BeFieldCodec.encode(tagged);
        } catch (RuntimeException failure) {
            return null;
        }
    }
    private static BeFieldCodec.Tagged nbtToTagged(NbtTag tag, int depth, int maxDepth) {
        if (tag == null) throw new IllegalArgumentException("null tag");
        if (depth > maxDepth) throw new IllegalArgumentException("depth");
        return switch (tag.type()) {
            case BYTE -> BeFieldCodec.byteValue(tag.asByte());
            case SHORT -> BeFieldCodec.shortValue(tag.asShort());
            case INT -> BeFieldCodec.intValue(tag.asInt());
            case LONG -> BeFieldCodec.longValue(tag.asLong());
            case FLOAT -> BeFieldCodec.floatValue(tag.asFloat());
            case DOUBLE -> BeFieldCodec.doubleValue(tag.asDouble());
            case STRING -> BeFieldCodec.stringValue(tag.asString());
            case COMPOUND -> {
                TreeMap<String, BeFieldCodec.Tagged> map = new TreeMap<>();
                for (Map.Entry<String, NbtTag> e : tag.asCompound().entrySet())
                    map.put(e.getKey(), nbtToTagged(e.getValue(), depth + 1, maxDepth));
                yield BeFieldCodec.compoundValue(map);
            }
            case LIST -> {
                if (tag.listElementType() == NbtTag.Type.END) yield BeFieldCodec.listValue(List.of());
                List<BeFieldCodec.Tagged> list = new ArrayList<>();
                for (NbtTag element : tag.asList()) list.add(nbtToTagged(element, depth + 1, maxDepth));
                yield BeFieldCodec.listValue(list);
            }
            default -> throw new IllegalArgumentException("unsupported NBT tag for beField: " + tag.type());
        };
    }
    public static NbtTag beFieldToNbt(String typed) {
        BeFieldCodec.Tagged tag = BeFieldCodec.decode(typed, 32);
        return taggedToNbt(tag);
    }
    @SuppressWarnings("unchecked")
    private static NbtTag taggedToNbt(BeFieldCodec.Tagged tag) {
        return switch (tag.type()) {
            case "byte" -> NbtTag.ofByte(((Number) tag.value()).intValue());
            case "short" -> NbtTag.ofShort(((Number) tag.value()).intValue());
            case "int" -> NbtTag.ofInt(((Number) tag.value()).intValue());
            case "long" -> NbtTag.ofLong(((Number) tag.value()).longValue());
            case "float" -> NbtTag.ofFloat(((Number) tag.value()).floatValue());
            case "double" -> NbtTag.ofDouble(((Number) tag.value()).doubleValue());
            case "bool" -> NbtTag.ofByte(((Boolean) tag.value()) ? 1 : 0);
            case "string" -> NbtTag.ofString((String) tag.value());
            case "compound" -> {
                LinkedHashMap<String, NbtTag> map = new LinkedHashMap<>();
                for (Map.Entry<String, BeFieldCodec.Tagged> e : ((Map<String, BeFieldCodec.Tagged>) tag.value()).entrySet())
                    map.put(e.getKey(), taggedToNbt(e.getValue()));
                yield NbtTag.ofCompound(map);
            }
            case "list" -> {
                List<BeFieldCodec.Tagged> raw = (List<BeFieldCodec.Tagged>) tag.value();
                List<NbtTag> converted = new ArrayList<>();
                NbtTag.Type elementType = null;
                for (BeFieldCodec.Tagged element : raw) {
                    NbtTag nbt = taggedToNbt(element);
                    if (elementType == null) elementType = nbt.type();
                    if (nbt.type() != elementType) {
                        // Heterogeneous typed JSON lists cannot be represented by one NBT list tag; fall back to string payloads.
                        List<NbtTag> strings = new ArrayList<>();
                        for (BeFieldCodec.Tagged t : raw) strings.add(NbtTag.ofString(BeFieldCodec.encode(t)));
                        yield NbtTag.ofList(NbtTag.Type.STRING, strings);
                    }
                    converted.add(nbt);
                }
                if (elementType == null) yield NbtTag.ofList(NbtTag.Type.BYTE, List.of());
                yield NbtTag.ofList(elementType, converted);
            }
            default -> throw new IllegalArgumentException("unsupported typed BE tag: " + tag.type());
        };
    }

    public static BlueprintAnchor defaultAnchor() {
        return new BlueprintAnchor(new Pivot(new GridPos(0, 0, 0)), Optional.empty());
    }
}
