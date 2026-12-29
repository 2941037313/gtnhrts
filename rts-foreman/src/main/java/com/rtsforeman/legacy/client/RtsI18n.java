package com.rtsforeman.legacy.client;

import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.production.recipe.PinnedRecipeSpec;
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
 * 基于 MC 1.7.10 {@link StatCollector} 与动态客户端语言检测（{@code zh_*} &harr; 英文）的
 * 客户端/无头测试安全国际化（i18n）辅助类。
 *
 * <p>从 {@code assets/gtnhrts/lang/*.lang} 及 GTNH 官方语言文件
 * （{@code GregTech[gregtech]}、{@code Tinkers' Construct[tinker]}、{@code gtneioreplugin}）解析翻译键，
 * 并在无头 JUnit 5 测试环境下平滑回退。</p>
 */
public final class RtsI18n {
    private static volatile String languageOverrideForTest;
    private static volatile Map<String, String> headlessLangZh;
    private static volatile Map<String, String> headlessLangEn;

    private RtsI18n() {}

    /** 在无头单元测试中覆写当前活动语言代码（传入 {@code null} 可清除覆写）。 */
    public static void setLanguageOverrideForTest(String langCode) {
        languageOverrideForTest = (langCode == null || langCode.trim().isEmpty())
                ? null : langCode.trim();
    }

    public static String getLanguageOverrideForTest() {
        return languageOverrideForTest;
    }

    /**
     * 返回当前活动的 Minecraft 客户端语言代码（如 {@code "zh_CN"}、{@code "zh_TW"}、{@code "en_US"}）。
     * 实时读取 {@code LanguageManager.getCurrentLanguage()}，因此在游戏选项中切换语言后无需重启游戏
     * 即可立即切换所有 RTS UI 界面的显示语言。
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

    /** 当客户端当前语言为中文（{@code zh_*}）时返回 true。 */
    public static boolean isChinese() {
        String code = activeLanguageCode();
        return code != null && code.regionMatches(true, 0, "zh", 0, 2);
    }

    /** 客户端语言为 {@code zh_*} 时返回 {@code zh}，否则返回 {@code en}。 */
    public static String zhEn(String zh, String en) {
        return isChinese() ? (zh != null ? zh : "") : (en != null ? en : "");
    }

    /** 支持格式化的双语辅助方法：客户端语言为 {@code zh_*} 时选用 {@code zhFmt}，否则选用 {@code enFmt}。 */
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
     * 将规范机器/配方表 ID（例如 {@code gt.recipe.arcfurnace}、{@code tconstruct:smeltery}、
     * {@code vanilla:crafting_table}）解析为 GTNH 官方本地化显示名称。
     */
    public static String machineName(String machineId) {
        if (machineId == null || machineId.isEmpty()) return tr("gtnhrts.station.machine", "Machine");
        String cleanId = PinnedRecipeSpec.machineIdOf(machineId);
        if (cleanId.isEmpty()) return tr("gtnhrts.station.machine", "Machine");
        // 1. Official GTNH / GregTech / Mod lang key directly (e.g. gt.recipe.arcfurnace -> 电弧炉)
        String direct = tr(cleanId, null);
        if (direct != null && !direct.equals(cleanId)) {
            return direct;
        }
        // 2. 本模组内置的规范工作站/机器名称映射
        String key = "gtnhrts.machine." + cleanId;
        String mapped = tr(key, null);
        if (mapped != null && !mapped.equals(key)) {
            return mapped;
        }
        return cleanId;
    }

    /** 将钉选配方编码格式化为“本地化机器名称 · 电路号/特征输入摘要”。 */
    public static String pinSummary(String rawPin) {
        if (rawPin == null || rawPin.isEmpty()) return "";
        String mName = machineName(rawPin);
        String hint = PinnedRecipeSpec.summaryHintOf(rawPin);
        return hint.isEmpty() ? mName : (mName + " · " + hint);
    }

    /** 将常见 GTNH 维度名称解析为其官方本地化名称（若可用）。 */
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

    /** 为 HUD 本地化 导航引擎状态名称。 */
    public static String navigationState(NavigationEngine.State state) {
        if (state == null) return tr("gtnhrts.navigation.state.idle", "Idle");
        switch (state) {
            case CALCULATING:
                return tr("gtnhrts.navigation.state.calculating", "Calculating");
            case PATHING:
                return tr("gtnhrts.navigation.state.following", "Following");
            case ARRIVED:
                return tr("gtnhrts.navigation.state.arrived", "Arrived");
            case FAILED:
                return tr("gtnhrts.navigation.state.failed", "Failed");
            case IDLE:
            default:
                return tr("gtnhrts.navigation.state.idle", "Idle");
        }
    }
}
