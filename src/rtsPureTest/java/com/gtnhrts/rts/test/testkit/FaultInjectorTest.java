package com.gtnhrts.rts.test.testkit;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import org.junit.jupiter.api.Test;
final class FaultInjectorTest {
    @Test void budgetsArePerOperationAndConsumedExactly() throws Exception {
        FaultInjector injector = new FaultInjector();
        injector.failNext("store.writeNew", 2);
        assertTrue(injector.shouldFail("store.writeNew"));
        assertTrue(injector.shouldFail("store.writeNew"));
        assertFalse(injector.shouldFail("store.writeNew"));
        assertEquals(3, injector.calls("store.writeNew"));
        assertEquals(2, injector.triggered("store.writeNew"));
        assertEquals(0, injector.remaining("store.writeNew"));
        IOException custom = new IOException("disk full");
        injector.failNext("log.append", 1, custom);
        assertEquals(0, injector.calls("log.append"));
        assertTrue(injector.shouldFail("log.append"));
        assertEquals("disk full", injector.failureFor("log.append").getMessage());
        assertFalse(injector.shouldFail("store.writeNew"));
        assertTrue(injector.shouldFail("store.writeNew") == false);
        injector.reset();
        assertEquals(0, injector.calls("store.writeNew"));
        assertFalse(injector.shouldFail("store.writeNew"));
    }
}
