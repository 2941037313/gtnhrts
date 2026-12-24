package com.gtnhrts.rts.test.store.testkit;

import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.core.store.StoreFileOps;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Real temporary-directory StoreFileOps with one-shot deterministic fault injection. */
public final class FakeStoreFileOps implements StoreFileOps {
    private final NioStoreFileOps delegate = new NioStoreFileOps();
    public final Path root;
    public boolean failWriteOnce;
    public boolean failForceOnce;
    public boolean failMoveOnce;
    public boolean failDirOnce;
    public boolean failReadOnce;
    public boolean failBackupWrite;
    public boolean failBackupForce;
    public boolean failAllWrites;

    public FakeStoreFileOps() {
        try {
            root = Files.createTempDirectory("rts-p009-");
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public Path path(String relative) {
        return root.resolve(relative);
    }

    private boolean backup(Path path) {
        String text = path.toString().replace('\\', '/');
        return text.contains("/backups/") || text.endsWith(".bak") || text.contains("/quarantine/");
    }

    @Override
    public byte[] readAllBytes(Path path) throws IOException {
        if (failReadOnce) {
            failReadOnce = false;
            throw new IOException("injected read");
        }
        return delegate.readAllBytes(path);
    }

    @Override
    public boolean exists(Path path) throws IOException {
        return delegate.exists(path);
    }

    @Override
    public long size(Path path) throws IOException {
        return delegate.size(path);
    }

    @Override
    public void createDirectories(Path path) throws IOException {
        delegate.createDirectories(path);
    }

    @Override
    public List<Path> list(Path directory) throws IOException {
        return delegate.list(directory);
    }

    @Override
    public void writeNew(Path path, byte[] bytes) throws IOException {
        if (failAllWrites || failWriteOnce || (failBackupWrite && backup(path))) {
            failWriteOnce = false;
            throw new IOException("injected write " + path.getFileName());
        }
        delegate.writeNew(path, bytes);
    }

    @Override
    public void forceFile(Path path) throws IOException {
        if (failForceOnce || (failBackupForce && backup(path))) {
            failForceOnce = false;
            throw new IOException("injected force");
        }
        delegate.forceFile(path);
    }

    @Override
    public void moveAtomic(Path source, Path target) throws IOException {
        if (failMoveOnce) {
            failMoveOnce = false;
            throw new IOException("injected atomic move");
        }
        delegate.moveAtomic(source, target);
    }

    @Override
    public void forceDir(Path directory) {
        if (failDirOnce) {
            failDirOnce = false;
            throw new RuntimeException("injected dir fsync");
        }
        delegate.forceDir(directory);
    }

    @Override
    public void delete(Path path) throws IOException {
        delegate.delete(path);
    }

    @Override
    public void deleteDir(Path directory) throws IOException {
        delegate.deleteDir(directory);
    }

    @Override
    public boolean isSymbolicLink(Path path) throws IOException {
        return delegate.isSymbolicLink(path);
    }
}
