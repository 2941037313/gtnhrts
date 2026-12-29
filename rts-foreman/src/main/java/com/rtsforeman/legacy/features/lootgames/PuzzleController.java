package com.rtsforeman.legacy.features.lootgames;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.features.mining.seedcracker.LootGame;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.ui.island.MuoniumIslandBridge;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.Arrays;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** 按键启动最近的棋盘。预览只读，不因点击、换盘或走近另一位玩家而开始操作。 */
public final class PuzzleController {
    private static final PuzzleController INSTANCE = new PuzzleController();
    public static PuzzleController get() { return INSTANCE; }
    private PuzzleController() {}

    private World world;
    private PuzzleBoard board;
    private boolean active;
    private int ticks, lastChange, nextClick;
    private final LightSequence lights = new LightSequence();
    private String lastStage, progress = "";
    private int[] clues, solution, lastCells;
    private MineSolver.Analysis analysis;
    private int lastBombs;
    private final BoardSync sync = new BoardSync();
    private final PuzzleWalk walk = new PuzzleWalk();
    private Hints hints;

    record Hints(BlockPos3 origin, int size, int[] cells) {
        static final int SAFE = -1, MINE = -2, LIGHT = -3;
    }

    public boolean running() { return active; }
    public String status() { return active ? board.kind.label() + " · " + progress : ""; }
    Hints hints(World current) { return RtsConfig.puzzleHints && world == current ? hints : null; }

    public String toggle() {
        if (active) {
            stop();
            return zhEn("已停止解谜", "Puzzle stopped");
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null || mc.thePlayer == null) return zhEn("请先进入世界", "Join a world first");
        if (TaskManager.get().terminalBusy()) return zhEn("请先结束当前任务或导航", "Finish other tasks first");
        try {
            stop();
            board = nearest(mc);
            if (board == null) return zhEn("24 格内没有棋盘", "No board within 24 blocks");
            world = mc.theWorld;
            active = true;
            lastChange = ticks;
            nextClick = ticks + 2;
            progress = zhEn("正在识别", "Reading board");
            GtnhRtsMod.LOG.info("[LootGames] start {} at {}", board.kind, board.origin());
            return zhEn("开始解谜 · ", "Solving ") + board.kind.label();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            stop();
            GtnhRtsMod.LOG.warn("[LootGames] Failed to locate board", error);
            return zhEn("读取棋盘失败", "Cannot read board");
        }
    }

    private static PuzzleBoard nearest(Minecraft mc) throws ReflectiveOperationException {
        var p = mc.thePlayer;
        return PuzzleBoard.nearest(mc.theWorld, p.posX, p.posY, p.posZ);
    }

    public void stop() {
        walk.reset();
        active = false;
        world = null;
        board = null;
        hints = null;
        lastStage = null;
        lights.clear();
        clues = solution = lastCells = null;
        analysis = null;
        sync.reset();
    }

    public void tick(Minecraft mc) {
        ticks++;
        if (mc.theWorld == null || mc.thePlayer == null || mc.thePlayer.isDead || world != null && mc.theWorld != world) {
            stop();
            return;
        }
        try {
            if (!active) {
                // 提示模式每半秒读取一次，绝不点击或启动棋盘。
                if (!RtsConfig.puzzleHints || ticks % 10 != 0 || mc.currentScreen != null) return;
                var nearby = nearest(mc);
                if (nearby == null || nearby.kind == LootGame.LIGHT) { if (board != null) stop(); return; }
                if (board == null || nearby.tile != board.tile || nearby.game != board.game) stop();
                board = nearby;
                world = mc.theWorld;
            } else {
                if (!board.present(world)) { finish(zhEn("棋盘已关闭", "Board closed")); return; }
                if (!board.nearby(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ)) {
                    finish(zhEn("已离开棋盘", "Left the board"));
                    return;
                }
                if (ticks - lastChange > 600) { finish(zhEn("长时间没有进展，已停止", "No progress, stopped")); return; }
            }
            Object stage = board.stage();
            if (stage == null) { walk.reset(); hints = null; return; }
            String id = board.stageId(stage);
            if (!id.equals(lastStage)) {
                if (active) GtnhRtsMod.LOG.info("[LootGames] {} stage {}", board.kind, id);
                walk.reset();
                lastStage = id;
                lastChange = ticks;
                sync.reset();
                hints = null;
                lights.clearUnlessReply(id);
                if (board.kind == LootGame.LIGHT && "show_sequence".equals(id))
                    lights.remember(PuzzleBoard.shownSequence(stage));
                if ("waiting_for_sequence".equals(id)) nextClick = ticks + 3;
            }
            if (active && (mc.currentScreen != null || mc.thePlayer.isSneaking()
                    || mc.thePlayer.getCurrentEquippedItem() != null || mc.thePlayer.inventory.getItemStack() != null
                    || mc.playerController == null || mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer)) {
                walk.reset();
                progress = zhEn("暂停 · 关闭界面、空手并松开潜行", "Paused · close GUI, empty hand, release sneak");
                return;
            }
            if (walk.moving()) {
                progress = zhEn("走位中", "Moving into reach");
                if (!walk.advance(mc)) finish(zhEn("无法到达可操作位置", "No reachable position"));
                // 到位后等待一帧，重新读题面，绝不按出发时的旧坐标点击。
                return;
            }
            if (board.kind == LootGame.LIGHT) { playLights(mc, id); return; }
            if (!"waiting".equals(id) || active && ticks < nextClick) return;
            int size = board.size();
            if (size < 1 || size > 19) return;
            if (board.kind == LootGame.MINESWEEPER) playMines(mc, size);
            else if (board.kind == LootGame.SUDOKU && size == 9) playSudoku(mc);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException error) {
            if (active) {
                GtnhRtsMod.LOG.warn("[LootGames] Board interaction failed in " + lastStage, error);
                finish(zhEn("读取或操作棋盘失败，已停止", "Board interaction failed"));
            } else stop();
        }
    }

