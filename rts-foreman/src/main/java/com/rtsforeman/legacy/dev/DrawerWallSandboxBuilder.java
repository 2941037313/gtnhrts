package com.rtsforeman.legacy.dev;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import gregtech.api.GregTechAPI;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.common.WorldgenGTOreLayer;
import gregtech.common.WorldgenGTOreSmallPieces;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 生成一个纯净、零机器的 GTNH 2.9.0 生存模式（和平难度、永不下雨）沙盒存档，场内仅布置按类别整理的
 * 储物抽屉墙（Storage Drawers），装满主世界与下界全部天然原矿及基础自然资源：
 * <ul>
 *   <li><b>北墙</b>：100% 覆盖 GTNH + BartWorks 主世界与下界全部粗矿（{@link OrePrefixes#rawOre}），
 *       从 {@link WorldgenGTOreLayer#sList} 与 {@link WorldgenGTOreSmallPieces#sList} 动态枚举，
 *       供完整选矿与副产物路线测试（零成品锭、零矿粉）；</li>
 *   <li><b>西墙（北区）</b>：主世界与下界地形方块（泥土、草方块、灰化土、菌丝、石头、圆石、沙子、红沙、沙砾、
 *       粘土、黑曜石、下界岩、灵魂沙、荧石、GT 花岗岩/大理石/玄武岩、AE2 陨石）及天然流体单元（水、岩浆、原油、天然气）；</li>
 *   <li><b>东墙</b>：主世界与下界原木、树苗、农作物、种子、浆果、花朵、蘑菇及模组植物
 *       （原版、IC2 橡胶树、神秘时代 4、匠魂史莱姆岛植物、Natura 自然、潘马斯农场）；</li>
 *   <li><b>西墙（南区）</b>：主世界与下界生物掉落物、畜牧产物及天然魔法掉落物
 *       （皮革、羊毛、骨头、线、粘液球、末影珍珠、烈焰棒、恶魂之泪、岩浆膏、凋灵骷髅头、
 *       神秘 4 蕴魔碎片/琥珀/水银/僵尸脑、Natura 小鬼皮革/烈焰线、匠魂凋灵骨/凝固血、林业野生蜂巢蜜脾）。</li>
 * </ul>
 * 每个抽屉均配置 64 组基础容量 + 5 个坦桑石存储升级（640 倍 = 最大 2,621,440 个），
 * 初始填充 31,250 组（64 堆叠物品为 2,000,000 个，16 堆叠物品为 500,000 个），全部锁定并开启数量显示；
 * 每面抽屉墙中央地面嵌有一台齐平的抽屉控制器，确保所有抽屉均处于 12 格网络覆盖半径之内。
 */
public final class DrawerWallSandboxBuilder {
    /** 每个抽屉填充 31,250 组：64 堆叠物品为 2,000,000 个，16 堆叠物品为 500,000 个（约占上限 2,621,440 的 76%）。 */
    public static final int DRAWER_FILL_STACKS = 31250;
    public static final int DRAWER_FILL_COUNT = DRAWER_FILL_STACKS * 64; // 2,000,000

    public static final class SandboxResult {
        public final boolean ready;
        public final int drawerCount;
        public final int rawOreCount;
        public final int terrainCount;
        public final int plantCount;
        public final int mobDropCount;
        public final int machineCount;
        public final int rawIronStoredCount;
        public final int rawIronMaxCapacity;
        public final BlockPos3 rawIronDrawerPos;
        public final BlockPos3 dirtDrawerPos;
        public final BlockPos3 logDrawerPos;
        public final BlockPos3 saplingDrawerPos;
        public final BlockPos3 enderPearlDrawerPos;

        SandboxResult(boolean ready, int drawerCount, int rawOreCount, int terrainCount,
                      int plantCount, int mobDropCount, int machineCount,
                      int rawIronStoredCount, int rawIronMaxCapacity,
                      BlockPos3 rawIronDrawerPos, BlockPos3 dirtDrawerPos, BlockPos3 logDrawerPos,
                      BlockPos3 saplingDrawerPos, BlockPos3 enderPearlDrawerPos) {
            this.ready = ready;
            this.drawerCount = drawerCount;
            this.rawOreCount = rawOreCount;
            this.terrainCount = terrainCount;
            this.plantCount = plantCount;
            this.mobDropCount = mobDropCount;
            this.machineCount = machineCount;
            this.rawIronStoredCount = rawIronStoredCount;
            this.rawIronMaxCapacity = rawIronMaxCapacity;
            this.rawIronDrawerPos = rawIronDrawerPos;
            this.dirtDrawerPos = dirtDrawerPos;
            this.logDrawerPos = logDrawerPos;
            this.saplingDrawerPos = saplingDrawerPos;
            this.enderPearlDrawerPos = enderPearlDrawerPos;
        }
    }

    private static final class DrawerHandles {
        final Block fullDrawers1;
        final Block controllerBlock;
        final Block trimBlock;
        final Item upgradeItem;
        final Class<?> clsTileDrawers;
        final Class<?> clsTileDrawersStd;
        final Object lockPopulated;
        final Method mSetDrawerCount;
        final Method mSetDrawerCapacity;
        final Method mSetDirection;
        final Method mAddUpgrade;
        final Method mGetDrawer;
        final Method mSetLocked;
        final Method mSetQuantified;
        final Method mSetStoredItem;
        final Method mGetStoredItemCount;
        final Method mGetMaxCapacity;

        @SuppressWarnings({"unchecked", "rawtypes"})
        DrawerHandles() throws Exception {
            Class<?> clsModBlocks = Class.forName("com.jaquadro.minecraft.storagedrawers.core.ModBlocks");
            Class<?> clsModItems = Class.forName("com.jaquadro.minecraft.storagedrawers.core.ModItems");
            this.fullDrawers1 = (Block) clsModBlocks.getField("fullDrawers1").get(null);
            this.controllerBlock = (Block) clsModBlocks.getField("controller").get(null);
            this.trimBlock = (Block) clsModBlocks.getField("trim").get(null);
            this.upgradeItem = (Item) clsModItems.getField("upgrade").get(null);

            this.clsTileDrawers = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers");
            this.clsTileDrawersStd = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawersStandard");
            Class<?> clsLockAttr = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.attribute.LockAttribute");
            this.lockPopulated = Enum.valueOf((Class<Enum>) clsLockAttr, "LOCK_POPULATED");
            this.mSetDrawerCount = clsTileDrawersStd.getMethod("setDrawerCount", int.class);
            this.mSetDrawerCapacity = clsTileDrawers.getMethod("setDrawerCapacity", int.class);
            this.mSetDirection = clsTileDrawers.getMethod("setDirection", int.class);
            this.mAddUpgrade = clsTileDrawers.getMethod("addUpgrade", ItemStack.class);
            this.mGetDrawer = clsTileDrawers.getMethod("getDrawer", int.class);
            this.mSetLocked = clsTileDrawers.getMethod("setLocked", clsLockAttr, boolean.class);
            this.mSetQuantified = clsTileDrawers.getMethod("setIsQuantified", boolean.class);

            Class<?> clsIDrawer = Class.forName("com.jaquadro.minecraft.storagedrawers.api.storage.IDrawer");
            this.mSetStoredItem = clsIDrawer.getMethod("setStoredItem", ItemStack.class, int.class);
            this.mGetStoredItemCount = clsIDrawer.getMethod("getStoredItemCount");
            this.mGetMaxCapacity = clsIDrawer.getMethod("getMaxCapacity");
        }
    }

    private static final class Tracker {
        final ItemStack rawIronRef;
        int totalDrawers;
        int rawIronStoredCount;
        int rawIronMaxCapacity;
        BlockPos3 rawIronPos;
        BlockPos3 dirtPos;
        BlockPos3 logPos;
        BlockPos3 saplingPos;
        BlockPos3 enderPearlPos;

        Tracker(ItemStack rawIronRef) {
            this.rawIronRef = rawIronRef;
        }
    }

    private DrawerWallSandboxBuilder() {}

    public static SandboxResult buildSandbox(WorldServer ws, EntityPlayerMP owner, int baseX, int baseY, int baseZ) {
        try {
            // 和平难度、永恒正午、永久晴天（约合现实时间 1.58 年）、死亡不掉落（keepInventory）
            ws.difficultySetting = EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
            ws.getGameRules().setOrCreateGameRule("mobGriefing", "false");
            ws.getGameRules().setOrCreateGameRule("keepInventory", "true");
            ws.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
            ws.getGameRules().setOrCreateGameRule("doWeatherCycle", "false");
            ws.setWorldTime(6000L);
            ws.getWorldInfo().setRaining(false);
            ws.getWorldInfo().setThundering(false);
            ws.getWorldInfo().setRainTime(1_000_000_000);
            ws.getWorldInfo().setThunderTime(1_000_000_000);
            ws.setRainStrength(0.0F);
            ws.setSpawnLocation(baseX, baseY, baseZ + 2);

            // 1. 清空宽敞平坦、毫无遮挡的 76x12x80 建造场地
            for (int dx = -36; dx <= 38; dx++) {
                for (int dz = -24; dz <= 54; dz++) {
                    boolean inCourtyard = (dx >= -18 && dx <= 18 && dz >= -14 && dz <= 24);
                    boolean onBorder = inCourtyard && (dx == -18 || dx == 18 || dz == -14 || dz == 24);
                    Block floor = onBorder ? Blocks.double_stone_slab : (inCourtyard ? Blocks.stone : Blocks.grass);
                    ws.setBlock(baseX + dx, baseY - 1, baseZ + dz, floor, 0, 3);
                    ws.setBlock(baseX + dx, baseY - 2, baseZ + dz, Blocks.stone, 0, 3);
                    for (int dy = 0; dy <= 10; dy++) {
                        ws.setBlockToAir(baseX + dx, baseY + dy, baseZ + dz);
                    }
                }
            }

            // 2. 按类别收集并去重主世界 + 下界的全部天然原始资源清单
            Set<String> globalSeen = new HashSet<>();
            List<ItemStack> rawOres = buildOverworldNetherRawOres(globalSeen);
            List<ItemStack> terrainAndFluids = buildTerrainAndFluids(globalSeen);
            List<ItemStack> plantsAndCrops = buildLogsSaplingsCropsPlants(globalSeen);
            List<ItemStack> mobAndMagicDrops = buildMobAndMagicDrops(globalSeen);

            DrawerHandles h = new DrawerHandles();
            ItemStack rawIronRef = GtMachineInspector.isGregTechLoaded()
                    ? GTOreDictUnificator.get(OrePrefixes.rawOre, Materials.Iron, 1) : null;
            Tracker tracker = new Tracker(rawIronRef);

            // 3. 建造分类 4 层高储物抽屉墙区（每区宽度 <= 25 列，确保完全处在抽屉控制器 12 格覆盖半径内！）
            // 1 号区（北侧，面朝南）：主世界与下界粗矿（前排墙最多容纳 100 种；超出部分排在过道后方副墙）
            int maxPerWall = 25 * 4; // 100 个抽屉（中心控制器恰好可覆盖左右 +-12 格！）
            if (rawOres.size() <= maxPerWall) {
                buildWallAlongX(ws, h, tracker, rawOres, baseX, baseY, baseZ - 6, 3,
                        new String[]{"主世界+下界粗矿", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
            } else {
                buildWallAlongX(ws, h, tracker, rawOres.subList(0, maxPerWall), baseX, baseY, baseZ - 6, 3,
                        new String[]{"主世界+下界粗矿 A", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
                buildWallAlongX(ws, h, tracker, rawOres.subList(maxPerWall, rawOres.size()), baseX, baseY, baseZ - 11, 3,
                        new String[]{"主世界+下界粗矿 B", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
            }

            // 2 号区（西北侧，面朝东）：地形方块、GT 天然岩石与天然流体单元
            int bay2Cols = Math.max(1, (terrainAndFluids.size() + 3) / 4);
            int bay2CenterZ = baseZ - 2 + (bay2Cols / 2);
            buildWallAlongZ(ws, h, tracker, terrainAndFluids, baseX - 15, baseY, bay2CenterZ, 5,
                    new String[]{"泥土/石头/地形", "黑花岗/玄武岩", "与自然流体单元", "水/岩浆/原油"});

            // 4 号区（西南侧，面朝东）：主世界与下界生物掉落物及魔法天然掉落物
            int bay4StartZ = (baseZ - 2) + bay2Cols + 3;
            int bay4Cols = Math.max(1, (mobAndMagicDrops.size() + 3) / 4);
            int bay4CenterZ = bay4StartZ + (bay4Cols / 2);
            buildWallAlongZ(ws, h, tracker, mobAndMagicDrops, baseX - 15, baseY, bay4CenterZ, 5,
                    new String[]{"主世界+下界", "生物掉落物与", "动物/魔导原料", "珍珠/烈焰棒/碎片"});

            // 3 号区（东侧，面朝西）：原木、树苗、农作物、种子、花朵、蘑菇与模组植物
            if (plantsAndCrops.size() <= maxPerWall) {
                int bay3Cols = Math.max(1, (plantsAndCrops.size() + 3) / 4);
                int bay3CenterZ = baseZ - 2 + (bay3Cols / 2);
                buildWallAlongZ(ws, h, tracker, plantsAndCrops, baseX + 15, baseY, bay3CenterZ, 4,
                        new String[]{"原木/树苗/作物", "种子/浆果/花草", "橡胶/史莱姆/TC", "Natura/潘马斯"});
            } else {
                List<ItemStack> partA = plantsAndCrops.subList(0, maxPerWall);
                List<ItemStack> partB = plantsAndCrops.subList(maxPerWall, plantsAndCrops.size());
                int colsA = (partA.size() + 3) / 4;
                buildWallAlongZ(ws, h, tracker, partA, baseX + 15, baseY, baseZ - 2 + (colsA / 2), 4,
                        new String[]{"原木/树苗/作物 A", "种子/花草/蘑菇", "橡胶/史莱姆/TC", "每格 200万 库存"});
                int colsB = (partB.size() + 3) / 4;
                buildWallAlongZ(ws, h, tracker, partB, baseX + 20, baseY, baseZ - 2 + (colsB / 2), 4,
                        new String[]{"原木/树苗/作物 B", "Natura/潘马斯", "全部自然植物", "每格 200万 库存"});
            }

            // 4. 在庭院地面嵌入齐平的荧石照明（零机器、零障碍物！）
            for (int gx = -12; gx <= 12; gx += 6) {
                for (int gz = -3; gz <= 21; gz += 6) {
                    if (ws.getBlock(baseX + gx, baseY - 1, baseZ + gz) == Blocks.stone) {
                        ws.setBlock(baseX + gx, baseY - 1, baseZ + gz, Blocks.glowstone);
                    }
                }
            }

            // 5. 将玩家端正置于庭院中央，面朝北侧粗矿抽屉墙
            if (owner != null) {
                owner.setGameType(WorldSettings.GameType.SURVIVAL);
                owner.setHealth(owner.getMaxHealth());
                owner.getFoodStats().addStats(20, 20.0F);
                owner.inventory.clearInventory(null, -1);
                if (owner.playerNetServerHandler != null) {
                    owner.playerNetServerHandler.setPlayerLocation(baseX + 0.5, baseY + 0.1, baseZ + 2.5, 180.0F, 4.0F);
                } else {
                    owner.setPositionAndUpdate(baseX + 0.5, baseY + 0.1, baseZ + 2.5);
                }
                owner.inventoryContainer.detectAndSendChanges();
            }

            GtnhRtsMod.LOG.info("[DrawerSandbox] Built full Overworld+Nether pure Drawer Courtyard "
                            + "(total={}, rawOres={}, terrain={}, plants={}, mobDrops={}, machines=0, rawIron={}/{}, dirt={}, log={}, sapling={}, pearl={})",
                    tracker.totalDrawers, rawOres.size(), terrainAndFluids.size(), plantsAndCrops.size(),
                    mobAndMagicDrops.size(), tracker.rawIronStoredCount, tracker.rawIronMaxCapacity,
                    tracker.dirtPos, tracker.logPos, tracker.saplingPos, tracker.enderPearlPos);

            boolean ready = tracker.totalDrawers >= 150
                    && rawOres.size() >= 45
                    && tracker.rawIronStoredCount >= 2_000_000
                    && tracker.dirtPos != null
                    && tracker.logPos != null
                    && tracker.saplingPos != null
                    && tracker.enderPearlPos != null;

            return new SandboxResult(ready, tracker.totalDrawers, rawOres.size(),
                    terrainAndFluids.size(), plantsAndCrops.size(), mobAndMagicDrops.size(), 0,
                    tracker.rawIronStoredCount, tracker.rawIronMaxCapacity,
                    tracker.rawIronPos, tracker.dirtPos, tracker.logPos, tracker.saplingPos, tracker.enderPearlPos);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[DrawerSandbox] Failed to build sandbox world", t);
            return new SandboxResult(false, 0, 0, 0, 0, 0, 0, 0, 0, null, null, null, null, null);
        }
    }

    /** 放置一面以 {@code centerX} 为中心沿 X 轴延展的 4 层抽屉墙，正面朝向 {@code facingSide}（2=北, 3=南）。 */
    private static void buildWallAlongX(WorldServer ws, DrawerHandles h, Tracker tracker,
                                        List<ItemStack> items, int centerX, int baseY, int wallZ,
                                        int facingSide, String[] signLines) throws Exception {
        if (items.isEmpty()) return;
        int rows = 4;
        int cols = Math.max(1, (items.size() + rows - 1) / rows);
        int startX = centerX - (cols / 2);
        int frontDz = (facingSide == 3) ? 1 : -1;

        for (int dy = 0; dy < rows; dy++) {
            if (h.trimBlock != null) {
                ws.setBlock(startX - 1, baseY + dy, wallZ, h.trimBlock, 0, 3);
                ws.setBlock(startX + cols, baseY + dy, wallZ, h.trimBlock, 0, 3);
            }
        }
        int ctrlX = startX + (cols / 2);
        if (h.trimBlock != null) {
            ws.setBlock(ctrlX, baseY - 1, wallZ, h.trimBlock, 0, 3);
        }
        if (h.controllerBlock != null) {
            ws.setBlock(ctrlX, baseY - 1, wallZ + frontDz, h.controllerBlock, facingSide, 3);
        }
        placeSign(ws, startX - 1, baseY, wallZ + frontDz, facingSide == 3 ? 0 : 8, signLines);

        int idx = 0;
        for (int col = 0; col < cols; col++) {
            for (int row = 0; row < rows; row++) {
                ItemStack sample = (idx < items.size()) ? items.get(idx++) : null;
                placeUpgradedDrawer(ws, h, tracker, startX + col, baseY + row, wallZ, facingSide, sample);
            }
        }
    }

    /** 放置一面以 {@code centerZ} 为中心沿 Z 轴延展的 4 层抽屉墙，正面朝向 {@code facingSide}（4=西, 5=东）。 */
    private static void buildWallAlongZ(WorldServer ws, DrawerHandles h, Tracker tracker,
                                        List<ItemStack> items, int wallX, int baseY, int centerZ,
                                        int facingSide, String[] signLines) throws Exception {
        if (items.isEmpty()) return;
        int rows = 4;
        int cols = Math.max(1, (items.size() + rows - 1) / rows);
        int startZ = centerZ - (cols / 2);
        int frontDx = (facingSide == 5) ? 1 : -1;

        for (int dy = 0; dy < rows; dy++) {
            if (h.trimBlock != null) {
                ws.setBlock(wallX, baseY + dy, startZ - 1, h.trimBlock, 0, 3);
                ws.setBlock(wallX, baseY + dy, startZ + cols, h.trimBlock, 0, 3);
            }
        }
        int ctrlZ = startZ + (cols / 2);
        if (h.trimBlock != null) {
            ws.setBlock(wallX, baseY - 1, ctrlZ, h.trimBlock, 0, 3);
        }
        if (h.controllerBlock != null) {
            ws.setBlock(wallX + frontDx, baseY - 1, ctrlZ, h.controllerBlock, facingSide, 3);
        }
        placeSign(ws, wallX + frontDx, baseY, startZ - 1, facingSide == 5 ? 12 : 4, signLines);

        int idx = 0;
        for (int col = 0; col < cols; col++) {
            for (int row = 0; row < rows; row++) {
                ItemStack sample = (idx < items.size()) ? items.get(idx++) : null;
                placeUpgradedDrawer(ws, h, tracker, wallX, baseY + row, startZ + col, facingSide, sample);
            }
        }
    }

    private static void placeSign(WorldServer ws, int x, int y, int z, int rotMeta, String[] lines) {
        if (lines == null || lines.length == 0) return;
        ws.setBlock(x, y, z, Blocks.standing_sign, rotMeta & 15, 3);
        TileEntity te = ws.getTileEntity(x, y, z);
        if (te instanceof TileEntitySign) {
            TileEntitySign sign = (TileEntitySign) te;
            for (int i = 0; i < 4 && i < lines.length; i++) {
                sign.signText[i] = lines[i] != null ? lines[i] : "";
            }
            sign.markDirty();
            ws.markBlockForUpdate(x, y, z);
        }
    }

    private static void placeUpgradedDrawer(WorldServer ws, DrawerHandles h, Tracker tracker,
                                            int x, int y, int z, int facingSide, ItemStack sample) throws Exception {
        ws.setBlock(x, y, z, h.fullDrawers1, 0, 3); // 橡木 1x1 完整单格抽屉
        TileEntity te = ws.getTileEntity(x, y, z);
        if (te == null || !h.clsTileDrawers.isInstance(te)) return;

        if (h.clsTileDrawersStd.isInstance(te)) {
            h.mSetDrawerCount.invoke(te, 1);
        }
        h.mSetDrawerCapacity.invoke(te, 64);
        h.mSetDirection.invoke(te, facingSide);
        if (h.upgradeItem != null) {
            // 5 个坦桑石存储升级（meta 8，每个 128 倍 = 总计 640 倍容量倍率）：
            // 64 组 * 640 倍 * 64 个/组 = 最大容量 2,621,440 个（16 堆叠物品为 655,360 个）！
            for (int u = 0; u < 5; u++) {
                h.mAddUpgrade.invoke(te, new ItemStack(h.upgradeItem, 1, 8));
            }
        }
        if (sample != null && sample.getItem() != null) {
            Object drawer = h.mGetDrawer.invoke(te, 0);
            if (drawer != null) {
                ItemStack proto = sample.copy();
                proto.stackSize = 1;
                int targetCount = Math.max(1, proto.getMaxStackSize()) * DRAWER_FILL_STACKS;
                h.mSetStoredItem.invoke(drawer, proto, targetCount);
                h.mSetLocked.invoke(te, h.lockPopulated, true);
                h.mSetQuantified.invoke(te, true);
                tracker.totalDrawers++;

                if (tracker.dirtPos == null && proto.getItem() == Item.getItemFromBlock(Blocks.dirt) && proto.getItemDamage() == 0) {
                    tracker.dirtPos = new BlockPos3(x, y, z);
                }
                if (tracker.logPos == null && proto.getItem() == Item.getItemFromBlock(Blocks.log) && proto.getItemDamage() == 0) {
                    tracker.logPos = new BlockPos3(x, y, z);
                }
                if (tracker.saplingPos == null && proto.getItem() == Item.getItemFromBlock(Blocks.sapling) && proto.getItemDamage() == 0) {
                    tracker.saplingPos = new BlockPos3(x, y, z);
                }
                if (tracker.enderPearlPos == null && proto.getItem() == Items.ender_pearl) {
                    tracker.enderPearlPos = new BlockPos3(x, y, z);
                }
                if (tracker.rawIronPos == null && tracker.rawIronRef != null
                        && proto.getItem() == tracker.rawIronRef.getItem()
                        && proto.getItemDamage() == tracker.rawIronRef.getItemDamage()) {
                    tracker.rawIronPos = new BlockPos3(x, y, z);
                    tracker.rawIronStoredCount = (Integer) h.mGetStoredItemCount.invoke(drawer);
                    tracker.rawIronMaxCapacity = (Integer) h.mGetMaxCapacity.invoke(drawer);
                }
            }
        }
        te.markDirty();
        ws.markBlockForUpdate(x, y, z);
    }

    /** 干净恢复单个抽屉内的物品数量（例如冒烟测试消耗原料后的复原）。 */
    public static void refillDrawer(WorldServer ws, BlockPos3 pos, int count) {
        if (ws == null || pos == null) return;
        try {
            TileEntity te = ws.getTileEntity(pos.x, pos.y, pos.z);
            if (te == null) return;
            Class<?> clsTileDrawers = Class.forName("com.jaquadro.minecraft.storagedrawers.block.tile.TileEntityDrawers");
            if (!clsTileDrawers.isInstance(te)) return;
            Object drawer = clsTileDrawers.getMethod("getDrawer", int.class).invoke(te, 0);
            if (drawer != null) {
                drawer.getClass().getMethod("setStoredItemCount", int.class).invoke(drawer, count);
                te.markDirty();
                ws.markBlockForUpdate(pos.x, pos.y, pos.z);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 动态枚举 GTNH 2.9.0 + BartWorks 中每一种在主世界或下界自然生成的粗矿（{@link OrePrefixes#rawOre}，
     * 同时涵盖大型矿脉与散落小矿）。
     */
    /** 汇总四面抽屉墙上所有经过去重的天然沙盒原始资源完整列表。 */
    public static List<ItemStack> collectAllSandboxRawItems() {
        Set<String> seen = new HashSet<>();
        List<ItemStack> all = new ArrayList<>();
        all.addAll(buildOverworldNetherRawOres(seen));
        all.addAll(buildTerrainAndFluids(seen));
        all.addAll(buildLogsSaplingsCropsPlants(seen));
        all.addAll(buildMobAndMagicDrops(seen));
        return all;
    }

    private static List<ItemStack> buildOverworldNetherRawOres(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();
        if (!GtMachineInspector.isGregTechLoaded()) return out;

        // 将最具代表性的主世界基础矿石排在最前面，使抽屉墙左前侧一眼可辨
        Materials[] priorityFirst = {
                Materials.Iron, Materials.Copper, Materials.Tin, Materials.Coal, Materials.Redstone,
                Materials.Gold, Materials.Silver, Materials.Lead, Materials.Lapis, Materials.Diamond,
                Materials.Emerald, Materials.Sulfur, Materials.Salt, Materials.RockSalt, Materials.CertusQuartz,
                Materials.NetherQuartz, Materials.Quartzite, Materials.Nickel, Materials.Zinc
        };
        for (Materials mat : priorityFirst) {
            addRawOreMaterial(out, seen, mat);
        }

        // 动态扫描主世界与下界注册的所有 GTNH + BartWorks 大型矿脉
        try {
            for (WorldgenGTOreLayer layer : WorldgenGTOreLayer.sList) {
                if (layer == null) continue;
                if (layer.canGenerateIn("Overworld") || layer.canGenerateIn("Nether")) {
                    addRawOreMaterial(out, seen, layer.mPrimary);
                    addRawOreMaterial(out, seen, layer.mSecondary);
                    addRawOreMaterial(out, seen, layer.mBetween);
                    addRawOreMaterial(out, seen, layer.mSporadic);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[DrawerSandbox] WorldgenGTOreLayer scan failed: {}", t.toString());
        }

        // 动态扫描主世界与下界注册的所有 GTNH + BartWorks 散落小矿
        try {
            for (WorldgenGTOreSmallPieces small : WorldgenGTOreSmallPieces.sList) {
                if (small == null) continue;
                if (small.canGenerateIn("Overworld") || small.canGenerateIn("Nether")) {
                    addRawOreMaterial(out, seen, small.getMaterial());
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[DrawerSandbox] WorldgenGTOreSmallPieces scan failed: {}", t.toString());
        }

        return out;
    }

    private static void addRawOreMaterial(List<ItemStack> out, Set<String> seen, IOreMaterial mat) {
        if (mat == null) return;
        try {
            ItemStack raw = mat.getPart(OrePrefixes.rawOre, 1);
            if (raw == null && mat.getGTMaterial() != null) {
                raw = GTOreDictUnificator.get(OrePrefixes.rawOre, mat.getGTMaterial(), 1);
            }
            addUnique(out, seen, raw);
        } catch (Throwable ignored) {}
    }

    /** 主世界与下界的地形方块、天然岩石以及天然原始流体单元。 */
    private static List<ItemStack> buildTerrainAndFluids(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // 主世界核心土壤与地形方块
        addUnique(out, seen, new ItemStack(Blocks.dirt, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.grass, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.dirt, 1, 2)); // 灰化土
        addUnique(out, seen, new ItemStack(Blocks.mycelium, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.cobblestone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.stone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.mossy_cobblestone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.sand, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.sand, 1, 1)); // 红沙
        addUnique(out, seen, new ItemStack(Blocks.sandstone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.gravel, 1, 0));
        addUnique(out, seen, new ItemStack(Items.flint, 1, 0));
        addUnique(out, seen, new ItemStack(Items.clay_ball, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.clay, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.hardened_clay, 1, 0));
        addUnique(out, seen, new ItemStack(Items.snowball, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.ice, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.packed_ice, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.obsidian, 1, 0));

        // 下界核心地形方块
        addUnique(out, seen, new ItemStack(Blocks.netherrack, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.soul_sand, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.glowstone, 1, 0));
        addUnique(out, seen, new ItemStack(Items.glowstone_dust, 1, 0));

        // GTNH 主世界/下界天然岩石与 AE2 陨石（Sky Stone）
        if (GtMachineInspector.isGregTechLoaded()) {
            if (GregTechAPI.sBlockGranites != null) {
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockGranites, 1, 0)); // 黑花岗岩
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockGranites, 1, 8)); // 红花岗岩
            }
            if (GregTechAPI.sBlockStones != null) {
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockStones, 1, 0)); // 大理石
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockStones, 1, 8)); // 玄武岩
            }
        }
        addRegisteredBlock(out, seen, "appliedenergistics2:tile.BlockSkyStone", 0);
        addRegisteredItem(out, seen, "appliedenergistics2:item.ItemMultiMaterial", 1); // 充能赛特斯石英

        // 装在通用流体单元中的主世界/下界天然原始流体
        if (GtMachineInspector.isGregTechLoaded()) {
            addUnique(out, seen, ItemList.Cell_Universal_Fluid.get(1));
            addUnique(out, seen, GtE2EScenario.makeFilledUniversalCell(FluidRegistry.WATER, 1000, 1));
            addUnique(out, seen, GtE2EScenario.makeFilledUniversalCell(FluidRegistry.LAVA, 1000, 1));
            String[] naturalFluids = {"oil", "oil_heavy", "oil_light", "oil_medium", "gas_natural_gas"};
            for (String fn : naturalFluids) {
                Fluid fl = FluidRegistry.getFluid(fn);
                if (fl != null) {
                    addUnique(out, seen, GtE2EScenario.makeFilledUniversalCell(fl, 1000, 1));
                }
            }
        }

        return out;
    }

    /** 主世界与下界的树木原木、树苗、农作物、种子、浆果、花朵、蘑菇及模组植物。 */
    private static List<ItemStack> buildLogsSaplingsCropsPlants(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // 1. 全部 6 种原版原木与 6 种原版树苗
        for (int m = 0; m < 4; m++) addUnique(out, seen, new ItemStack(Blocks.log, 1, m));
        for (int m = 0; m < 2; m++) addUnique(out, seen, new ItemStack(Blocks.log2, 1, m));
        for (int m = 0; m < 6; m++) addUnique(out, seen, new ItemStack(Blocks.sapling, 1, m));

        // 2. IC2 橡胶树（橡胶木、橡胶树苗、粘性树脂）
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "rubberWood");
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "rubberSapling");
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "resin");

        // 3. 原版农作物、种子、植物、蘑菇与花朵
        addUnique(out, seen, new ItemStack(Items.wheat, 1, 0));
        addUnique(out, seen, new ItemStack(Items.wheat_seeds, 1, 0));
        addUnique(out, seen, new ItemStack(Items.potato, 1, 0));
        addUnique(out, seen, new ItemStack(Items.carrot, 1, 0));
        addUnique(out, seen, new ItemStack(Items.melon, 1, 0));
        addUnique(out, seen, new ItemStack(Items.melon_seeds, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.pumpkin, 1, 0));
        addUnique(out, seen, new ItemStack(Items.pumpkin_seeds, 1, 0));
        addUnique(out, seen, new ItemStack(Items.reeds, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.cactus, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.vine, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.waterlily, 1, 0));
        addUnique(out, seen, new ItemStack(Items.apple, 1, 0));
        addUnique(out, seen, new ItemStack(Items.dye, 1, 3)); // 可可豆
        addUnique(out, seen, new ItemStack(Items.nether_wart, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.brown_mushroom, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.red_mushroom, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.yellow_flower, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 0)); // 虞美人
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 1)); // 兰花
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 2)); // 绒球葱
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 3)); // 茜草花
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 8)); // 滨菊
        addUnique(out, seen, new ItemStack(Blocks.double_plant, 1, 0)); // 向日葵
        addUnique(out, seen, new ItemStack(Blocks.double_plant, 1, 4)); // 玫瑰丛

        // 4. 神秘时代 4 主世界魔法树木与植物
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockMagicalLog", 0); // 宏伟之木
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockMagicalLog", 1); // 银树原木
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 0); // 宏伟之木树苗
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 1); // 银树树苗
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 2); // 银叶草
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 3); // 烈焰珍珠草
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 5); // 魔力蘑菇

        // 5. 匠魂主世界空岛史莱姆植物与凝胶块
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeSapling", 0);
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeGel", 0); // 蓝色史莱姆凝胶块
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeGel", 1); // 绿色史莱姆凝胶块

        // 6. Natura 主世界与下界树木、树苗、作物及浆果
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 0); // 大麦
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 3); // 棉花
        addStaticItemField(out, seen, "mods.natura.common.NContent", "seeds", 0); // 大麦种子
        addStaticItemField(out, seen, "mods.natura.common.NContent", "seeds", 1); // 棉花种子
        for (int m = 0; m < 4; m++) {
            addStaticItemField(out, seen, "mods.natura.common.NContent", "berryItem", m); // 主世界浆果
            addStaticItemField(out, seen, "mods.natura.common.NContent", "netherBerryItem", m); // 下界浆果
        }
        // Natura 树苗：红杉、桉树、酒花树、樱花、幽灵木、血木、暗影木、导火木
        for (int m = 0; m < 8; m++) {
            addStaticBlockField(out, seen, "mods.natura.common.NContent", "floraSapling", m);
        }
        // Natura 下界原木（幽灵木、血木、暗影木、导火木）
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "tree", 2); // 幽灵木原木
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "bloodwood", 0); // 血木原木
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "darkTree", 0); // 暗影木原木
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "darkTree", 1); // 导火木原木

        // 7. 潘马斯农场核心主世界作物（广泛用于 GTNH 食物/生物质/棉花/植物油/胶水/香料路线）
        String[] hcFields = {
                "cottonItem", "soybeanItem", "riceItem", "cornItem", "barleyItem", "oatsItem", "ryeItem",
                "tomatoItem", "chilipepperItem", "garlicItem", "onionItem", "peanutItem", "grapeItem",
                "strawberryItem", "blueberryItem", "candleberryItem", "bambooshootItem", "seaweedItem",
                "spiceleafItem", "teaItem", "coffeebeanItem", "cucumberItem", "lettuceItem", "cabbageItem"
        };
        for (String f : hcFields) {
            addStaticItemField(out, seen, "com.pam.harvestcraft.ItemRegistry", f, 0);
        }

        return out;
    }

    /** 主世界与下界生物掉落物、畜牧渔业产物及天然魔法掉落物。 */
    private static List<ItemStack> buildMobAndMagicDrops(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // 1. 原版被动动物与钓鱼产物
        addUnique(out, seen, new ItemStack(Items.leather, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.wool, 1, 0));
        addUnique(out, seen, new ItemStack(Items.feather, 1, 0));
        addUnique(out, seen, new ItemStack(Items.egg, 1, 0));
        addUnique(out, seen, new ItemStack(Items.beef, 1, 0));
        addUnique(out, seen, new ItemStack(Items.porkchop, 1, 0));
        addUnique(out, seen, new ItemStack(Items.chicken, 1, 0));
        addUnique(out, seen, new ItemStack(Items.fish, 1, 0)); // 生鱼
        addUnique(out, seen, new ItemStack(Items.fish, 1, 1)); // 生鲑鱼
        addUnique(out, seen, new ItemStack(Items.fish, 1, 3)); // 河豚
        addUnique(out, seen, new ItemStack(Items.dye, 1, 0)); // 墨囊

        // 2. 原版主世界与下界敌对生物掉落物
        addUnique(out, seen, new ItemStack(Items.bone, 1, 0));
        addUnique(out, seen, new ItemStack(Items.string, 1, 0));
        addUnique(out, seen, new ItemStack(Items.spider_eye, 1, 0));
        addUnique(out, seen, new ItemStack(Items.gunpowder, 1, 0));
        addUnique(out, seen, new ItemStack(Items.rotten_flesh, 1, 0));
        addUnique(out, seen, new ItemStack(Items.slime_ball, 1, 0));
        addUnique(out, seen, new ItemStack(Items.ender_pearl, 1, 0));
        addUnique(out, seen, new ItemStack(Items.blaze_rod, 1, 0));
        addUnique(out, seen, new ItemStack(Items.ghast_tear, 1, 0));
        addUnique(out, seen, new ItemStack(Items.magma_cream, 1, 0));
        addUnique(out, seen, new ItemStack(Items.gold_nugget, 1, 0));
        addUnique(out, seen, new ItemStack(Items.skull, 1, 1)); // 凋灵骷髅头颅

        // 3. 神秘时代 4 主世界蕴魔碎片、琥珀、水银与僵尸脑
        for (int m = 0; m < 6; m++) {
            addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemShard", m);
        }
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemResource", 3); // 水银
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemResource", 6); // 琥珀
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemZombieBrain", 0);

        // 4. 匠魂与 Natura 主世界/下界生物掉落物
        addStaticItemField(out, seen, "tconstruct.world.TinkerWorld", "strangeFood", 0); // 蓝色粘液球
        addStaticItemField(out, seen, "tconstruct.world.TinkerWorld", "strangeFood", 1); // 凝固血
        addStaticItemField(out, seen, "tconstruct.tools.TinkerTools", "materials", 8);   // 凋灵骨（Necrotic Bone）
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 6);    // 小鬼皮革
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 7);    // 烈焰线
        addStaticItemField(out, seen, "mods.natura.common.NContent", "impMeat", 0);      // 生小鬼皮

        // 5. 林业野生蜂巢蜜脾（普通、可可、灼热、丝缕、冰冻、滴水、柔丝蜜脾）
        for (int m = 0; m <= 6; m++) {
            addRegisteredItem(out, seen, "Forestry:beeCombs", m);
        }

        return out;
    }

    private static void addStaticStackField(List<ItemStack> out, Set<String> seen, String className, String fieldName) {
        try {
            Field f = Class.forName(className).getField(fieldName);
            Object val = f.get(null);
            if (val instanceof ItemStack) {
                addUnique(out, seen, (ItemStack) val);
            }
        } catch (Throwable ignored) {}
    }

    private static void addStaticItemField(List<ItemStack> out, Set<String> seen, String className, String fieldName, int meta) {
        try {
            Field f = Class.forName(className).getField(fieldName);
            Object val = f.get(null);
            if (val instanceof Item) {
                addUnique(out, seen, new ItemStack((Item) val, 1, meta));
            }
        } catch (Throwable ignored) {}
    }

    private static void addStaticBlockField(List<ItemStack> out, Set<String> seen, String className, String fieldName, int meta) {
        try {
            Field f = Class.forName(className).getField(fieldName);
            Object val = f.get(null);
            if (val instanceof Block) {
                addUnique(out, seen, new ItemStack((Block) val, 1, meta));
            }
        } catch (Throwable ignored) {}
    }

    private static void addRegisteredItem(List<ItemStack> out, Set<String> seen, String regName, int meta) {
        try {
            Object obj = Item.itemRegistry.getObject(regName);
            if (obj instanceof Item) {
                addUnique(out, seen, new ItemStack((Item) obj, 1, meta));
            }
        } catch (Throwable ignored) {}
    }

    private static void addRegisteredBlock(List<ItemStack> out, Set<String> seen, String regName, int meta) {
        try {
            Object obj = Block.blockRegistry.getObject(regName);
            if (obj instanceof Block && obj != Blocks.air) {
                addUnique(out, seen, new ItemStack((Block) obj, 1, meta));
            }
        } catch (Throwable ignored) {}
    }

    private static void addUnique(List<ItemStack> out, Set<String> seen, ItemStack st) {
        if (st == null || st.getItem() == null) return;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(st.getItem()));
        String nbt = st.hasTagCompound() ? st.getTagCompound().toString() : "";
        String key = reg + "@" + st.getItemDamage() + "@" + nbt;
        if (!seen.add(key)) return;
        ItemStack copy = st.copy();
        copy.stackSize = 1;
        out.add(copy);
    }
}
