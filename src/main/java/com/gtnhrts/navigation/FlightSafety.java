package com.gtnhrts.navigation;

/** 选择管线间的飞行余量。与何时起飞、禁飞区和玩家手动操作相互独立。 */
public enum FlightSafety {
    SAFE, AGGRESSIVE;

    public static FlightSafety parse(String value) {
        return AGGRESSIVE.name().equalsIgnoreCase(value) ? AGGRESSIVE : SAFE;
    }
}
