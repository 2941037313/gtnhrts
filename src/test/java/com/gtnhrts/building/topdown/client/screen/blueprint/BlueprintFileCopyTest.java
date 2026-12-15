package com.gtnhrts.building.topdown.client.screen.blueprint;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintLibraryFileOperations.copyNew;
import static com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintLibraryFileOperations.writeNew;
import static org.junit.jupiter.api.Assertions.*;

class BlueprintFileCopyTest {
    @TempDir Path root;

    @Test
    void copyPreservesSourceAndRefusesBothSamePathAndExistingTarget() throws IOException {
        byte[] original = {1, 2, 3};
        Path source = Files.write(root.resolve("高炉.nbt"), original);
        Path target = root.resolve("副本/高炉.nbt");
        copyNew(source, target);
        assertArrayEquals(original, Files.readAllBytes(target));

        byte[] changed = {4, 5};
        Files.write(target, changed);
        assertThrows(FileAlreadyExistsException.class, () -> copyNew(source, root.resolve("./高炉.nbt")));
        assertThrows(FileAlreadyExistsException.class, () -> copyNew(source, target));
        assertArrayEquals(original, Files.readAllBytes(source));
        assertArrayEquals(changed, Files.readAllBytes(target));
    }

    @Test
    void fileCreatedDuringWriteSurvivesAndTemporaryFileIsRemoved() throws IOException {
        Path target = root.resolve("炉子.schem");
        byte[] other = {7, 8};
        assertThrows(FileAlreadyExistsException.class, () -> writeNew(target, temporary -> {
            Files.write(temporary, new byte[] {1});
            Files.write(target, other);
        }));
        assertArrayEquals(other, Files.readAllBytes(target));
        try (Stream<Path> files = Files.list(root)) {
            assertEquals(1L, files.count());
        }
    }

    @Test
    void failedWriteLeavesNoPartialBlueprintOrTemporaryFile() throws IOException {
        assertThrows(IOException.class, () -> writeNew(root.resolve("bad.nbt"), temporary -> {
            Files.write(temporary, new byte[] {1});
            throw new IOException("Write failed");
        }));
        try (Stream<Path> files = Files.list(root)) {
            assertEquals(0L, files.count());
        }
    }
}
