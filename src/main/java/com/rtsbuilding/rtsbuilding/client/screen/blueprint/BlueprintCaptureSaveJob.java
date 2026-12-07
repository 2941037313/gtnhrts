package com.rtsbuilding.rtsbuilding.client.screen.blueprint;

import com.rtsbuilding.rtsbuilding.common.blueprint.io.BlueprintWriters;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.BlueprintFormat;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprint;
import com.rtsbuilding.rtsbuilding.common.blueprint.model.RtsBlueprintBlock;
import com.rtsbuilding.rtsbuilding.network.blueprint.S2CBlueprintStatusPayload;
import com.rtsbuilding.rtsbuilding.platform.block.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import com.rtsbuilding.rtsbuilding.platform.math.BlockPos;
import com.rtsbuilding.rtsbuilding.platform.math.Vec3i;
import net.minecraft.world.World;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 分帧执行的蓝图捕获扫描器与异步文件写入任务。
 *
 * <p>旧实现直接放在 {@link BlueprintPanel} 内部，导致 UI 状态机不得不承载扫描配额、
 * 游标状态以及异步写入句柄。本类将该耗时保存流程独立封装，同时保持一致的外部表现：
 * 按小块分批扫描、节流刷新状态文本、按玩家直觉跳过最底层 Y 平面，并在渲染线程之外写入最终的原版 NBT 文件。</p>
 */
final class BlueprintCaptureSaveJob {
    private static final int CAPTURE_SCAN_BUDGET_PER_STEP = 64;
    private static final long CAPTURE_SCAN_TIME_BUDGET_NANOS = 500_000L;
    private static final long CAPTURE_SCAN_MIN_INTERVAL_MS = 15L;
    private static final long CAPTURE_STATUS_INTERVAL_MS = 250L;

    private final World level;
    private final int minX;
    private final int minY;
    private final int captureMinY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;
    private final Vec3i size;
    private final String name;
    private final String fileName;
    private final Path dest;
    private final long volume;
    private final Set<BlockPos> excludedBlocks;
    private final List<RtsBlueprintBlock> blocks = new ArrayList<>();
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final StatusSink statusSink;
    private int x;
    private int y;
    private int z;
    private long scanned;
    private long lastStatusMillis;
    private long lastScanMillis;
    private boolean scanComplete;
    private CompletableFuture<Result> writeFuture;

    /**
     * 根据选定的两个捕获角点创建保存任务。
     *
     * <p>构造器会一次性归一化所选长方体区域，使运行中的 {@link BlueprintPanel}
     * 可以持续驱动该对象，无需每帧重复进行坐标换算。</p>
     */
    BlueprintCaptureSaveJob(World level, BlockPos first, BlockPos second, Set<BlockPos> excludedBlocks,
            String name, String fileName, Path dest, StatusSink statusSink) {
        this.level = Objects.requireNonNull(level, "level");
        this.minX = Math.min(first.getX(), second.getX());
        this.minY = Math.min(first.getY(), second.getY());
        this.captureMinY = this.minY + 1;
        this.minZ = Math.min(first.getZ(), second.getZ());
        this.maxX = Math.max(first.getX(), second.getX());
        this.maxY = Math.max(first.getY(), second.getY());
        this.maxZ = Math.max(first.getZ(), second.getZ());
        this.size = new Vec3i(this.maxX - this.minX + 1, Math.max(0, this.maxY - this.minY), this.maxZ - this.minZ + 1);
        this.name = Objects.requireNonNull(name, "name");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.dest = requireOwnedDestination(Objects.requireNonNull(dest, "dest"));
        this.volume = (long) this.size.getX() * this.size.getY() * this.size.getZ();
        this.excludedBlocks = Collections.unmodifiableSet(new HashSet<BlockPos>(excludedBlocks));
        this.statusSink = Objects.requireNonNull(statusSink, "statusSink");
        this.x = this.minX;
        this.y = this.captureMinY;
        this.z = this.minZ;
        this.scanComplete = this.captureMinY > this.maxY;
    }

