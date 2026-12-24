package com.gtnhrts.rts.test.core.diag;

import com.gtnhrts.rts.core.log.LogFileOps;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** In-memory log/export file fake with deterministic fault flags. */
public final class FakeLogFileOps implements LogFileOps {
    public final Map<Path, byte[]> files = new LinkedHashMap<>();
    public boolean failAppend;
    public boolean failMove;
    public boolean failDelete;
    public boolean failList;

    @Override public void append(Path path, byte[] bytes) throws IOException {
        if (failAppend) throw new IOException("injected append");
        byte[] old = files.getOrDefault(path, new byte[0]);
        byte[] merged = new byte[old.length + bytes.length];
        System.arraycopy(old, 0, merged, 0, old.length);
        System.arraycopy(bytes, 0, merged, old.length, bytes.length);
        files.put(path, merged);
    }
    @Override public long size(Path path) { return files.getOrDefault(path, new byte[0]).length; }
    @Override public boolean exists(Path path) { return files.containsKey(path); }
    @Override public byte[] readAllBytes(Path path) throws IOException {
        byte[] value = files.get(path);
        if (value == null) throw new IOException("missing");
        return value;
    }
    @Override public void createDirectories(Path directory) {}
    @Override public void move(Path source, Path target) throws IOException {
        if (failMove) throw new IOException("injected move");
        if (!files.containsKey(source) || files.containsKey(target)) throw new IOException("move refused");
        files.put(target, files.remove(source));
    }
    @Override public void delete(Path path) throws IOException {
        if (failDelete) throw new IOException("injected delete");
        files.remove(path);
    }
    @Override public List<Path> list(Path directory) throws IOException {
        if (failList) throw new IOException("injected list");
        List<Path> result = new ArrayList<>();
        for (Path p : files.keySet()) {
            if (directory.equals(p.getParent())) result.add(p);
        }
        result.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        return result;
    }
    public String text(Path path) {
        byte[] value = files.get(path);
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }
}