    private boolean ready(long fingerprint) {
        if (!active) return true;
        var state = sync.check(fingerprint, ticks, board.kind == LootGame.MINESWEEPER ? 2 : 0);
        if (state == BoardSync.State.TIMEOUT) finish(zhEn("等待服务器同步超时", "Board sync timed out"));
        return state == BoardSync.State.READY;
    }

    private void playSudoku(Minecraft mc) throws ReflectiveOperationException {
        var grid = board.sudoku();
        if (grid == null) {
            hints = null;
            if (active && ready(-9) && click(mc, board.origin(), 40, 9, false)) sync.sent(-9, ticks);
            return;
        }
        int[] given = grid.clues(), values = grid.current();
        long state = ((long) Arrays.hashCode(given) << 32) ^ (Arrays.hashCode(values) & 0xffffffffL);
        if (!ready(state)) return;
        if (!Arrays.equals(given, clues)) {
            clues = given;
            solution = SudokuSolver.solve(clues);
        }
        if (solution == null) { hints = null; progress = zhEn("等待题面同步", "Waiting for clues"); return; }
        int[] cells = new int[81];
        int total = 0, done = 0;
        for (int i = 0; i < 81; i++) {
            if (given[i] != 0) continue;
            total++;
            if (values[i] == solution[i]) done++;
            else cells[i] = solution[i];
        }
        hints = new Hints(board.origin(), 9, cells);
        if (!active) return;
        progress = done + "/" + total;
        int best = closest(mc, hints);
        if (best >= 0 && click(mc, hints.origin(), best, 9, false)) sync.sent(state, ticks);
    }

    private void playMines(Minecraft mc, int size) throws ReflectiveOperationException {
        var grid = board.mines(size);
        if (grid == null) {
            hints = null;
            if (active && ready(-size)) {
                // 首击触发生成，选玩家脚边的格子。
                var origin = board.origin();
                int x = Math.max(0, Math.min(size - 1, (int) Math.floor(mc.thePlayer.posX) - origin.x));
                int z = Math.max(0, Math.min(size - 1, (int) Math.floor(mc.thePlayer.posZ) - origin.z));
                if (click(mc, origin, z * size + x, size, true)) sync.sent(-size, ticks);
            }
            return;
        }
        long state = ((long) Arrays.hashCode(grid.cells()) << 32) ^ (Arrays.hashCode(grid.marks()) & 0xffffffffL);
        if (!ready(state)) return;
        int revealed = 0;
        for (int v : grid.cells()) {
            if (v < MineSolver.HIDDEN || v > 8) { hints = null; return; }
            if (v >= 0) revealed++;
        }
        if (revealed == 0 || revealed >= size * size - grid.bombs()) {
            hints = null;
            progress = zhEn("等待棋盘更新", "Waiting for board");
            return;
        }
        if (lastBombs != grid.bombs() || !Arrays.equals(grid.cells(), lastCells)) {
            lastBombs = grid.bombs();
            lastCells = grid.cells();
            analysis = MineSolver.analyze(lastCells, size, lastBombs);
        }
        if (analysis == null) { hints = null; return; }
        int[] cells = new int[size * size];
        analysis.safe().stream().forEach(i -> cells[i] = Hints.SAFE);
        analysis.mines().stream().forEach(i -> cells[i] = Hints.MINE);
        hints = new Hints(board.origin(), size, cells);
        if (!active) return;
        int best = closest(mc, hints);
        if (best < 0) {
            finish(zhEn("没有确定安全格，已停止，请手动处理", "No proven safe move. Stopped."));
            return;
        }
        progress = revealed + "/" + (size * size - grid.bombs());
        if (click(mc, hints.origin(), best, size, grid.marks()[best] == 0)) sync.sent(state, ticks);
    }