    /**
     * 按单帧/单客户端 tick 的预算推进一次保存任务。
     *
     * @return 任务仍在进行时返回 {@code null}；扫描或写入成功/失败后返回 {@link Result}。
     */
    Result tick() {
        if (this.writeFuture != null) {
            if (!this.writeFuture.isDone()) {
                updateStatus("screen.rtsbuilding.blueprints.status.save_writing", "");
                return null;
            }
            try {
                return this.writeFuture.join();
            } catch (RuntimeException ex) {
                return Result.failure("screen.rtsbuilding.blueprints.status.save_failed", failureDetail(ex));
            }
        }

        long now = Minecraft.getSystemTime();
        if (!this.scanComplete && now - this.lastScanMillis < CAPTURE_SCAN_MIN_INTERVAL_MS) {
            updateStatus("screen.rtsbuilding.blueprints.status.save_scanning", progressLine());
            return null;
        }
        this.lastScanMillis = now;

        int processed = 0;
        long stepStarted = System.nanoTime();
        while (!this.scanComplete
                && processed < CAPTURE_SCAN_BUDGET_PER_STEP
                && System.nanoTime() - stepStarted < CAPTURE_SCAN_TIME_BUDGET_NANOS) {
            Result failure = scanCurrentBlock();
            if (failure != null) {
                return failure;
            }
            advance();
            processed++;
            this.scanned++;
        }

        if (!this.scanComplete) {
            updateStatus("screen.rtsbuilding.blueprints.status.save_scanning", progressLine());
            return null;
        }
        if (this.blocks.isEmpty()) {
            return Result.failure("screen.rtsbuilding.blueprints.status.capture_empty", "");
        }

        RtsBlueprint blueprint = RtsBlueprint.create(
                this.name,
                this.fileName,
                BlueprintFormat.VANILLA_NBT,
                this.size,
                Collections.unmodifiableList(new ArrayList<RtsBlueprintBlock>(this.blocks)));
        updateStatus("screen.rtsbuilding.blueprints.status.save_writing", "");
        this.writeFuture = CompletableFuture.supplyAsync(() -> writeBlueprint(blueprint));
        return null;
    }

    /**
     * 返回当前用于捕获覆盖层显示的本地化状态文本。
     */
    String statusLine() {
        return this.writeFuture == null
                ? BlueprintPanelUi.text("screen.rtsbuilding.blueprints.status.save_scanning", progressLine())
                : BlueprintPanelUi.text("screen.rtsbuilding.blueprints.status.save_writing");
    }

    /**
     * 返回供状态文本使用的原始“已扫描数/总体积”计数字符串。
     */
    String progressLine() {
        return this.scanned + "/" + this.volume;
    }

