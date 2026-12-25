package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.Blueprint;
import com.gtnhrts.rts.api.blueprint.BlueprintAnchor;
import com.gtnhrts.rts.api.blueprint.BlueprintCell;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Deterministic SHA-256 content digest, independent of name/id/source metadata and issues. */
public final class BlueprintDigest {
    private BlueprintDigest() { }
    public static String sha256(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest(bytes));
        } catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("SHA-256 unavailable", failure); }
    }
    private static String hex(byte[] bytes) {
        StringBuilder b = new StringBuilder(bytes.length * 2);
        for (byte x : bytes) b.append(Character.forDigit((x >>> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return b.toString();
    }
    public static byte[] contentBytes(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint"); Writer w = new Writer(); w.string("rts.blueprint.content.v1");
        GridPos size = blueprint.size(); w.ints(size.x(), size.y(), size.z());
        BlueprintAnchor a = blueprint.anchor(); w.ints(a.pivot().local().x(), a.pivot().local().y(), a.pivot().local().z());
        w.bool(a.controllerCell().isPresent()); if (a.controllerCell().isPresent()) { GridPos c = a.controllerCell().get(); w.ints(c.x(), c.y(), c.z()); }
        List<Map.Entry<GridPos, BlueprintCell>> entries = new ArrayList<>(blueprint.cells().entrySet());
        entries.sort(Comparator.<Map.Entry<GridPos, BlueprintCell>>comparingInt(e -> e.getValue().local().x())
                .thenComparingInt(e -> e.getValue().local().y()).thenComparingInt(e -> e.getValue().local().z())
                .thenComparingInt(e -> e.getKey().x()).thenComparingInt(e -> e.getKey().y()).thenComparingInt(e -> e.getKey().z()));
        w.integer(entries.size());
        for (Map.Entry<GridPos, BlueprintCell> e : entries) {
            BlueprintCell c = e.getValue(); GridPos l = c.local(); w.ints(l.x(), l.y(), l.z());
            w.string(c.blockId()); w.integer(c.meta()); w.map(c.props()); w.map(c.config()); w.map(c.beFields());
            List<StructureRole> roles = BlueprintRoles.normalize(c.roles()); w.integer(roles.size());
            for (StructureRole r : roles) w.string(r.name());
        }
        return w.toByteArray();
    }
    public static String contentHash(Blueprint blueprint) { return sha256(contentBytes(blueprint)); }
    public static String contentId(Blueprint blueprint) { return "bp_" + contentHash(blueprint).substring(0, 16); }
    private static final class Writer {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void bytes(byte[] v) { out.write(v, 0, v.length); }
        void integer(int v) { out.write((v >>> 24) & 255); out.write((v >>> 16) & 255); out.write((v >>> 8) & 255); out.write(v & 255); }
        void ints(int a, int b, int c) { integer(a); integer(b); integer(c); }
        void bool(boolean v) { out.write(v ? 1 : 0); }
        void string(String s) { byte[] b = s.getBytes(StandardCharsets.UTF_8); integer(b.length); bytes(b); }
        void map(Map<String, String> map) { TreeMap<String, String> sorted = new TreeMap<>(map); integer(sorted.size()); for (Map.Entry<String, String> e : sorted.entrySet()) { string(e.getKey()); string(e.getValue()); } }
        byte[] toByteArray() { return out.toByteArray(); }
    }
}
