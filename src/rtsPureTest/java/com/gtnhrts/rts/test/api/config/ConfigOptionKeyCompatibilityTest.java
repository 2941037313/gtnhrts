package com.gtnhrts.rts.test.api.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ConfigOptionKeyCompatibilityTest {

    @Test
    void hyphenatedModuleIdsCanFormEnabledConfigKeys() {
        ModuleId owner = new ModuleId("core");
        ConfigOption option = new ConfigOption(
                "rts.core.module.machine-health.enabled",
                ConfigType.BOOL,
                Boolean.TRUE,
                null,
                null,
                Set.of(ConfigScope.GLOBAL),
                false,
                true,
                owner,
                "rts.core.module.enabled.label");
        assertEquals("rts.core.module.machine-health.enabled", option.key());
        assertEquals(owner, option.owner());
        assertEquals(ConfigType.BOOL, option.type());
        assertTrue(option.restartRequired());
        ConfigOption plain = new ConfigOption(
                "rts.core.log.level", ConfigType.STRING, "INFO", null, null,
                Set.of(ConfigScope.GLOBAL, ConfigScope.WORLD, ConfigScope.PLAYER),
                false, false, owner, "rts.core.log.level.label");
        assertEquals("rts.core.log.level", plain.key());
    }

    @Test
    void invalidKeyShapeAndOwnerPrefixRemainRejected() {
        ModuleId owner = new ModuleId("core");
        assertThrows(IllegalArgumentException.class, () -> new ConfigOption(
                "Rts.core.module.good.enabled", ConfigType.BOOL, Boolean.TRUE, null, null,
                Set.of(ConfigScope.GLOBAL), false, false, owner, "rts.core.module.enabled.label"));
        assertThrows(IllegalArgumentException.class, () -> new ConfigOption(
                "rts.other.module.good.enabled", ConfigType.BOOL, Boolean.TRUE, null, null,
                Set.of(ConfigScope.GLOBAL), false, false, owner, "rts.core.module.enabled.label"));
        assertThrows(IllegalArgumentException.class, () -> new ConfigOption(
                "rts.core.module.-bad.enabled", ConfigType.BOOL, Boolean.TRUE, null, null,
                Set.of(ConfigScope.GLOBAL), false, false, owner, "rts.core.module.enabled.label"));
    }
}