    /**
     * 读取当前世界方块；若其位于已加载区块内且为受支持的非空气方块，
     * 则将其追加到待生成的蓝图中。
     */
    private Result scanCurrentBlock() {
        this.cursor.setPos(this.x, this.y, this.z);
        if (this.excludedBlocks.contains(this.cursor) || !com.rtsbuilding.rtsbuilding.platform.world.WorldCompat.isBlockLoaded(this.level, this.cursor)) {
            return null;
        }

        BlockState state = BlockState.fromWorld(this.level, this.cursor);
        if (state.getBlock() == Blocks.air || state.getBlock() == Blocks.air) {
            return null;
        }

        this.blocks.add(new RtsBlueprintBlock(
                new BlockPos(this.x - this.minX, this.y - this.captureMinY, this.z - this.minZ),
                state,
                captureBlockEntityTag(this.cursor),
                "",
                resolveMaterialItemId(state, this.cursor)));
        int maxCaptureBlocks = BlueprintWriters.maxCaptureBlocks();
        if (this.blocks.size() > maxCaptureBlocks) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    "Blueprint capture contains more than " + maxCaptureBlocks + " blocks");
        }
        return null;
    }

    private NBTTagCompound captureBlockEntityTag(BlockPos pos) {
        TileEntity blockEntity = com.rtsbuilding.rtsbuilding.platform.world.WorldCompat.getTileEntity(this.level, pos);
        if (blockEntity == null) {
            return new NBTTagCompound();
        }
        try {
            NBTTagCompound tag = new NBTTagCompound();
            blockEntity.writeToNBT(tag);
            tag.removeTag("x");
            tag.removeTag("y");
            tag.removeTag("z");
            return tag;
        } catch (RuntimeException ignored) {
            return new NBTTagCompound();
        }
    }

    private String resolveMaterialItemId(BlockState state, BlockPos pos) {
        if (state == null || pos == null) {
            return "";
        }
        try {
            Item item = state.getBlock().getItem(this.level, pos.getX(), pos.getY(), pos.getZ());
            ItemStack cloneStack = item == null ? null : new ItemStack(
                    item, 1, state.getBlock().getDamageValue(
                            this.level, pos.getX(), pos.getY(), pos.getZ()));
            if (!com.rtsbuilding.rtsbuilding.platform.storage.StackCompat.isEmpty(cloneStack)) {
                ResourceLocation id = com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries.ITEMS.getNameForObject(cloneStack.getItem());
                if (id != null && com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries.ITEMS.containsKey(id)) {
                    return id.toString();
                }
            }
        } catch (RuntimeException ignored) {
        }
        ResourceLocation fallback = com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries.ITEMS.getNameForObject(Item.getItemFromBlock(state.getBlock()));
        return fallback == null || !com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries.ITEMS.containsKey(fallback) ? "" : fallback.toString();
    }

    /**
     * 在异步工作线程中将构建完成的蓝图写入磁盘。
     */
    private Result writeBlueprint(RtsBlueprint blueprint) {
        try {
            Path parent = this.dest.getParent();
            Files.createDirectories(parent);
            Path temporary = Files.createTempFile(parent, ".blueprint-", ".tmp");
            try {
                BlueprintWriters.writeVanillaStructure(blueprint, temporary);
                try {
                    Files.move(temporary, this.dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                    Files.move(temporary, this.dest, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
            return Result.success(this.fileName, this.dest, blueprint);
        } catch (Exception ex) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed", failureDetail(ex));
        }
    }

    /**
     * 通过面板现有的状态渲染通道推送状态更新。
     */
    private void updateStatus(String key, String detail) {
        long now = Minecraft.getSystemTime();
        if (now - this.lastStatusMillis < CAPTURE_STATUS_INTERVAL_MS) {
            return;
        }
        this.lastStatusMillis = now;
        this.statusSink.set(S2CBlueprintStatusPayload.INFO, key, detail);
    }

    /**
     * 按与原实现一致的 X/Z/Y 顺序推进扫描游标。
     */
    private void advance() {
        if (++this.x > this.maxX) {
            this.x = this.minX;
            if (++this.z > this.maxZ) {
                this.z = this.minZ;
                if (++this.y > this.maxY) {
                    this.scanComplete = true;
                }
            }
        }
    }

    /**
     * 将异常转换为简短的状态文本，同时不吞掉严重的虚拟机 {@code Error}。
     */
    private static String failureDetail(Throwable throwable) {
        if (throwable == null) {
            return "Unknown error";
        }
        Throwable cause = throwable.getCause() == null ? throwable : throwable.getCause();
        String message = cause.getMessage();
        return message == null || message.trim().isEmpty() ? cause.getClass().getSimpleName() : message;
    }

    /**
     * 回调至 {@link BlueprintPanel#setStatus(byte, String, String)} 的轻量桥接接口。
     */
    @FunctionalInterface
    interface StatusSink {
        void set(byte status, String messageKey, String detail);
    }

    /**
     * 捕获任务结束挂起状态后返回的完成结果对象。
     */
    static final class Result {
        private final boolean success;
        private final String fileName;
        private final Path path;
        private final RtsBlueprint blueprint;
        private final String messageKey;
        private final String detail;

        private Result(boolean success, String fileName, Path path, RtsBlueprint blueprint,
                String messageKey, String detail) {
            this.success = success;
            this.fileName = fileName;
            this.path = path;
            this.blueprint = blueprint;
            this.messageKey = messageKey;
            this.detail = detail;
        }

        boolean success() { return success; }
        String fileName() { return fileName; }
        Path path() { return path; }
        RtsBlueprint blueprint() { return blueprint; }
        String messageKey() { return messageKey; }
        String detail() { return detail; }
        static Result success(String fileName, Path path, RtsBlueprint blueprint) {
            return new Result(true, fileName, path, blueprint, "", "");
        }

        static Result failure(String messageKey, String detail) {
            return new Result(false, "", null, null, messageKey, detail == null ? "" : detail);
        }
    }

    private static Path requireOwnedDestination(Path destination) {
        Path folder = BlueprintPanelFiles.blueprintFolder().toAbsolutePath().normalize();
        Path normalized = destination.toAbsolutePath().normalize();
        if (!normalized.startsWith(folder) || normalized.equals(folder)) {
            throw new IllegalArgumentException("Blueprint destination escapes its directory");
        }
        return normalized;
    }

}
