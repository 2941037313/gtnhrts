package com.gtnhrts.building.topdown.client.screen.blueprint;

import com.gtnhrts.building.topdown.client.screen.blueprint.BlueprintLibraryFileOperations.DeleteRequest;
import com.gtnhrts.building.topdown.network.blueprint.S2CBlueprintStatusPayload;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintDeletionTest {
    @TempDir Path root;

    private static BlueprintEntry entry(Path file) {
        String name = file.getFileName().toString();
        return BlueprintEntry.error(file, name, "Unreadable blueprint");
    }

    @Test
    void preparingDoesNotDeleteAndConfirmationOnlyDeletesTheChosenFile() throws IOException {
        Path chosen = Files.createFile(root.resolve("电力高炉方案.nbt"));
        Path other = Files.createFile(root.resolve("另一份.nbt"));
        DeleteRequest request = new DeleteRequest(entry(chosen), root);
        assertTrue(Files.exists(chosen));
        request.deleteIfUnchanged();
        assertFalse(Files.exists(chosen));
        assertTrue(Files.exists(other));
        assertThrows(IOException.class, request::deleteIfUnchanged);
    }

    @Test
    void modifiedFileSurvivesStaleConfirmation() throws IOException {
        Path file = Files.createFile(root.resolve("changed.nbt"));
        DeleteRequest request = new DeleteRequest(entry(file), root);
        Files.write(file, new byte[] {1, 2, 3});
        assertThrows(IOException.class, request::deleteIfUnchanged);
        assertEquals(3, Files.size(file));
    }

    @Test
    void removedEntryCannotBeConfirmedInAnotherSession() throws IOException {
        Path file = Files.createFile(root.resolve("old.nbt"));
        DeleteRequest request = new DeleteRequest(entry(file), root);
        byte[] status = {-1};
        BlueprintLibrarySession library = new BlueprintLibrarySession(
                (code, key, detail) -> status[0] = code, ignored -> fail("Selection should not change"));
        library.confirmDelete(request);
        assertEquals(S2CBlueprintStatusPayload.ERROR, status[0]);
        assertTrue(Files.exists(file));
    }

    @Test
    void rejectsOutsidePathsDirectoriesAndNonBlueprintFiles() throws IOException {
        Path folder = Files.createDirectory(root.resolve("library"));
        Path outside = Files.createFile(root.resolve("outside.nbt"));
        Path directory = Files.createDirectory(folder.resolve("directory.nbt"));
        Path other = Files.createFile(folder.resolve("settings.properties"));
        assertThrows(IOException.class, () -> new DeleteRequest(entry(outside), folder));
        assertThrows(IOException.class, () -> new DeleteRequest(entry(directory), folder));
        assertThrows(IOException.class, () -> new DeleteRequest(entry(other), folder));
    }
}
