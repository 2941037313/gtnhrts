package com.gtnhrts.rts.api.config;

import com.gtnhrts.rts.api.module.ModuleId;
import java.util.List;

public interface ConfigSchema {

    ModuleId owner();

    int version();

    List<ConfigOption> options();
}
