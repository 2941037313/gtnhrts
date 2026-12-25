package com.gtnhrts.rts.architect.blueprint.library;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.archcore.blueprint.model.BlueprintBuilder;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;

final class LibraryFixture {
    static final class MutableClock extends Clock {
        private long millis;
        MutableClock(long millis) { this.millis = millis; }
        void advanceSeconds(long seconds) { millis += seconds * 1000L; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
    static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();
        @Override public synchronized void emit(DiagnosticEvent event) { events.add(event); }
        synchronized List<DiagnosticEvent> snapshot() { return List.copyOf(events); }
    }
    static final class InjectableOps implements StoreFileOps {
        final StoreFileOps delegate = new NioStoreFileOps();
        volatile String failMoveTargetContaining;
        @Override public byte[] readAllBytes(Path path) throws IOException { return delegate.readAllBytes(path); }
        @Override public boolean exists(Path path) throws IOException { return delegate.exists(path); }
        @Override public long size(Path path) throws IOException { return delegate.size(path); }
        @Override public void createDirectories(Path path) throws IOException { delegate.createDirectories(path); }
        @Override public List<Path> list(Path directory) throws IOException { return delegate.list(directory); }
        @Override public void writeNew(Path path, byte[] bytes) throws IOException { delegate.writeNew(path, bytes); }
        @Override public void forceFile(Path path) throws IOException { delegate.forceFile(path); }
        @Override public void moveAtomic(Path source, Path target) throws IOException {
            String pattern = failMoveTargetContaining;
            if (pattern != null && target.toString().replace('\\', '/').contains(pattern)) throw new IOException("injected move failure");
            delegate.moveAtomic(source, target);
        }
        @Override public void forceDir(Path directory) throws IOException { delegate.forceDir(directory); }
        @Override public void delete(Path path) throws IOException { delegate.delete(path); }
        @Override public void deleteDir(Path directory) throws IOException { delegate.deleteDir(directory); }
        @Override public boolean isSymbolicLink(Path path) throws IOException { return delegate.isSymbolicLink(path); }
    }
    final Path gameDir;
    final DataRoot root;
    final MutableClock clock;
    final RecordingSink sink;
    final InjectableOps ops;
    final DataStoreImpl dataStore;
    final BlueprintLibraryStore store;
    final BlueprintLibraryService service;

    private LibraryFixture(Path gameDir, MutableClock clock, RecordingSink sink, InjectableOps ops, String sessionId) {
        this.gameDir = gameDir;
        this.root = DataRoot.of(gameDir);
        this.clock = clock;
        this.sink = sink;
        this.ops = ops;
        KindRegistry kinds = new KindRegistry();
        for (KindSpec spec : Kinds.all()) kinds.register(spec);
        this.dataStore = new DataStoreImpl(root, kinds, ops, clock, sink, sessionId);
        this.store = new BlueprintLibraryStore(dataStore);
        this.service = new BlueprintLibraryService(store, clock, sink);
    }
    static LibraryFixture open(Path gameDir) {
        return open(gameDir, new MutableClock(Instant.parse("2026-01-02T03:04:05Z").toEpochMilli()),
                new RecordingSink(), new InjectableOps(), "session-1");
    }
    static LibraryFixture open(Path gameDir, MutableClock clock, RecordingSink sink, InjectableOps ops, String sessionId) {
        return new LibraryFixture(gameDir, clock, sink, ops, sessionId);
    }
    LibraryFixture reopen() {
        return open(gameDir, clock, sink, ops, "session-reopen");
    }
    LibraryFixture reopenWith(InjectableOps otherOps) {
        RecordingSink otherSink = new RecordingSink();
        return open(gameDir, clock, otherSink, otherOps, "session-fault");
    }
    static Blueprint blueprint(String variant) {
        String block = switch (variant) {
            case "b" -> "minecraft:glass";
            case "c" -> "minecraft:oak_log";
            case "d" -> "minecraft:stone";
            default -> "minecraft:stone";
        };
        Map<String, String> props = variant.equals("c") ? Map.of("axis", "y") : Map.of("facing", "north");
        return new BlueprintBuilder().name("blueprint-" + variant).sourceName("source-" + variant + ".json")
                .sourceHash("source-hash-" + variant).size(1, 1, 1).pivot(new GridPos(0, 0, 0))
                .cell(new BlueprintCell(new GridPos(0, 0, 0), block, 0, props,
                        Map.of("tier", variant.equals("b") ? "2" : "1"), Map.of(), List.of(StructureRole.ANY)))
                .build();
    }
    BlueprintLibraryService.Result<BlueprintLibraryView.AssetView> add(String variant, String name) {
        var result = service.add(blueprint(variant), name, "description-" + name, List.of("beta", "alpha"), null, null);
        if (!result.ok()) throw new AssertionError("add failed: " + result.code() + " " + result.detail());
        return result;
    }
    Path dataFile(String directoryFragment, String nameFragment) {
        try (var stream = Files.walk(root.directory())) {
            return stream.filter(Files::isRegularFile).filter(p -> !p.toString().replace('\\', '/').contains("/backup/"))
                    .filter(p -> p.toString().replace('\\', '/').contains(directoryFragment))
                    .filter(p -> p.getFileName().toString().contains(nameFragment)).findFirst().orElse(null);
        } catch (IOException failure) { throw new AssertionError(failure); }
    }
}
