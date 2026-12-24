package com.gtnhrts.rts.test.core.command;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import org.junit.jupiter.api.Test;

final class CommandNameHyphenCompatibilityTest {

    @Test
    void registryAcceptsHyphenatedRts2SubcommandNames() {
        CommandRegistryImpl registry = new CommandRegistryImpl(event -> { });
        ModuleId core = new ModuleId("core");
        assertTrue(registry.register("rts2.my-cmd2", core, (context, command) -> null));
        assertTrue(registry.find("rts2.my-cmd2").isPresent());
        assertTrue(registry.register("addons.machine-health.status-check", core, (context, command) -> null));
        assertTrue(registry.find("addons.machine-health.status-check").isPresent());
        assertFalse(registry.register("rts2.Bad", core, (context, command) -> null));
        assertFalse(registry.register("rts2.-bad", core, (context, command) -> null));
        assertFalse(registry.register("rts2.my-cmd2", core, (context, command) -> null));
    }
}