    private static int closest(Minecraft mc, Hints grid) {
        int nearest = -1, reachable = -1;
        double min = Double.MAX_VALUE, visible = Double.MAX_VALUE;
        double limit = mc.playerController.getBlockReachDistance() + 1;
        for (int i = 0; i < grid.cells.length; i++) {
            if (grid.cells[i] == 0 || grid.cells[i] == Hints.MINE) continue;
            var pos = grid.origin.offset(i % grid.size, 0, i / grid.size);
            double d = pos.distSq(mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ);
            if (d < min) { nearest = i; min = d; }
            if (d < visible && d <= limit * limit
                    && InputOverrideHandler.findReachableBlockSideHit(mc, pos, ForgeDirection.UP, false) != null) {
                visible = d;
                reachable = i;
            }
        }
        return reachable >= 0 ? reachable : nearest;
    }

    private void playLights(Minecraft mc, String id) throws ReflectiveOperationException {
        switch (id) {
            case "waiting_start" -> {
                progress = zhEn("开始本轮", "Starting round");
                if (ticks >= nextClick && ready(0) && click(mc, board.origin(), 4, 3, false)) sync.sent(0, ticks);
            }
            case "show_sequence" -> {
                progress = zhEn("记灯 · ", "Watching · ") + lights.length();
                var origin = board.origin();
                var center = origin.offset(1, 0, 1);
                if (center.up().distSq(InputOverrideHandler.getPlayerFeet(mc.thePlayer)) > 4
                        && !walk.approach(mc, center, new Hints(origin, 3, new int[9]))) {
                    progress = zhEn("记灯 · 请靠近中心", "Watching · move closer to center");
                }
            }
            case "waiting_for_sequence" -> {
                if (lights.length() == 0) {
                    progress = zhEn("错过展示，等待下一轮", "Missed sequence · waiting for next round");
                    return;
                }
                int cell = lights.peek();
                if (cell < 0) { hints = null; progress = zhEn("等待下一轮", "Waiting for next round"); return; }
                int[] cells = new int[9];
                cells[cell] = Hints.LIGHT;
                hints = new Hints(board.origin(), 3, cells);
                progress = zhEn("复现 · ", "Playing · ") + lights.answered() + "/" + lights.length();
                if (ticks >= nextClick && click(mc, hints.origin(), cell, 3, false)) lights.sent();
            }
            default -> progress = zhEn("等待下一轮", "Waiting for next round");
        }
    }

    private boolean click(Minecraft mc, BlockPos3 origin, int cell, int size, boolean left) {
        if (!active || cell < 0 || cell >= size * size) return false;
        BlockPos3 pos = origin.offset(cell % size, 0, cell / size);
        if (!"lootgames:smart_subordinate".equals(PuzzleBoard.blockId(world, pos))) {
            finish(zhEn("目标格已变化，停止交互", "Board cell changed"));
            return false;
        }
        var aim = InputOverrideHandler.findReachableBlockSideHit(mc, pos, ForgeDirection.UP, false);
        if (aim == null) {
            if (!walk.approach(mc, pos, hints)) {
                finish(zhEn("找不到能点到该格的站位", "No accessible position for this cell"));
            } else progress = zhEn("走位中", "Moving into reach");
            return false;
        }
        if (left) {
            if (mc.thePlayer.capabilities.isCreativeMode) {
                finish(zhEn("创造模式下不自动左击棋盘", "Automatic left click disabled in Creative"));
                return false;
            }
            mc.playerController.clickBlock(pos.x, pos.y, pos.z, aim.hit.sideHit);
            mc.thePlayer.swingItem();
            mc.playerController.resetBlockRemoving();
        } else {
            if (!mc.playerController.onPlayerRightClick(mc.thePlayer, mc.theWorld, null, pos.x, pos.y, pos.z,
                    aim.hit.sideHit, aim.hit.hitVec)) {
                finish(zhEn("棋盘没有接受点击", "Board rejected click"));
                return false;
            }
            mc.thePlayer.swingItem();
        }
        walk.reset();
        nextClick = ticks + 3;
        lastChange = ticks;
        return true;
    }

    private void finish(String message) {
        stop();
        GtnhRtsMod.LOG.info("[LootGames] {}", message);
        TaskManager.get().setNotice(message);
        MuoniumIslandBridge.publishNotice(zhEn("自动解谜", "Puzzle assist"), message, "info");
    }
}
