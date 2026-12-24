package com.gtnhrts.rts.core.log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class NioLogFileOps implements LogFileOps {
    @Override
    public void append(Path path, byte[] bytes) throws IOException {
        Files.createDirectories(path.getParent());
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.APPEND)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }
    @Override public long size(Path path) throws IOException { return Files.size(path); }
    @Override public boolean exists(Path path) { return Files.exists(path); }
    @Override public byte[] readAllBytes(Path path) throws IOException { return Files.readAllBytes(path); }
    @Override public void createDirectories(Path directory) throws IOException { Files.createDirectories(directory); }
    @Override public void move(Path source, Path target) throws IOException {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
    }
    @Override public void delete(Path path) throws IOException { Files.deleteIfExists(path); }
    @Override public List<Path> list(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Path> result = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            stream.forEach(result::add);
        }
        Collections.sort(result);
        return result;
    }
}
