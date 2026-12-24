package com.gtnhrts.rts.core.module.config;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Minimal file primitives so config and secret persistence can be tested without disk. */
public interface ConfigFileOps {

    Optional<String> read(String relativePath) throws IOException;

    void writeAtomic(String relativePath, String content) throws IOException;

    void backup(String relativePath) throws IOException;

    void delete(String relativePath) throws IOException;

    List<String> list(String relativeDirectory) throws IOException;

    /** Secret writes may tighten permissions; non-POSIX filesystems ignore the request. */
    default void writeSecret(String relativePath, String value) throws IOException {
        writeAtomic(relativePath, value);
    }
}
