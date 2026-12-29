package com.rtsforeman.legacy.features.lootgames;

/** 每轮保存一份客户端展示的完整灯序。等待输入阶段的重复同步不会重置游标。 */
final class LightSequence {
    private int[] symbols = new int[0];
    private int next;

    static int cell(int x, int z) {
        if (x < 0 || x >= 3 || z < 0 || z >= 3 || x == 1 && z == 1)
            throw new IllegalArgumentException("Invalid light symbol");
        return z * 3 + x;
    }

    void clearUnlessReply(String stage) {
        if (!"waiting_for_sequence".equals(stage)) clear();
    }

    void clear() {
        symbols = new int[0];
        next = 0;
    }

    void remember(int[] displayed) {
        symbols = displayed.clone();
        next = 0;
    }

    int peek() { return next < symbols.length ? symbols[next] : -1; }
    int length() { return symbols.length; }
    int answered() { return next; }
    void sent() { if (next < symbols.length) next++; }
}
