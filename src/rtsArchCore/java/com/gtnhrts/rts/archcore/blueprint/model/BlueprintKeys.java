package com.gtnhrts.rts.archcore.blueprint.model;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Frozen blueprint state/privacy key vocabulary. Extensions only append via BlueprintCaptureSpec. */
public final class BlueprintKeys {
    public static final Set<String> GEOMETRIC;
    public static final Set<String> CONFIG_KEYS;
    public static final Set<String> NON_GEOMETRIC;
    public static final Set<String> BE_FIELDS;
    public static final Set<String> FORBIDDEN_ROOTS;
    static {
        GEOMETRIC = set("facing","frontfacing","upwards_facing","cover_face","ae_facing","output_face","cover_faces","connections","axis","half");
        CONFIG_KEYS = set("machineId","tier","recipe","mode","enabled","autoInput","autoOutput","inputMode","outputMode","circuit","voltageTier","parallel","overclock","maintenance");
        LinkedHashSet<String> non = new LinkedHashSet<>(CONFIG_KEYS);
        non.addAll(set("color","signal","display","activity","burnTime","cookTime","progress","tankMode","pumpMode"));
        NON_GEOMETRIC = Collections.unmodifiableSet(non);
        LinkedHashSet<String> be = new LinkedHashSet<>(NON_GEOMETRIC); be.addAll(set("energyMode","tierHint","channel","sideMode"));
        BE_FIELDS = Collections.unmodifiableSet(be);
        FORBIDDEN_ROOTS = set("Items","Inventory","inventory","Fluid","Fluids","fluids","Energy","energy","EU","network","Network","AE","ae","player","Player","owner","Owner","team","uuid","chat","pos","world","dimension");
    }
    private BlueprintKeys() { }
    private static Set<String> set(String... values) { return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(values))); }
    public static String root(String path) {
        if (path == null) return "";
        int dot = path.indexOf('.'); return dot < 0 ? path : path.substring(0, dot);
    }
    public static boolean isForbidden(String path) { return path != null && FORBIDDEN_ROOTS.contains(root(path)); }
    public static boolean isGeometric(String key) { return key != null && (GEOMETRIC.contains(key) || validConn(key)); }
    private static boolean validConn(String key) {
        if (!key.startsWith("conn_")) return false; String f = key.substring(5);
        return f.equals("DOWN") || f.equals("UP") || f.equals("NORTH") || f.equals("SOUTH") || f.equals("WEST") || f.equals("EAST");
    }
    public static boolean isConfig(String key) { return key != null && CONFIG_KEYS.contains(key); }
    public static boolean isNonGeometric(String key) { return key != null && NON_GEOMETRIC.contains(key); }
    public static boolean isAllowedProp(String key) { return !isForbidden(key) && (isGeometric(key) || isNonGeometric(key)); }
    public static boolean isAllowedBeField(String key) { return !isForbidden(key) && (isGeometric(key) || isConfig(key) || BE_FIELDS.contains(key)); }
}
