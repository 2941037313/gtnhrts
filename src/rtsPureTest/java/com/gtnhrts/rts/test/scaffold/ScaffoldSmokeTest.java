package com.gtnhrts.rts.test.scaffold;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

final class ScaffoldSmokeTest {

    @Test
    void pureClasspathHasNoMinecraft() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("net.minecraft.item.ItemStack"));
    }
}
