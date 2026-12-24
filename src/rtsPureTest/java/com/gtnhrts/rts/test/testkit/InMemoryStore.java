package com.gtnhrts.rts.test.testkit;

import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import java.nio.file.Path;

/** Real P009 DataStoreImpl wired exclusively to FakeFileOps and deterministic time. */
public final class InMemoryStore {
    private final Path gameDir;
    private final DataRoot root;
    private final FakeFileOps files;
    private final FakeClock clock;
    private final RecordingSink sink;
    private final DataStoreImpl store;

    private InMemoryStore(Path gameDir, KindRegistry kinds, FakeClock clock, RecordingSink sink) {
        this.gameDir = gameDir;
        this.root = DataRoot.of(gameDir);
        this.files = new FakeFileOps();
        this.clock = clock;
        this.sink = sink;
        this.store = new DataStoreImpl(root, kinds, files, clock, sink, "test-session");
        this.store.recoverJournal();
    }
    public static InMemoryStore create(Path gameDir, KindRegistry kinds, FakeClock clock, RecordingSink sink) {
        return new InMemoryStore(gameDir, kinds, clock, sink);
    }
    public DataStoreImpl store() { return store; }
    public FakeFileOps files() { return files; }
    public FakeClock clock() { return clock; }
    public RecordingSink sink() { return sink; }
    public DataRoot root() { return root; }
    public Path gameDir() { return gameDir; }
}
