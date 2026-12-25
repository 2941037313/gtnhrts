package com.gtnhrts.compat;

import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TankReadingTest {
    public static class Empty { public FluidStack getFluid() { return null; } }
    public static class Broken { public FluidStack getDrainableStack() { throw new IllegalStateException(); } }
    public static class WrongApi { public String getFluid() { return ""; } }

    @Test void distinguishesConfirmedEmptyTanksFromMissingOrFailingReaders() {
        assertTrue(UnifiedStorageBridge.readGtContents(new Empty()).known());
        assertNull(UnifiedStorageBridge.readGtContents(new Empty()).contents());
        assertFalse(UnifiedStorageBridge.readGtContents(new Broken()).known());
        assertFalse(UnifiedStorageBridge.readGtContents(new WrongApi()).known());
        assertFalse(UnifiedStorageBridge.readGtContents(null).known());
    }
}
