package com.rtsforeman.legacy.features.mining.seedcracker;

import com.rtsforeman.legacy.client.RtsI18n;

/** LootGames 2.2.15 在点击谜题大师时随机选择玩法，地牢生成网格只决定位置。 */
public enum LootGame {
    UNKNOWN("类型待定", "Unknown"),
    UNOPENED("未开启", "Unopened"),
    MINESWEEPER("扫雷", "Minesweeper"),
    SUDOKU("数独", "Sudoku"),
    LIGHT("记忆灯", "Game of Light");

    private final String zh, en;

    LootGame(String zh, String en) { this.zh = zh; this.en = en; }

    public String label() { return RtsI18n.zhEn(zh, en); }
    public String aliases() { return zh + " " + en + (this == LIGHT ? " 游戏灯 灯光记忆 GOL" : ""); }
    public String filterKey() { return "lootgames." + name(); }

    /** 激活器在房间中心，开局后主控方块移到棋盘西北角。只认已知注册名。 */
    public static LootGame identify(String registryName) {
        return switch (registryName) {
            case "lootgames:lootgamesmasterblock", "lootgames:puzzle_master" -> UNOPENED;
            case "lootgames:gol_activator", "lootgames:gol_master" -> LIGHT;
            case "lootgames:ms_activator", "lootgames:ms_master" -> MINESWEEPER;
            case "lootgames:sdk_activator", "lootgames:sdk_master" -> SUDOKU;
            default -> UNKNOWN;
        };
    }
}
