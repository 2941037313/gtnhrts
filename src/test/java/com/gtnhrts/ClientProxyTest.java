package com.gtnhrts;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.*;

class ClientProxyTest {
    public static final class Entry {
        static int registrations;

        public static void register() { registrations++; }
        public static boolean enabled() { return true; }
        public static boolean disabled() { return false; }
        public static void missingDependency() { throw new NoClassDefFoundError("optional"); }
        public static void broken() { throw new IllegalArgumentException("broken"); }
    }

    @Test void skipsMissingClassesAndDependencies() {
        assertFalse(ClientProxy.invokeOptional("com.gtnhrts.dev.MissingEntry", "register"));
        assertFalse(ClientProxy.invokeOptional(Entry.class.getName(), "missingDependency"));
    }

    @Test void invokesVoidHooksAndPreservesBenchmarkDecision() {
        int before = Entry.registrations;
        assertFalse(ClientProxy.invokeOptional(Entry.class.getName(), "register"));
        assertEquals(before + 1, Entry.registrations);
        assertTrue(ClientProxy.invokeOptional(Entry.class.getName(), "enabled"));
        assertFalse(ClientProxy.invokeOptional(Entry.class.getName(), "disabled"));
    }

    @Test void reportsBrokenEntrypoints() {
        assertThrows(IllegalStateException.class, () -> ClientProxy.invokeOptional(Entry.class.getName(), "typo"));
        assertThrows(IllegalArgumentException.class, () -> ClientProxy.invokeOptional(Entry.class.getName(), "broken"));
    }

    @Test void developmentHooksKeepTheirSignaturesWithoutStartingMinecraft() throws ReflectiveOperationException {
        checkHook("DevWorldDifficulty", "register", void.class);
        checkHook("UiPerfBenchmarkHarness", "initIfEnabled", boolean.class);
        checkHook("RtsDevE2EHarness", "initIfEnabled", void.class);
        checkHook("RtsCommanderBridge", "initIfEnabled", void.class);
    }

    private static void checkHook(String name, String method, Class<?> result) throws ReflectiveOperationException {
        Class<?> type = Class.forName("com.gtnhrts.dev." + name, false, ClientProxyTest.class.getClassLoader());
        Method hook = type.getMethod(method);
        assertTrue(Modifier.isStatic(hook.getModifiers()));
        assertEquals(result, hook.getReturnType());
    }
}
