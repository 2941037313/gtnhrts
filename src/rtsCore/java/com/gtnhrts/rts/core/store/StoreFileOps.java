package com.gtnhrts.rts.core.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Injected filesystem primitives for atomic durable storage (P013 fake implements this port). */
public interface StoreFileOps {

    byte[] readAllBytes(Path path) throws IOException;

    boolean exists(Path path) throws IOException;

    long size(Path path) throws IOException;

    void createDirectories(Path path) throws IOException;

    List<Path> list(Path directory) throws IOException;

    void writeNew(Path path, byte[] bytes) throws IOException;

    void forceFile(Path path) throws IOException;

    void moveAtomic(Path source, Path target) throws IOException;

    void forceDir(Path directory) throws IOException;

    void delete(Path path) throws IOException;

    void deleteDir(Path directory) throws IOException;

    boolean isSymbolicLink(Path path) throws IOException;
}
