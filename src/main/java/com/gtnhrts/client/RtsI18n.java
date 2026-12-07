package com.gtnhrts.client;

import com.gtnhrts.baritone.BaritoneEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.LanguageManager;
import net.minecraft.util.StatCollector;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;

/**
 * Safe client/headless i18n helper backed by MC 1.7.10 {@link StatCollector} and dynamic
 * client language detection ({@code zh_*} &harr; English).
 *
 * <p>Resolves keys from {@code assets/gtnhrts/lang/*.lang} and official GTNH lang files
 * ({@code GregTech[gregtech]}, {@code Tinkers' Construct[tinker]}, {@code gtneioreplugin})
 * while gracefully falling back during headless JUnit 5 tests.</p>
 */
public final class RtsI18n {
    private static volatile String languageOverrideForTest;
    private static volatile Map<String, String> headlessLangZh;
    private static volatile Map<String, String> headlessLangEn;

    private RtsI18n() {}

    /** Overrides the active language code in headless unit tests ({@code null} clears override). */
    public static void setLanguageOverrideForTest(String langCode) {
        languageOverrideForTest = (langCode == null || langCode.trim().isEmpty())
                ? null : langCode.trim();
    }

    public static String getLanguageOverrideForTest() {
        return languageOverrideForTest;
    }

