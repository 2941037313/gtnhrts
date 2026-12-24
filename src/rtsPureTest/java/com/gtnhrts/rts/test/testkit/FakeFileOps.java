package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.core.log.LogFileOps;
import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** In-memory file table implementing both storage and log ports; never touches real disk. */
public final class FakeFileOps implements StoreFileOps, LogFileOps {
    private final FaultInjector injector;
    private final Map<Path, byte[]> files = new LinkedHashMap<>();
    private final Set<Path> directories = new LinkedHashSet<>();

    public FakeFileOps() { this(new FaultInjector()); }
    public FakeFileOps(FaultInjector injector) { this.injector = java.util.Objects.requireNonNull(injector, "injector"); }
    public FaultInjector injector() { return injector; }
    public Map<String, Long> calls() { return injector.calls(); }
    public Map<String, Long> callCounts() {
        Map<String, Long> result = new LinkedHashMap<>();
        for (String op : List.of("store.writeNew", "store.forceFile", "store.moveAtomic", "store.delete", "store.deleteDir",
                "log.append", "log.move", "log.delete")) {
            long count = injector.calls(op);
            if (count > 0) result.put(op, count);
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static Path norm(Path path) { return path.toAbsolutePath().normalize(); }

    private void inject(String op) throws IOException {
        if (injector.shouldFail(op)) {
            throw injector.failureFor(op);
        }
    }

    private void parents(Path file) {
        Path parent = file.getParent();
        while (parent != null) {
            directories.add(parent);
            parent = parent.getParent();
        }
    }

    @Override public synchronized void writeNew(Path path, byte[] bytes) throws IOException {
        Path p = norm(path);
        inject("store.writeNew");
        if (files.containsKey(p) || directories.contains(p)) throw new IOException("exists: " + p);
        parents(p);
        files.put(p, bytes.clone());
    }

    @Override public synchronized void append(Path path, byte[] bytes) throws IOException {
        Path p = norm(path);
        inject("log.append");
        parents(p);
        byte[] old = files.getOrDefault(p, new byte[0]);
        byte[] merged = new byte[old.length + bytes.length];
        System.arraycopy(old, 0, merged, 0, old.length);
        System.arraycopy(bytes, 0, merged, old.length, bytes.length);
        files.put(p, merged);
    }

    @Override public synchronized void forceFile(Path path) throws IOException {
        Path p = norm(path);
        inject("store.forceFile");
        if (!files.containsKey(p)) throw new IOException("missing file: " + p);
    }

    @Override public synchronized void forceDir(Path path) throws IOException {
        Path p = norm(path);
        inject("store.forceDir");
        if (!directories.contains(p)) throw new IOException("missing dir: " + p);
    }

    @Override public synchronized void moveAtomic(Path source, Path target) throws IOException {
        Path s = norm(source);
        Path t = norm(target);
        inject("store.moveAtomic");
        if (!files.containsKey(s)) throw new IOException("missing source: " + s);
        parents(t);
        files.put(t, files.remove(s));
    }

    @Override public synchronized void move(Path source, Path target) throws IOException {
        Path s = norm(source);
        Path t = norm(target);
        inject("log.move");
        if (!files.containsKey(s)) throw new IOException("missing source: " + s);
        if (files.containsKey(t)) throw new IOException("target exists: " + t);
        parents(t);
        files.put(t, files.remove(s));
    }

    @Override public synchronized void delete(Path path) throws IOException {
        Path p = norm(path);
        if (injector.remaining("log.delete") > 0) inject("log.delete"); else inject("store.delete");
        if (files.remove(p) == null && !directories.remove(p)) throw new IOException("missing: " + p);
    }

    @Override public synchronized void deleteDir(Path directory) throws IOException {
        Path d = norm(directory);
        inject("store.deleteDir");
        files.keySet().removeIf(p -> p.startsWith(d));
        directories.removeIf(p -> p.startsWith(d));
    }

    @Override public synchronized byte[] readAllBytes(Path path) throws IOException {
        byte[] value = files.get(norm(path));
        if (value == null) throw new IOException("missing: " + path);
        return value.clone();
    }

    @Override public synchronized boolean exists(Path path) {
        Path p = norm(path);
        return files.containsKey(p) || directories.contains(p);
    }

    @Override public synchronized long size(Path path) throws IOException {
        byte[] value = files.get(norm(path));
        if (value == null) throw new IOException("missing: " + path);
        return value.length;
    }

    @Override public synchronized void createDirectories(Path directory) throws IOException {
        inject("store.createDirectories");
        Path d = norm(directory);
        parents(d);
        directories.add(d);
    }

    @Override public synchronized List<Path> list(Path directory) {
        Path d = norm(directory);
        List<Path> result = new ArrayList<>();
        for (Path p : files.keySet()) if (d.equals(p.getParent())) result.add(p);
        for (Path p : directories) if (!p.equals(d) && d.equals(p.getParent())) result.add(p);
        result.sort((a, b) -> a.toString().compareTo(b.toString()));
        return List.copyOf(result);
    }

    @Override public boolean isSymbolicLink(Path path) { return false; }

    public static final class Snapshot {
        private final Map<Path, byte[]> files;
        private final Set<Path> directories;
        private Snapshot(Map<Path, byte[]> files, Set<Path> directories) {
            this.files = files;
            this.directories = directories;
        }
    }

    public synchronized Snapshot snapshot() {
        Map<Path, byte[]> copy = new LinkedHashMap<>();
        for (Map.Entry<Path, byte[]> e : files.entrySet()) copy.put(e.getKey(), e.getValue().clone());
        return new Snapshot(copy, new LinkedHashSet<>(directories));
    }

    public synchronized void restore(Snapshot snapshot) {
        files.clear();
        directories.clear();
        for (Map.Entry<Path, byte[]> e : snapshot.files.entrySet()) files.put(e.getKey(), e.getValue().clone());
        directories.addAll(snapshot.directories);
    }

    public synchronized void seed(Path path, byte[] bytes) {
        Path p = norm(path);
        parents(p);
        files.put(p, bytes.clone());
    }
    public synchronized void clear() { files.clear(); directories.clear(); }
}
