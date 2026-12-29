package com.rtsforeman.selftest;

/** v1 of a tiny stand-in for a Forge mod class loaded through a child URLClassLoader. */
public class ModTarget {
    private static final String TAG = "v1";

    public static String version() {
        return TAG;
    }
}