    /**
     * Returns the active Minecraft client language code (e.g. {@code "zh_CN"}, {@code "zh_TW"}, {@code "en_US"}).
     * Reads {@code LanguageManager.getCurrentLanguage()} live so switching language in Minecraft Options
     * immediately switches every RTS UI screen without restarting the game.
     */
    public static String activeLanguageCode() {
        String override = languageOverrideForTest;
        if (override != null) {
            return override;
        }
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null) {
                try {
                    LanguageManager lm = mc.getLanguageManager();
                    if (lm != null && lm.getCurrentLanguage() != null) {
                        String code = lm.getCurrentLanguage().getLanguageCode();
                        if (code != null && !code.trim().isEmpty()) {
                            return code.trim();
                        }
                    }
                } catch (Throwable ignored) {}
                if (mc.gameSettings != null && mc.gameSettings.language != null
                        && !mc.gameSettings.language.trim().isEmpty()) {
                    return mc.gameSettings.language.trim();
                }
                return "en_US";
            }
        } catch (Throwable ignored) {}
        return "zh_CN";
    }

    /** True when the active client language is Chinese ({@code zh_*}). */
    public static boolean isChinese() {
        String code = activeLanguageCode();
        return code != null && code.regionMatches(true, 0, "zh", 0, 2);
    }

    /** Selects {@code zh} when client language is {@code zh_*}, otherwise {@code en}. */
    public static String zhEn(String zh, String en) {
        return isChinese() ? (zh != null ? zh : "") : (en != null ? en : "");
    }

    /** Formatted bilingual helper selecting {@code zhFmt} for {@code zh_*} and {@code enFmt} otherwise. */
    public static String zhEnf(String zhFmt, String enFmt, Object... args) {
        String fmt = isChinese() ? zhFmt : enFmt;
        if (fmt == null) return "";
        if (args == null || args.length == 0) return fmt;
        try {
            return String.format(fmt, args);
        } catch (IllegalFormatException e) {
            return fmt;
        }
    }

    private static Map<String, String> loadHeadlessLangMap(boolean chinese) {
        Map<String, String> cached = chinese ? headlessLangZh : headlessLangEn;
        if (cached != null) return cached;
        String res = chinese ? "/assets/gtnhrts/lang/zh_CN.lang" : "/assets/gtnhrts/lang/en_US.lang";
        Map<String, String> map = new HashMap<>(512);
        try (InputStream in = RtsI18n.class.getResourceAsStream(res)) {
            if (in != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.charAt(0) == '#') continue;
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        map.put(line.substring(0, eq).trim(), line.substring(eq + 1));
                    }
                }
            }
        } catch (Throwable ignored) {}
        Map<String, String> unmod = Collections.unmodifiableMap(map);
        if (chinese) {
            headlessLangZh = unmod;
        } else {
            headlessLangEn = unmod;
        }
        return unmod;
    }

    public static String tr(String key, String fallback) {
        if (key == null || key.isEmpty()) return fallback != null ? fallback : "";
        String override = languageOverrideForTest;
        if (override != null) {
            Map<String, String> map = loadHeadlessLangMap(override.regionMatches(true, 0, "zh", 0, 2));
            String fromBundle = map.get(key);
            if (fromBundle != null && !fromBundle.isEmpty()) {
                return fromBundle;
            }
        }
        try {
            if (Minecraft.getMinecraft() != null) {
                Map<String, String> liveBundle = loadHeadlessLangMap(isChinese());
                String fromModBundle = liveBundle.get(key);
                if (fromModBundle != null && !fromModBundle.isEmpty()) {
                    return fromModBundle;
                }
            }
            if (StatCollector.canTranslate(key)) {
                String v = StatCollector.translateToLocal(key);
                if (v != null && !v.isEmpty() && !v.equals(key)) {
                    return v;
                }
            }
        } catch (Throwable ignored) {}
        return fallback != null ? fallback : key;
    }

    public static String trf(String key, String fallbackFmt, Object... args) {
        String fmt = tr(key, fallbackFmt);
        if (args == null || args.length == 0) return fmt;
        try {
            return String.format(fmt, args);
        } catch (IllegalFormatException e) {
            try {
                return String.format(fallbackFmt, args);
            } catch (IllegalFormatException ignored) {
                return fmt;
            }
        }
    }

    /**
     * Resolves a canonical machine/recipe-map ID (e.g. {@code gt.recipe.arcfurnace}, {@code tconstruct:smeltery},
     * {@code vanilla:crafting_table}) to its GTNH official localized display name.
     */
    public static String machineName(String machineId) {
        if (machineId == null || machineId.isEmpty()) return tr("gtnhrts.station.machine", "Machine");
        String cleanId = com.gtnhrts.recipe.PinnedRecipeSpec.machineIdOf(machineId);
        if (cleanId.isEmpty()) return tr("gtnhrts.station.machine", "Machine");
        // 1. Official GTNH / GregTech / Mod lang key directly (e.g. gt.recipe.arcfurnace -> 电弧炉)
        String direct = tr(cleanId, null);
        if (direct != null && !direct.equals(cleanId)) {
            return direct;
        }
        // 2. Our mod's canonical station/machine map
        String key = "gtnhrts.machine." + cleanId;
        String mapped = tr(key, null);
        if (mapped != null && !mapped.equals(key)) {
            return mapped;
        }
        return cleanId;
    }

    /** Formats a pinned recipe spec into localized machine name + distinguishing circuit/input hint. */
    public static String pinSummary(String rawPin) {
        if (rawPin == null || rawPin.isEmpty()) return "";
        String mName = machineName(rawPin);
        String hint = com.gtnhrts.recipe.PinnedRecipeSpec.summaryHintOf(rawPin);
        return hint.isEmpty() ? mName : (mName + " · " + hint);
    }

    /** Resolves common GTNH dimension names to their official localized names when available. */
    public static String dimensionName(String dimName) {
        if (dimName == null || dimName.isEmpty()) return tr("gtnhrts.dim.overworld", "Overworld");
        String norm = dimName.trim().toLowerCase(Locale.ROOT).replace(" ", "_").replace("-", "_");
        String key = "gtnhrts.dim." + norm;
        String mapped = tr(key, null);
        if (mapped != null && !mapped.equals(key)) {
            return mapped;
        }
        return dimName;
    }

    /** Localizes Baritone engine state names for the HUD. */
    public static String baritoneState(BaritoneEngine.State state) {
        if (state == null) return tr("gtnhrts.baritone.state.idle", "Idle");
        switch (state) {
            case CALCULATING:
                return tr("gtnhrts.baritone.state.calculating", "Calculating");
            case PATHING:
                return tr("gtnhrts.baritone.state.following", "Following");
            case ARRIVED:
                return tr("gtnhrts.baritone.state.arrived", "Arrived");
            case FAILED:
                return tr("gtnhrts.baritone.state.failed", "Failed");
            case IDLE:
            default:
                return tr("gtnhrts.baritone.state.idle", "Idle");
        }
    }
}
