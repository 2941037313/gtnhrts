package com.gtnhrts.forge.migrate;

import com.gtnhrts.rts.api.config.ConfigService;
import com.gtnhrts.rts.core.module.config.SecretStore;
import com.gtnhrts.rts.core.migrate.config.LegacyConfigMapper;
import com.gtnhrts.rts.core.migrate.config.LegacyConfigReport;
import com.gtnhrts.rts.core.migrate.config.LegacyConfigValue;
import com.gtnhrts.rts.core.migrate.config.LegacyUiStateMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Headless command facade for dry-run/apply/rollback. Wiring into the Forge command dispatcher and
 * writing reports under imports/<id>/ belongs to the boot/UI integration; this class performs no UI work.
 */
public final class LegacyConfigImportCommand {
    private final ForgeLegacyConfigReader configReader;
    private final ForgeLegacyUiStateReader uiReader;
    private final LegacyConfigMapper configMapper;
    private final LegacyUiStateMapper uiMapper;
    public LegacyConfigImportCommand(Path gameDir, ConfigService config, SecretStore secrets,
            LegacyUiStateMapper.PreferenceStore preferences, Predicate<String> foreignKeyOccupied) {
        Objects.requireNonNull(gameDir, "gameDir");
        this.configReader = new ForgeLegacyConfigReader(gameDir);
        this.uiReader = new ForgeLegacyUiStateReader(gameDir);
        this.configMapper = new LegacyConfigMapper(config, secrets);
        this.uiMapper = new LegacyUiStateMapper(preferences, foreignKeyOccupied);
    }
    public record Bundle(LegacyConfigReport config, LegacyConfigReport preferences, List<String> readWarnings) {
        public Bundle {
            Objects.requireNonNull(config, "config");
            Objects.requireNonNull(preferences, "preferences");
            readWarnings = List.copyOf(readWarnings);
        }
    }
    public Bundle dryRun(String importId, long atMs) {
        List<LegacyConfigValue> values = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        ForgeLegacyConfigReader.Result rts = configReader.readRtsConfig();
        values.addAll(rts.values());
        warnings.addAll(rts.warnings());
        values.addAll(configReader.readBuildingConfigs());
        ForgeLegacyUiStateReader.Result ui = uiReader.readDefault();
        warnings.addAll(ui.warnings());
        Map<String, String> state = new java.util.LinkedHashMap<>(ui.preferences());
        String theme = state.get("theme");
        if (theme != null) {
            values.add(new LegacyConfigValue("ui.uiThemeId", theme, "ui-state"));
        }
        LegacyConfigReport configPlan = configMapper.plan(importId, atMs, values);
        LegacyConfigReport prefPlan = uiMapper.plan(importId, atMs, state);
        return new Bundle(configPlan, prefPlan, warnings);
    }
    public Bundle apply(Bundle dryRun, boolean confirm) {
        Objects.requireNonNull(dryRun, "dryRun");
        LegacyConfigReport appliedConfig = configMapper.apply(dryRun.config(), confirm);
        LegacyConfigReport appliedPrefs = uiMapper.apply(dryRun.preferences(), confirm);
        return new Bundle(appliedConfig, appliedPrefs, dryRun.readWarnings());
    }
    public Bundle rollback(Bundle applied) {
        Objects.requireNonNull(applied, "applied");
        return new Bundle(configMapper.rollback(applied.config()), uiMapper.rollback(applied.preferences()),
                applied.readWarnings());
    }
}
