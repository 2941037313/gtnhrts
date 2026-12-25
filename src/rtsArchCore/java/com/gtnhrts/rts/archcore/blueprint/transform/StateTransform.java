package com.gtnhrts.rts.archcore.blueprint.transform;

import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.Face;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.archcore.blueprint.model.BeFieldCodec;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintIssues;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure geometry-property transformation over one cell. Canonical outputs: single faces and face
 * sets are uppercase enum names in Face declaration order; axis is lowercase x/y/z; half uses UP/DOWN.
 */
public final class StateTransform {
    public record Result(BlueprintCell cell, List<BlueprintIssue> issues) {
        public Result { issues = List.copyOf(issues); }
        public boolean valid() { return issues.stream().noneMatch(BlueprintIssues::isBlocking); }
    }
    private static final String[] SINGLE_FACES = {"facing","frontfacing","upwards_facing","cover_face","ae_facing","output_face"};
    private StateTransform() { }
    private static Face face(String value) {
        if (value == null) return null;
        try { return Face.valueOf(value.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
    }
    private static void bad(List<BlueprintIssue> issues, BlueprintCell cell, String what) {
        issues.add(BlueprintIssues.blocker(BlueprintIssues.UNSUPPORTED_STATE, cell.local(), what));
    }
    private static boolean isSingleFace(String key) { for (String s : SINGLE_FACES) if (s.equals(key)) return true; return false; }
    private static String keyAfter(Transform t, String key, List<BlueprintIssue> issues, BlueprintCell cell) {
        if (!key.startsWith("conn_")) return key;
        Face f = face(key.substring(5)); if (f == null) { bad(issues, cell, "unsupported conn key: " + key); return null; }
        return "conn_" + TransformMath.faceAfter(t, f).name();
    }
    private static String valueAfter(Transform t, String key, String value, List<BlueprintIssue> issues, BlueprintCell cell) {
        if (key.startsWith("conn_")) {
            if (value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false")) return value.toLowerCase(Locale.ROOT);
            bad(issues, cell, "non-boolean conn value: " + key); return null;
        }
        if (isSingleFace(key)) {
            Face f = face(value); if (f == null) { bad(issues, cell, "unsupported face value for " + key); return null; }
            return TransformMath.faceAfter(t, f).name();
        }
        if (key.equals("cover_faces") || key.equals("connections")) {
            if (value.trim().isEmpty()) return "";
            TreeSet<Face> faces = new TreeSet<>();
            for (String part : value.split(",", -1)) { Face f = face(part); if (f == null) { bad(issues, cell, "unsupported face in " + key); return null; } faces.add(TransformMath.faceAfter(t, f)); }
            StringBuilder b = new StringBuilder(); for (Face f : faces) { if (b.length() > 0) b.append(','); b.append(f.name()); } return b.toString();
        }
        if (key.equals("axis")) {
            try { return TransformMath.axisAfter(t, value); } catch (IllegalArgumentException invalid) { bad(issues, cell, "unsupported axis value"); return null; }
        }
        if (key.equals("half")) {
            String v = value.trim().toUpperCase(Locale.ROOT);
            Face f = switch (v) { case "UP", "TOP" -> Face.UP; case "DOWN", "BOTTOM" -> Face.DOWN; default -> null; };
            if (f == null) { bad(issues, cell, "unsupported half value"); return null; }
            Face after = TransformMath.faceAfter(t, f);
            if (after != Face.UP && after != Face.DOWN) { bad(issues, cell, "half lands on a horizontal face"); return null; }
            return after.name();
        }
        return value;
    }
    public static Result transform(BlueprintCell cell, Transform transform) {
        Objects.requireNonNull(cell, "cell");
        List<BlueprintIssue> issues = new ArrayList<>();
        String badTransform = TransformMath.validate(transform);
        if (badTransform != null) { issues.add(BlueprintIssues.blocker(badTransform, cell.local(), "invalid transform")); return new Result(cell, issues); }
        TreeMap<String,String> props = new TreeMap<>(), config = new TreeMap<>(), be = new TreeMap<>();
        for (Map.Entry<String,String> e : new TreeMap<>(cell.props()).entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (!BlueprintKeys.isAllowedProp(k)) { bad(issues, cell, "props key not allowed: " + k); continue; }
            if (!BlueprintKeys.isGeometric(k)) { props.put(k, v); continue; }
            String nk = keyAfter(transform, k, issues, cell), nv = nk == null ? null : valueAfter(transform, nk, v, issues, cell);
            if (nk != null && nv != null) props.put(nk, nv);
        }
        for (Map.Entry<String,String> e : new TreeMap<>(cell.config()).entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (!BlueprintKeys.isGeometric(k)) { config.put(k, v); continue; }
            String nk = keyAfter(transform, k, issues, cell), nv = nk == null ? null : valueAfter(transform, nk, v, issues, cell);
            if (nk != null && nv != null) config.put(nk, nv);
        }
        for (Map.Entry<String,String> e : new TreeMap<>(cell.beFields()).entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (!BlueprintKeys.isGeometric(k)) { be.put(k, v); continue; }
            String nk = keyAfter(transform, k, issues, cell); if (nk == null) continue;
            try {
                BeFieldCodec.Tagged tag = BeFieldCodec.decode(v, 32);
                if (!tag.type().equals("string")) { bad(issues, cell, "geometry beField must be typed string: " + k); continue; }
                String nv = valueAfter(transform, nk, (String) tag.value(), issues, cell);
                if (nv != null) be.put(nk, BeFieldCodec.encode(BeFieldCodec.stringValue(nv)));
            } catch (RuntimeException invalid) { bad(issues, cell, "invalid geometry beField: " + k); }
        }
        if (issues.stream().anyMatch(BlueprintIssues::isBlocking)) return new Result(cell, issues);
        if (transform.forward() == Face.SOUTH && transform.up() == Face.UP && transform.mirrorMask() == 0) return new Result(cell, issues);
        return new Result(new BlueprintCell(cell.local(), cell.blockId(), cell.meta(), props, config, be, cell.roles()), issues);
    }
}
