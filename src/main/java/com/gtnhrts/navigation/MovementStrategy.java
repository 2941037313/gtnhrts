package com.gtnhrts.navigation;

/** 操作自动移动时才生效，玩家自己控制时不接管装备。 */
public enum MovementStrategy {
    WALK, SMART, FLIGHT;

    public boolean canTakeOff() { return this != WALK; }

    public static MovementStrategy parse(String value) {
        for (MovementStrategy mode : values()) if (mode.name().equalsIgnoreCase(value)) return mode;
        return SMART;
    }
}
