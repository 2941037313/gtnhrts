package com.gtnhrts.rts.scaffold;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.Test;

final class ScaffoldMcTest {

    @Test
    void minecraftClasspathAvailable() {
        assertEquals("gtnhrts:scaffold", new ResourceLocation("gtnhrts", "scaffold").toString());
    }
}
