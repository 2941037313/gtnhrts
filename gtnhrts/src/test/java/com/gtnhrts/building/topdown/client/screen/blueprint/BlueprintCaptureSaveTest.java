package com.gtnhrts.building.topdown.client.screen.blueprint;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintCaptureSaveTest {
    @Test
    void newCaptureDoesNotOverwriteFileCreatedWhileScanning(@TempDir Path root) throws IOException {
        Path pending = Files.write(root.resolve("pending.tmp"), new byte[]{1});
        Path existing = Files.write(root.resolve("石化.nbt"), new byte[]{2});
        assertThrows(FileAlreadyExistsException.class,
                () -> BlueprintCaptureSaveJob.publishCapture(pending, existing));
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(existing));
        Path next = root.resolve("石化_2.nbt");
        BlueprintCaptureSaveJob.publishCapture(pending, next);
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(next));
    }
}
