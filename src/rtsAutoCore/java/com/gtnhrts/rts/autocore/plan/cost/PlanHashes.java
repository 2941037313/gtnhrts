package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Pure canonical SHA-256 hashes. Same values always produce the same 64-char lowercase hex;
 * ids, previewOf, elapsedMillis, nodesVisited and diagnostic/display-only differences never
 * enter planHash. No prices, random input, clock or world reads exist here.
 */
public final class PlanHashes {
    public record Diff(boolean changed, List<String> differences) {
        public Diff {
            differences = List.copyOf(Objects.requireNonNull(differences, "differences"));
        }
        public boolean isEmpty() { return !changed; }
        public boolean hasChanges() { return changed; }
    }
    private PlanHashes() { }
    public static String inputHash(PlanRequest request) {
        if (request == null) throw unsupported("request required");
        StringBuilder data = new StringBuilder("r2plan-v1|input|");
        field(data, "generation", request.generation());
        field(data, "worldRevision", request.worldRevision());
        field(data, "goal", request.goal());
        field(data, "confirmedStock", request.confirmedStock());
        field(data, "observation", request.observation());
        field(data, "catalog", encodeCatalog(request.catalog()));
        field(data, "stations", request.stations());
        field(data, "topology", request.topology());
        return hex(data.toString());
    }
    public static String policyHash(PlanPolicy policy, PlanBudget budget) {
        if (policy == null || budget == null) throw unsupported("policy and budget required");
        CostOrderValidator.validate(policy);
        StringBuilder data = new StringBuilder("r2plan-v1|policy|");
        field(data, "policy", encode(policy));
        field(data, "budget", encode(budget));
        return hex(data.toString());
    }
    public static String planHash(Plan plan) {
        if (plan == null) throw unsupported("plan required");
        StringBuilder data = new StringBuilder("r2plan-v1|plan|");
        field(data, "status", plan.status());
        field(data, "goal", plan.goal());
        field(data, "generation", plan.generation());
        field(data, "worldRevision", plan.worldRevision());
        field(data, "inputHash", plan.inputHash());
        field(data, "policyHash", plan.policyHash());
        field(data, "stages", plan.stages());
        field(data, "edges", plan.edges());
        field(data, "baseResourcesUsed", plan.baseResourcesUsed());
        field(data, "shortages", sortedEncoded(plan.shortages()));
        field(data, "diagnostics", sortedEncoded(plan.diagnostics()));
        return hex(data.toString());
    }
    /** Value comparison of route/quantity-bearing fields; lifecycle ids, diagnostics, timing and nodes are ignored. */
    public static Diff diff(Plan preview, Plan recomputed) {
        if (preview == null || recomputed == null) throw unsupported("both plans required");
        List<String> differences = new ArrayList<>();
        if (!Objects.equals(preview.goal(), recomputed.goal())) differences.add("goal");
        if (!Objects.equals(preview.stages(), recomputed.stages())) differences.add("stages");
        if (!Objects.equals(preview.edges(), recomputed.edges())) differences.add("edges");
        if (!Objects.equals(preview.baseResourcesUsed(), recomputed.baseResourcesUsed())) differences.add("baseResourcesUsed");
        return new Diff(!differences.isEmpty(), differences);
    }
    private static String encodeCatalog(RecipeCatalog catalog) {
        if (catalog == null) throw unsupported("catalog required");
        StringBuilder out = new StringBuilder("catalog{");
        field(out, "catalogId", catalog.catalogId());
        field(out, "revision", catalog.revision());
        field(out, "recipes", catalog.recipes());
        out.append('}');
        return out.toString();
    }
    private static List<String> sortedEncoded(Collection<?> source) {
        List<String> values = new ArrayList<>();
        for (Object element : source) values.add(encode(element));
        values.sort(String::compareTo);
        return values;
    }
    private static void field(StringBuilder out, String name, Object value) {
        String encoded = encode(value);
        out.append(name.length()).append(':').append(name).append('=').append(encoded.length()).append(':').append(encoded).append(';');
    }
    private static String encode(Object value) {
        if (value == null) return "null;";
        if (value instanceof ResourceKey key) return "rk:" + encodedString(key.canonical());
        if (value instanceof RecipeId id) return "rid:" + encodedString(id.canonical());
        if (value instanceof String s) return "str:" + encodedString(s);
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long) return value.getClass().getSimpleName() + ":" + value + ";";
        if (value instanceof Float || value instanceof Double) return value.getClass().getSimpleName() + ":" + value + ";";
        if (value instanceof Character c) return "char:" + (int) c + ";";
        if (value instanceof Enum<?> e) return "enum:" + e.getDeclaringClass().getName() + ":" + e.name() + ";";
        if (value instanceof Optional<?> optional)
            return optional.isPresent() ? "opt1:" + encode(optional.get()) : "opt0;";
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, String> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) sorted.put(encode(e.getKey()), encode(e.getValue()));
            StringBuilder out = new StringBuilder("map:" + sorted.size() + "{");
            for (Map.Entry<String, String> e : sorted.entrySet())
                out.append(e.getKey().length()).append(':').append(e.getKey()).append('=')
                        .append(e.getValue().length()).append(':').append(e.getValue()).append(';');
            return out.append('}').toString();
        }
        if (value instanceof Set<?> set) {
            List<String> sorted = new ArrayList<>();
            for (Object element : set) sorted.add(encode(element));
            sorted.sort(String::compareTo);
            StringBuilder out = new StringBuilder("set:" + sorted.size() + "{");
            for (String element : sorted) out.append(element.length()).append(':').append(element).append(';');
            return out.append('}').toString();
        }
        if (value instanceof Collection<?> collection) {
            StringBuilder out = new StringBuilder("list:" + collection.size() + "[");
            for (Object element : collection) {
                String encoded = encode(element);
                out.append(encoded.length()).append(':').append(encoded).append(';');
            }
            return out.append(']').toString();
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            StringBuilder out = new StringBuilder("array:" + length + "[");
            for (int i = 0; i < length; i++) {
                String encoded = encode(Array.get(value, i));
                out.append(encoded.length()).append(':').append(encoded).append(';');
            }
            return out.append(']').toString();
        }
        if (value.getClass().isRecord()) return encodeRecord(value);
        String text = String.valueOf(value);
        return "object:" + value.getClass().getName() + ":" + encodedString(text);
    }
    private static String encodeRecord(Object value) {
        RecordComponent[] components = value.getClass().getRecordComponents();
        StringBuilder out = new StringBuilder("rec:").append(value.getClass().getName()).append('{');
        for (RecordComponent component : components) {
            Object part;
            try {
                part = component.getAccessor().invoke(value);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw unsupported("cannot canonicalize record " + value.getClass().getName() + ": " + failure);
            }
            field(out, component.getName(), part);
        }
        return out.append('}').toString();
    }
    private static String encodedString(String value) {
        return value.length() + ":" + value;
    }
    private static String hex(String canonical) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
    private static IllegalArgumentException unsupported(String detail) {
        return new IllegalArgumentException(CostCodes.UNSUPPORTED + ": " + detail);
    }
}
