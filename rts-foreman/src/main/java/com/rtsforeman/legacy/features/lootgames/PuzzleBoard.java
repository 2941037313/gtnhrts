package com.rtsforeman.legacy.features.lootgames;

import com.rtsforeman.legacy.features.mining.seedcracker.LootGame;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;

/** LootGames 是可选模组。读取客户端已同步的题面与展示阶段的灯序。 */
final class PuzzleBoard {
    private static final String TILES = "ru.timeconqueror.lootgames.common.block.tile.";
    private static final ClassValue<Map<String, Method>> METHODS = new ClassValue<>() {
        @Override protected Map<String, Method> computeValue(Class<?> type) { return new HashMap<>(); }
    };

    final TileEntity tile;
    final LootGame kind;
    final Object game;

    private PuzzleBoard(TileEntity tile, LootGame kind) throws ReflectiveOperationException {
        this.tile = tile;
        this.kind = kind;
        game = call(tile, "getGame");
    }

    private static Object call(Object target, String name, int... args) throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        Map<String, Method> methods = METHODS.get(type);
        Method method = methods.get(name);
        if (method == null) {
            method = args.length == 0 ? type.getMethod(name) : type.getMethod(name, int.class, int.class);
            methods.put(name, method);
        }
        return args.length == 0 ? method.invoke(target) : method.invoke(target, args[0], args[1]);
    }

    static String blockId(World world, BlockPos3 p) {
        if (!world.blockExists(p.x, p.y, p.z)) return "";
        return String.valueOf(Block.blockRegistry.getNameForObject(world.getBlock(p.x, p.y, p.z))).toLowerCase(Locale.ROOT);
    }

    /** 选中附近最近的棋盘。开始后固定到这个主控，不因走动而串盘。 */
    static PuzzleBoard nearest(World world, double x, double y, double z) throws ReflectiveOperationException {
        TileEntity nearest = null;
        LootGame selected = null;
        double limit = 24 * 24;
        for (Object obj : world.loadedTileEntityList) {
            if (!(obj instanceof TileEntity te) || te.isInvalid()) continue;
            LootGame kind = switch (te.getClass().getName()) {
                case TILES + "MSMasterTile" -> LootGame.MINESWEEPER;
                case TILES + "SudokuTile" -> LootGame.SUDOKU;
                case TILES + "GOLMasterTile" -> LootGame.LIGHT;
                default -> null;
            };
            if (kind != null) {
                double distance = distanceSq(te, x, y, z);
                if (distance > limit) continue;
                nearest = te;
                selected = kind;
                limit = distance;
            }
        }
        if (nearest == null) return null;
        var board = new PuzzleBoard(nearest, selected);
        return board.game != null && board.present(world) ? board : null;
    }

    private static double distanceSq(TileEntity tile, double x, double y, double z) {
        return new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord).distSq(x, y, z);
    }

    boolean nearby(double x, double y, double z) {
        // 大扫雷盘最远的角离西北主控可超过 24 格，绑定后按整个盘面判断是否离开。
        return distanceSq(tile, x, y, z) <= 32 * 32;
    }

    boolean present(World world) {
        return !tile.isInvalid() && world.blockExists(tile.xCoord, tile.yCoord, tile.zCoord)
                && world.getTileEntity(tile.xCoord, tile.yCoord, tile.zCoord) == tile;
    }

    int size() throws ReflectiveOperationException { return (int) call(game, "getCurrentBoardSize"); }

    BlockPos3 origin() throws ReflectiveOperationException {
        Object pos = call(game, "getBoardOrigin");
        return new BlockPos3((int) call(pos, "getX"), (int) call(pos, "getY"), (int) call(pos, "getZ"));
    }

    Object stage() throws ReflectiveOperationException { return call(game, "getStage"); }
    String stageId(Object stage) throws ReflectiveOperationException { return (String) call(stage, "getID"); }

    // 2.2.15 的展示阶段会同步完整列表，进入作答阶段后该列表不再下发。
    static int[] shownSequence(Object stage) throws ReflectiveOperationException {
        var field = stage.getClass().getDeclaredField("sequence");
        field.setAccessible(true);
        if (!(field.get(stage) instanceof List<?> symbols) || symbols.isEmpty()) return new int[0];
        int[] cells = new int[symbols.size()];
        for (int i = 0; i < cells.length; i++) {
            Object pos = call(symbols.get(i), "getPos");
            cells[i] = LightSequence.cell((int) call(pos, "getX"), (int) call(pos, "getY"));
        }
        return cells;
    }

    record Numbers(int[] clues, int[] current) {}

    Numbers sudoku() throws ReflectiveOperationException {
        Object b = call(game, "getBoard");
        if (!(boolean) call(b, "isGenerated")) return null;
        int[] clues = new int[81], current = new int[81];
        for (int i = 0; i < 81; i++) {
            clues[i] = (int) call(b, "getPuzzleValue", i % 9, i / 9);
            current[i] = (int) call(b, "getPlayerValue", i % 9, i / 9);
        }
        return new Numbers(clues, current);
    }

    record Mines(int[] cells, int[] marks, int bombs) {}

    Mines mines(int size) throws ReflectiveOperationException {
        if (!game.getClass().getField("cIsGenerated").getBoolean(game)) return null;
        Object b = call(game, "getBoard");
        int[] cells = new int[size * size];
        int[] marks = new int[cells.length];
        for (int i = 0; i < cells.length; i++) {
            int x = i % size, z = i / size;
            if ((boolean) call(b, "isHidden", x, z)) {
                cells[i] = MineSolver.HIDDEN;
                marks[i] = ((Enum<?>) call(b, "getMark", x, z)).ordinal();
            } else {
                int value = ((Number) call(call(b, "getType", x, z), "getId")).intValue();
                // 踩雷后服务端同步的 BOMB 也是 -1，必须与尚未翻开的格子分开。
                cells[i] = value < 0 ? -2 : value;
            }
        }
        return new Mines(cells, marks, (int) call(b, "getBombCount"));
    }
}
