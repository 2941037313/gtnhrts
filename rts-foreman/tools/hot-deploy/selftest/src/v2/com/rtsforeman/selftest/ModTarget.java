package com.rtsforeman.selftest;

/** v2: changed method body + one new static method (structural redefinition). */
public class ModTarget {
    private static final String TAG = "v2";

    public static String version() {
        return TAG + ":" + (40 + 2);
    }

    public static String added() {
        return "added-in-v2";
    }
}
