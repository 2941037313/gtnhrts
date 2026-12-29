package com.gtnhrts.interaction.window;

/** Opening an external window gets a fresh inventory image. A window-zero click does not. */
final class ReturnWaitPolicy {
    private ReturnWaitPolicy() {}

    static boolean waiting(int age, boolean local, boolean openingExternal, boolean sawSync) {
        if (age < 0) return false;
        if (openingExternal) return !sawSync && age < (local ? 1 : 3);
        return age < (local ? 3 : 10);
    }
}
