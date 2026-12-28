package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildStepKind;
import com.gtnhrts.rts.api.build.PlacementCell;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Frozen eight-key instruction argument group; never inlines cells, coordinates or secrets. */
public record BuildInstructionArgs(String orderId, String planId, String planHash, int stageIndex, int stepIndex,
        String stepKind, long worldRevision, String cellsDigest) {
    public static final List<String> KEYS = List.of("orderId", "planId", "planHash", "stageIndex", "stepIndex",
            "stepKind", "worldRevision", "cellsDigest");

    public BuildInstructionArgs {
        requireText(orderId, "orderId");
        requireText(planId, "planId");
        requireText(planHash, "planHash");
        if (stageIndex < 0 || stepIndex < 0) throw new IllegalArgumentException("negative stage/step index");
        BuildStepKind.valueOf(Objects.requireNonNull(stepKind, "stepKind"));
        if (worldRevision < 0L) throw new IllegalArgumentException("worldRevision must be >= 0");
        requireText(cellsDigest, "cellsDigest");
    }

    public Map<String, String> asMap() {
        return toMap();
    }

    /** Same frozen map under a non-Gson-like name for production callers. */
    public Map<String, String> toMap() {
        LinkedHashMap<String, String> map = new LinkedHashMap<>();
        map.put("orderId", orderId);
        map.put("planId", planId);
        map.put("planHash", planHash);
        map.put("stageIndex", Integer.toString(stageIndex));
        map.put("stepIndex", Integer.toString(stepIndex));
        map.put("stepKind", stepKind);
        map.put("worldRevision", Long.toString(worldRevision));
        map.put("cellsDigest", cellsDigest);
        return java.util.Collections.unmodifiableMap(map);
    }

    public static BuildInstructionArgs parse(Map<String, String> source) {
        Objects.requireNonNull(source, "source");
        if (!source.keySet().equals(new java.util.LinkedHashSet<>(KEYS)))
            throw new IllegalArgumentException("instruction args must contain exactly the eight frozen keys");
        try {
            return new BuildInstructionArgs(required(source, "orderId"), required(source, "planId"),
                    required(source, "planHash"), Integer.parseInt(required(source, "stageIndex")),
                    Integer.parseInt(required(source, "stepIndex")), required(source, "stepKind"),
                    Long.parseLong(required(source, "worldRevision")), required(source, "cellsDigest"));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid numeric instruction argument");
        }
    }

    public static String cellsDigest(BuildStep step) {
        Objects.requireNonNull(step, "step");
        StringBuilder out = new StringBuilder("r2-build-cells-v1|");
        field(out, Integer.toString(step.cells().size()));
        for (PlacementCell cell : step.cells()) {
            field(out, cell.target().x() + "," + cell.target().y() + "," + cell.target().z());
            field(out, cell.action().name());
            field(out, cell.expectedBlockId());
            field(out, Integer.toString(cell.expectedMeta()));
            TreeMap<String, String> config = new TreeMap<>(cell.expectedConfig());
            field(out, Integer.toString(config.size()));
            for (Map.Entry<String, String> entry : config.entrySet()) {
                field(out, entry.getKey());
                field(out, entry.getValue());
            }
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(out.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String required(Map<String, String> source, String key) {
        String value = source.get(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing/blank " + key);
        return value;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    private static void field(StringBuilder out, String value) {
        String safe = value == null ? "" : value;
        out.append(safe.length()).append(':').append(safe).append('|');
    }
}
