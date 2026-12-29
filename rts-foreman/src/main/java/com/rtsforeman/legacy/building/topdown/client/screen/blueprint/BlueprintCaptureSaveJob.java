package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.common.blueprint.io.BlueprintWriters;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.BlueprintFormat;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprint;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprintBlock;
import com.rtsforeman.legacy.building.topdown.common.blueprint.sanitize.BlueprintBlockEntitySanitizer;
import com.rtsforeman.legacy.building.topdown.network.blueprint.S2CBlueprintStatusPayload;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import com.rtsforeman.legacy.building.topdown.platform.world.WorldCompat;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.actions.BlueprintReadAction;
import com.rtsforeman.legacy.production.execution.actions.IExecutionStep;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3i;
import net.minecraft.world.World;
import net.minecraftforge.common.util.Constants;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.Files;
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
 * 按小块分批扫描、节流刷新状态文本，并在渲染线程之外写入最终的原版 NBT 文件。
 * 控制器传入的下界在实际选区下方一格，玩家选择的最底层也会保存。</p>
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
    private final BlueprintReadAction survey;
    private boolean readingSettings;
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
        this.survey = new BlueprintReadAction(level);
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
        try {
            return advanceSave();
        } catch (RuntimeException ex) {
            // 模组方块读取或异步写入失败时，应结束本次保存，并保留选区供重试。
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed", failureDetail(ex));
        }
    }

    void cancelRead() {
        if (readingSettings) TaskManager.get().cancelBlueprintRead(survey);
    }

    private Result advanceSave() {
        if (this.writeFuture != null) {
            if (!this.writeFuture.isDone()) {
                updateStatus("screen.rtsbuilding.blueprints.status.save_writing", "");
                return null;
            }
            return this.writeFuture.join();
        }
        if (Minecraft.getMinecraft().theWorld != this.level) {
            cancelRead();
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    RtsI18n.zhEn("世界已切换，请重新框选", "World changed. Select the area again."));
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

        if (!survey.isEmpty()) {
            if (!readingSettings) {
                if (!TaskManager.get().startBlueprintRead(survey)) {
                    return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                            RtsI18n.zhEn("请先停止其他自动任务，再采集机器设置", "Stop other automation before reading machine settings"));
                }
                readingSettings = true;
                return null;
            }
            if (survey.result() == IExecutionStep.Status.FAILED) {
                return Result.failure("screen.rtsbuilding.blueprints.status.save_failed", survey.getFailureReason());
            }
            if (survey.result() != IExecutionStep.Status.DONE) {
                updateStatus("screen.rtsbuilding.blueprints.status.save_scanning", survey.getStatusText());
                return null;
            }
        }
        trimExternalConnections(blocks);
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
        if (readingSettings) return survey.getStatusText();
        return this.scanned + "/" + this.volume;
    }

    /**
     * 读取当前世界方块；若其位于已加载区块内且为受支持的非空气方块，
     * 则将其追加到待生成的蓝图中。
     */
    private Result scanCurrentBlock() {
        this.cursor.setPos(this.x, this.y, this.z);
        if (this.excludedBlocks.contains(this.cursor)) {
            return null;
        }
        if (!WorldCompat.isBlockLoaded(this.level, this.cursor)) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    RtsI18n.zhEn("选区未加载或超出世界范围，请检查坐标 ", "Area not loaded or outside world at ")
                            + BlueprintCaptureGeometry.shortPos(this.cursor));
        }

        BlockState state = BlockState.fromWorld(this.level, this.cursor);
        if (state.getBlock() == Blocks.air) {
            return null;
        }

        String materialItemId = resolveMaterialItemId(state, this.cursor);
        NBTTagCompound blockTag = captureBlockEntityTag(this.cursor, materialItemId);
        if ("gregtech:gt.blockmachines".equals(materialItemId) && blockTag.getInteger("mID") <= 0) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    RtsI18n.zhEn("机器编号尚未同步，请靠近后重试 ", "Machine ID unavailable. Move closer and retry at ")
                            + BlueprintCaptureGeometry.shortPos(this.cursor));
        }
        this.blocks.add(new RtsBlueprintBlock(
                new BlockPos(this.x - this.minX, this.y - this.captureMinY, this.z - this.minZ),
                state, blockTag, "", materialItemId));
        int maxCaptureBlocks = BlueprintWriters.maxCaptureBlocks();
        if (this.blocks.size() > maxCaptureBlocks) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    "Blueprint capture contains more than " + maxCaptureBlocks + " blocks");
        }
        return null;
    }

    private NBTTagCompound captureBlockEntityTag(BlockPos pos, String materialItemId) {
        TileEntity blockEntity = WorldCompat.getTileEntity(this.level, pos);
        if (blockEntity == null) {
            return new NBTTagCompound();
        }
        NBTTagCompound tag = new NBTTagCompound();
        blockEntity.writeToNBT(tag);
        if ("gregtech:gt.blockmachines".equals(materialItemId)) {
            if (tag.getInteger("mID") <= 0
                    && blockEntity instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                tag.setInteger("mID",
                        ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) blockEntity).getMetaTileID());
            }
            NBTTagCompound out = machineIdentity(tag);
            survey.collect(blockEntity, out);
            return out;
        }
        tag.removeTag("x");
        tag.removeTag("y");
        tag.removeTag("z");
        return BlueprintBlockEntitySanitizer.sanitizeForSurvivalPlacement(tag);
    }

    // GT 同一注册名对应大量机器。保留型号和朝向，不把拥有者、库存、流体和电量打入蓝图。
    static NBTTagCompound machineIdentity(NBTTagCompound tag) {
        NBTTagCompound out = new NBTTagCompound();
        if (tag.hasKey("id", Constants.NBT.TAG_STRING)) out.setString("id", tag.getString("id"));
        for (String key : new String[]{"mID", "mFacing", "mMainFacing", "mRotation", "mColor", "nbtVersion"}) {
            if (tag.hasKey(key, Constants.NBT.TAG_ANY_NUMERIC)) out.setTag(key, tag.getTag(key).copy());
        }
        return out;
    }

    // 排除选区外和手动排除的邻居，不让边界管道一直等一台不会建造的机器。
    static void trimExternalConnections(List<RtsBlueprintBlock> blocks) {
        Set<BlockPos> selected = new HashSet<>();
        for (RtsBlueprintBlock b : blocks) selected.add(b.relativePos());
        for (RtsBlueprintBlock b : blocks) {
            NBTTagCompound tag = b.blockEntityTag();
            if (!tag.getBoolean("rtsConfig") || !tag.hasKey("mConnections", 99)) continue;
            int mask = tag.getInteger("mConnections") & 63;
            for (ForgeDirection d : ForgeDirection.VALID_DIRECTIONS) {
                if ((mask & d.flag) != 0 && !selected.contains(b.relativePos().add(d.offsetX, d.offsetY, d.offsetZ))) {
                    mask &= ~d.flag;
                }
            }
            if (mask != 0) {
                tag.setInteger("mConnections", mask);
                if (tag.hasKey("mDisableInput", 99)) tag.setInteger("mDisableInput", tag.getInteger("mDisableInput") & mask);
            } else {
                tag.removeTag("mDisableInput");
                tag.removeTag("mConnections");
                tag.removeTag("rtsConfig");
            }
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
            if (!com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(cloneStack)) {
                ResourceLocation id = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(cloneStack.getItem());
                if (id != null && com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.containsKey(id)) {
                    return id.toString();
                }
            }
        } catch (RuntimeException ignored) {
        }
        ResourceLocation fallback = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(Item.getItemFromBlock(state.getBlock()));
        return fallback == null || !com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.containsKey(fallback) ? "" : fallback.toString();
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
                publishCapture(temporary, this.dest);
            } finally {
                Files.deleteIfExists(temporary);
            }
            return Result.success(this.fileName, this.dest, blueprint);
        } catch (FileAlreadyExistsException collision) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed",
                    RtsI18n.zhEn("同名文件已存在，请重新保存 ", "File already exists. Retry saving ") + this.fileName);
        } catch (Exception ex) {
            return Result.failure("screen.rtsbuilding.blueprints.status.save_failed", failureDetail(ex));
        }
    }

    static void publishCapture(Path temporary, Path destination) throws IOException {
        // 扫描期间玩家可能又向目录导入了同名文件。ATOMIC_MOVE 在部分平台会无条件覆盖目标。
        Files.move(temporary, destination);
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
