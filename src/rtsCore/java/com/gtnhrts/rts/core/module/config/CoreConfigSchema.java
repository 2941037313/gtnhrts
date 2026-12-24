package com.gtnhrts.rts.core.module.config;

import com.gtnhrts.rts.api.config.ConfigOption;
import com.gtnhrts.rts.api.config.ConfigScope;
import com.gtnhrts.rts.api.config.ConfigSchema;
import com.gtnhrts.rts.api.config.ConfigType;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Built-in core schema: log level plus one GLOBAL enabled key per discovered module. */
public final class CoreConfigSchema implements ConfigSchema {

    public static final ModuleId CORE = new ModuleId("core");
    private final List<ConfigOption> options = new ArrayList<>();
    private final Map<ModuleId, ConfigOption> moduleOptions = new LinkedHashMap<>();

    public CoreConfigSchema() {
        options.add(new ConfigOption("rts.core.log.level", ConfigType.STRING, "INFO", null, null,
                Set.of(ConfigScope.GLOBAL), false, false, CORE, "rts.core.log.level.label"));
    }

    public boolean addModule(ModuleDescriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        ModuleId id = descriptor.id();
        if (moduleOptions.containsKey(id)) {
            return true;
        }
        try {
            ConfigOption option = new ConfigOption("rts.core.module." + id.value() + ".enabled",
                    ConfigType.BOOL, Boolean.valueOf(descriptor.defaultEnabled()), null, null,
                    Set.of(ConfigScope.GLOBAL), false, true, CORE, "rts.core.module.enabled.label");
            moduleOptions.put(id, option);
            options.add(option);
            return true;
        } catch (IllegalArgumentException invalidKey) {
            return false;
        }
    }

    @Override
    public ModuleId owner() {
        return CORE;
    }

    @Override
    public int version() {
        return 1;
    }

    @Override
    public List<ConfigOption> options() {
        return List.copyOf(options);
    }

    public static String enabledKey(ModuleId id) {
        return "rts.core.module." + Objects.requireNonNull(id, "id").value() + ".enabled";
    }
}
