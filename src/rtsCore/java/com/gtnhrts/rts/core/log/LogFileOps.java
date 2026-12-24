package com.gtnhrts.rts.core.log;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public interface LogFileOps {
    void append(Path path, byte[] bytes) throws IOException;
    long size(Path path) throws IOException;
    boolean exists(Path path) throws IOException;
    byte[] readAllBytes(Path path) throws IOException;
    void createDirectories(Path directory) throws IOException;
    void move(Path source, Path target) throws IOException;
    void delete(Path path) throws IOException;
    List<Path> list(Path directory) throws IOException;
}
