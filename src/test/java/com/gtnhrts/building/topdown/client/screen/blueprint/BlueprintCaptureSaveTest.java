package com.gtnhrts.building.topdown.client.screen.blueprint;

import net.minecraft.nbt.NBTTagCompound;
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

    @Test
    void machineCapturePreservesIdentityWithoutCopyingStoredResources() {
        NBTTagCompound source = new NBTTagCompound();
        source.setInteger("mID", 532);
        source.setShort("mFacing", (short) 4);
        source.setString("mOwnerName", "test");
        source.setLong("mStoredEnergy", 2048L);
        source.setTag("Items", new NBTTagCompound());
        NBTTagCompound result = BlueprintCaptureSaveJob.machineIdentity(source);
        assertEquals(532, result.getInteger("mID"));
        assertEquals(4, result.getShort("mFacing"));
        assertFalse(result.hasKey("mOwnerName"));
        assertFalse(result.hasKey("mStoredEnergy"));
        assertFalse(result.hasKey("Items"));
        assertTrue(source.hasKey("Items"));
    }
}
