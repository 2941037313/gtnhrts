package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Frozen ordering, C06 code mapping, Chebyshev range and deterministic hash helpers. */
public final class ProjectionRules {
    public static final String CODE_CONFLICT = "RTS-BLD-005";
    public static final String CODE_DIMENSION_MISMATCH = "RTS-BLD-015";
    public static final String CODE_CHUNK_UNLOADED = "RTS-BLD-016";
    public static final String CODE_PROTECTION_DENIED = "RTS-BLD-017";
    public static final String CODE_PROTECTION_UNKNOWN = "RTS-BLD-018";
    public static final String CODE_TARGET_STALE = "RTS-BLD-019";
    public static final String CODE_BUILD_BLOCKED = "RTS-BLD-032";
    public static final String CODE_MATERIAL_SHORTAGE = "RTS-BLD-033";
    public static final String CODE_PLAN_STALE = "RTS-BLD-035";
    public static final Comparator<GridPos> TARGET_ORDER = Comparator.comparingInt(GridPos::x)
            .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z);
    public static final Comparator<ItemKey> ITEM_ORDER = Comparator.comparing(ItemKey::canonical);
    private ProjectionRules() { }
    public static long chebyshev(GridPos a, GridPos b) {
        Objects.requireNonNull(a, "a"); Objects.requireNonNull(b, "b");
        return Math.max(Math.abs((long) a.x() - b.x()), Math.max(Math.abs((long) a.y() - b.y()), Math.abs((long) a.z() - b.z())));
    }
    public static boolean inRange(GridPos observer, int rangeBlocks, GridPos target) {
        return rangeBlocks < 0 || chebyshev(observer, target) <= rangeBlocks;
    }
    public static boolean isAir(BlockIdentity identity) {
        if (identity == null) return false;
        String id = identity.blockId();
        return id.equals("minecraft:air") || id.endsWith(":air") || id.equals("minecraft:cave_air");
    }
    public static String codeFor(ProjectionReason reason) {
        Objects.requireNonNull(reason, "reason");
        return switch (reason) {
            case NONE, ACTIONABLE, ALREADY_MATCHED, KEEP, OUT_OF_RANGE -> "";
            case MISSING_MATERIAL, STOCK_UNKNOWN -> CODE_MATERIAL_SHORTAGE;
            case CONFIG_MISMATCH -> CODE_TARGET_STALE;
            case CONFIG_UNREADABLE, OCCUPIED, TARGET_OCCUPIED, VERIFY_MISMATCH -> CODE_BUILD_BLOCKED;
            case CHUNK_UNLOADED -> CODE_CHUNK_UNLOADED;
            case PROTECTION_DENIED -> CODE_PROTECTION_DENIED;
            case PROTECTION_UNKNOWN -> CODE_PROTECTION_UNKNOWN;
            case CONFLICT -> CODE_CONFLICT;
            case TARGET_STALE -> CODE_TARGET_STALE;
            case DIMENSION_MISMATCH -> CODE_DIMENSION_MISMATCH;
            case STALE_PLAN -> CODE_PLAN_STALE;
        };
    }
    public static String baseDetail(ProjectionReason reason) {
        return switch (reason) {
            case STOCK_UNKNOWN -> "stock-unknown";
            case NONE, ACTIONABLE -> "";
            default -> reason.name().toLowerCase(Locale.ROOT).replace('_', '-');
        };
    }
    public static Severity severityFor(ProjectionReason reason) {
        return switch (reason) {
            case STALE_PLAN, DIMENSION_MISMATCH, CONFLICT, PROTECTION_DENIED, PROTECTION_UNKNOWN,
                    OCCUPIED, TARGET_OCCUPIED, VERIFY_MISMATCH, CONFIG_UNREADABLE, TARGET_STALE -> Severity.BLOCKER;
            case MISSING_MATERIAL, STOCK_UNKNOWN, CHUNK_UNLOADED, CONFIG_MISMATCH -> Severity.WARNING;
            default -> Severity.INFO;
        };
    }
    public static String sha256Hex(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public static String modelHash(String planId, String planHash, long worldRevision, int dimension,
            Collection<ProjectionCell> cells, Map<ItemKey, Integer> required, Map<ItemKey, Integer> available,
            Map<ItemKey, Integer> missing, List<GridPos> blocked, boolean stale, boolean materialKnown,
            List<ProjectionIssue> issues) {
        StringBuilder out = new StringBuilder();
        field(out, planId); field(out, planHash); field(out, Long.toString(worldRevision));
        field(out, Integer.toString(dimension));
        List<ProjectionCell> ordered = new ArrayList<>(cells);
        ordered.sort(Comparator.comparing(ProjectionCell::target, TARGET_ORDER).thenComparingInt(ProjectionCell::stepIndex));
        field(out, Integer.toString(ordered.size()));
        for (ProjectionCell c : ordered) {
            field(out, coords(c.target())); field(out, coords(c.sourceLocal())); field(out, Integer.toString(c.copyIndex()));
            field(out, Integer.toString(c.stepIndex())); field(out, c.stepKind() == null ? "" : c.stepKind().name());
            field(out, c.action() == null ? "" : c.action().name()); field(out, c.expectedBlockId()); field(out, Integer.toString(c.expectedMeta()));
            field(out, mapText(c.expectedConfig())); field(out, c.role() == null ? "" : c.role().name()); field(out, c.group());
            field(out, c.status().name()); field(out, c.reason().name()); field(out, c.code()); field(out, c.detail());
        }
        items(out, required); items(out, available); items(out, missing);
        for (GridPos p : blocked) field(out, coords(p));
        field(out, Boolean.toString(stale)); field(out, Boolean.toString(materialKnown));
        List<ProjectionIssue> orderedIssues = new ArrayList<>(issues);
        orderedIssues.sort(Comparator.comparing(ProjectionIssue::code).thenComparing(i -> i.target().map(ProjectionRules::coords).orElse(""))
                .thenComparing(ProjectionIssue::detail));
        for (ProjectionIssue i : orderedIssues) {
            field(out, i.code()); field(out, i.severity().name()); field(out, i.target().map(ProjectionRules::coords).orElse("")); field(out, i.detail());
        }
        return sha256Hex(out.toString());
    }
    private static void items(StringBuilder out, Map<ItemKey, Integer> map) {
        List<ItemKey> keys = new ArrayList<>(map.keySet()); keys.sort(ITEM_ORDER);
        field(out, Integer.toString(keys.size()));
        for (ItemKey key : keys) { field(out, key.canonical()); field(out, Integer.toString(map.get(key))); }
    }
    private static String mapText(Map<String, String> map) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(map).entrySet()) {
            field(b, e.getKey()); field(b, e.getValue());
        }
        return b.toString();
    }
    private static void field(StringBuilder out, String value) {
        String v = value == null ? "" : value;
        out.append(v.length()).append(':').append(v).append('|');
    }
    public static String coords(GridPos p) { return p.x() + "," + p.y() + "," + p.z(); }
}
