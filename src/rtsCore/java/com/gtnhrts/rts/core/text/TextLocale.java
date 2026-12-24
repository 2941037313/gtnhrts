package com.gtnhrts.rts.core.text;

/** Supported R2 language locales. */
public enum TextLocale {
    EN_US("en_US"),
    ZH_CN("zh_CN");

    private final String code;

    TextLocale(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** Maps the game locale to a supported locale; Simplified Chinese maps to zh_CN, all else to en_US. */
    public static TextLocale fromGameLocale(String gameLocale) {
        return "zh_CN".equalsIgnoreCase(gameLocale) ? ZH_CN : EN_US;
    }
}
