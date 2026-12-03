package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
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
 * Generates a pure, machine-free GTNH 2.9.0 Survival (Peaceful, no rain) sandbox save featuring ONLY
 * categorized Storage Drawer Walls stocked with ALL Overworld &amp; Nether raw resources:
 * <ul>
 *   <li><b>North Wall</b>: 100% of GTNH + BartWorks Overworld &amp; Nether Raw Ores ({@link OrePrefixes#rawOre}),
 *       dynamically enumerated from {@link WorldgenGTOreLayer#sList} and {@link WorldgenGTOreSmallPieces#sList}
 *       for full ore processing &amp; byproducts (zero ingots, zero ore dusts);</li>
 *   <li><b>West Wall (North Bay)</b>: Overworld &amp; Nether terrain blocks (Dirt, Grass, Podzol, Mycelium,
 *       Stone, Cobble, Sand, Red Sand, Gravel, Clay, Obsidian, Netherrack, Soul Sand, Glowstone, GT Stones,
 *       AE2 Sky Stone) &amp; raw natural fluid cells (Water, Lava, Oils, Natural Gas);</li>
 *   <li><b>East Wall</b>: Overworld &amp; Nether logs, saplings, crops, seeds, berries, flowers, mushrooms &amp;
 *       mod plants (Vanilla, IC2 Rubber, Thaumcraft 4, Tinkers' Slime, Natura, Pam's HarvestCraft);</li>
 *   <li><b>West Wall (South Bay)</b>: Overworld &amp; Nether mob drops, animal products &amp; magic raw drops
 *       (Leather, Wool, Bone, String, Slimeball, Ender Pearl, Blaze Rod, Ghast Tear, Magma Cream, Wither Skull,
 *       TC4 Primal Shards / Amber / Quicksilver / Zombie Brain, Natura Imp Leather / Flame String,
 *       TConstruct Necrotic Bone / Coagulated Blood, Forestry Honeycombs).</li>
 * </ul>
 * Every drawer is initialized to 64-stack base capacity + 5x Tanzanite Storage Upgrades (640x = 2,621,440 max),
 * filled to 31,250 stacks (2,000,000 for 64-stack / 500,000 for 16-stack), locked &amp; quantified, with a flush
 * center-floor Drawer Controller per wall bay so every drawer stays within the 12-block network radius.
 */
public final class DrawerWallSandboxBuilder {
    /** 31,250 stacks per drawer = 2,000,000 for 64-stack items, 500,000 for 16-stack items (~76% of 2,621,440 max). */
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
            // Peaceful eternal noon, permanent clear weather (~1.58 real-time years), keepInventory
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

            // 1. Clear generous 76x12x80 completely unobstructed flat building arena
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

            // 2. Collect deduplicated Overworld + Nether raw resource catalogs by category
            Set<String> globalSeen = new HashSet<>();
            List<ItemStack> rawOres = buildOverworldNetherRawOres(globalSeen);
            List<ItemStack> terrainAndFluids = buildTerrainAndFluids(globalSeen);
            List<ItemStack> plantsAndCrops = buildLogsSaplingsCropsPlants(globalSeen);
            List<ItemStack> mobAndMagicDrops = buildMobAndMagicDrops(globalSeen);

            DrawerHandles h = new DrawerHandles();
            ItemStack rawIronRef = GtMachineInspector.isGregTechLoaded()
                    ? GTOreDictUnificator.get(OrePrefixes.rawOre, Materials.Iron, 1) : null;
            Tracker tracker = new Tracker(rawIronRef);

            // 3. Build categorized 4-row Storage Drawer Wall Bays (each <= 25 cols wide for 12-block Controller range!)
            // Bay 1 (North, facing SOUTH): Overworld & Nether Raw Ores (up to 100 in front wall; overflow behind aisle)
            int maxPerWall = 25 * 4; // 100 drawers (center controller reaches +-12 blocks!)
            if (rawOres.size() <= maxPerWall) {
                buildWallAlongX(ws, h, tracker, rawOres, baseX, baseY, baseZ - 6, 3,
                        new String[]{"主世界+下界粗矿", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
            } else {
                buildWallAlongX(ws, h, tracker, rawOres.subList(0, maxPerWall), baseX, baseY, baseZ - 6, 3,
                        new String[]{"主世界+下界粗矿 A", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
                buildWallAlongX(ws, h, tracker, rawOres.subList(maxPerWall, rawOres.size()), baseX, baseY, baseZ - 11, 3,
                        new String[]{"主世界+下界粗矿 B", "100% 粗矿含副产", "每格 200万 库存", "5x 坦桑石升级"});
            }

            // Bay 2 (West-North, facing EAST): Terrain Blocks, GT Stones & Natural Fluid Cells
            int bay2Cols = Math.max(1, (terrainAndFluids.size() + 3) / 4);
            int bay2CenterZ = baseZ - 2 + (bay2Cols / 2);
            buildWallAlongZ(ws, h, tracker, terrainAndFluids, baseX - 15, baseY, bay2CenterZ, 5,
                    new String[]{"泥土/石头/地形", "黑花岗/玄武岩", "与自然流体单元", "水/岩浆/原油"});

            // Bay 4 (West-South, facing EAST): Overworld & Nether Mob Drops & Magic Raw Drops
            int bay4StartZ = (baseZ - 2) + bay2Cols + 3;
            int bay4Cols = Math.max(1, (mobAndMagicDrops.size() + 3) / 4);
            int bay4CenterZ = bay4StartZ + (bay4Cols / 2);
            buildWallAlongZ(ws, h, tracker, mobAndMagicDrops, baseX - 15, baseY, bay4CenterZ, 5,
                    new String[]{"主世界+下界", "生物掉落物与", "动物/魔导原料", "珍珠/烈焰棒/碎片"});

            // Bay 3 (East, facing WEST): Logs, Saplings, Crops, Seeds, Flowers, Mushrooms & Mod Plants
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

            // 4. Recessed floor Glowstone lighting across the courtyard (zero machines, zero obstacles!)
            for (int gx = -12; gx <= 12; gx += 6) {
                for (int gz = -3; gz <= 21; gz += 6) {
                    if (ws.getBlock(baseX + gx, baseY - 1, baseZ + gz) == Blocks.stone) {
                        ws.setBlock(baseX + gx, baseY - 1, baseZ + gz, Blocks.glowstone);
                    }
                }
            }

            // 5. Position player squarely in the courtyard facing North toward the Raw Ore wall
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

    /** Places a 4-row wall extending along X centered on {@code centerX}, facing {@code facingSide} (2=N, 3=S). */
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

    /** Places a 4-row wall extending along Z centered on {@code centerZ}, facing {@code facingSide} (4=W, 5=E). */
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
        ws.setBlock(x, y, z, h.fullDrawers1, 0, 3); // Oak 1x1 full drawer
        TileEntity te = ws.getTileEntity(x, y, z);
        if (te == null || !h.clsTileDrawers.isInstance(te)) return;

        if (h.clsTileDrawersStd.isInstance(te)) {
            h.mSetDrawerCount.invoke(te, 1);
        }
        h.mSetDrawerCapacity.invoke(te, 64);
        h.mSetDirection.invoke(te, facingSide);
        if (h.upgradeItem != null) {
            // 5x Tanzanite Storage Upgrade (meta 8, 128x each = 640x multiplier):
            // 64 stacks * 640x * 64/stack = 2,621,440 max capacity (655,360 for 16-stack items)!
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

    /** Restores a single drawer's count cleanly (e.g. after smoke-test consumption). */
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
     * Dynamically enumerates EVERY SINGLE GTNH 2.9.0 + BartWorks Raw Ore ({@link OrePrefixes#rawOre})
     * that naturally generates in the Overworld or Nether (both large ore veins and small ores).
     */
    /** Collects the complete deduplicated list of all raw natural sandbox resources across all 4 walls. */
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

        // Place iconic base Overworld ores first so the front-left of the wall is immediately recognizable
        Materials[] priorityFirst = {
                Materials.Iron, Materials.Copper, Materials.Tin, Materials.Coal, Materials.Redstone,
                Materials.Gold, Materials.Silver, Materials.Lead, Materials.Lapis, Materials.Diamond,
                Materials.Emerald, Materials.Sulfur, Materials.Salt, Materials.RockSalt, Materials.CertusQuartz,
                Materials.NetherQuartz, Materials.Quartzite, Materials.Nickel, Materials.Zinc
        };
        for (Materials mat : priorityFirst) {
            addRawOreMaterial(out, seen, mat);
        }

        // Dynamically scan ALL registered GTNH + BartWorks large ore veins in Overworld & Nether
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

        // Dynamically scan ALL registered GTNH + BartWorks small ores in Overworld & Nether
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

    /** Overworld &amp; Nether terrain blocks, natural stones, and raw natural fluid cells. */
    private static List<ItemStack> buildTerrainAndFluids(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // Core Overworld soils & terrain
        addUnique(out, seen, new ItemStack(Blocks.dirt, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.grass, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.dirt, 1, 2)); // Podzol
        addUnique(out, seen, new ItemStack(Blocks.mycelium, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.cobblestone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.stone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.mossy_cobblestone, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.sand, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.sand, 1, 1)); // Red Sand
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

        // Core Nether terrain
        addUnique(out, seen, new ItemStack(Blocks.netherrack, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.soul_sand, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.glowstone, 1, 0));
        addUnique(out, seen, new ItemStack(Items.glowstone_dust, 1, 0));

        // GTNH Natural Overworld/Nether Stones & AE2 Meteorite Sky Stone
        if (GtMachineInspector.isGregTechLoaded()) {
            if (GregTechAPI.sBlockGranites != null) {
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockGranites, 1, 0)); // Black Granite
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockGranites, 1, 8)); // Red Granite
            }
            if (GregTechAPI.sBlockStones != null) {
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockStones, 1, 0)); // Marble
                addUnique(out, seen, new ItemStack(GregTechAPI.sBlockStones, 1, 8)); // Basalt
            }
        }
        addRegisteredBlock(out, seen, "appliedenergistics2:tile.BlockSkyStone", 0);
        addRegisteredItem(out, seen, "appliedenergistics2:item.ItemMultiMaterial", 1); // Charged Certus Quartz

        // Raw natural Overworld/Nether fluids in Universal Fluid Cells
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

    /** Overworld &amp; Nether trees, saplings, crops, seeds, berries, flowers, mushrooms &amp; mod plants. */
    private static List<ItemStack> buildLogsSaplingsCropsPlants(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // 1. All 6 Vanilla Logs & 6 Vanilla Saplings
        for (int m = 0; m < 4; m++) addUnique(out, seen, new ItemStack(Blocks.log, 1, m));
        for (int m = 0; m < 2; m++) addUnique(out, seen, new ItemStack(Blocks.log2, 1, m));
        for (int m = 0; m < 6; m++) addUnique(out, seen, new ItemStack(Blocks.sapling, 1, m));

        // 2. IC2 Rubber Tree (Log, Sapling, Sticky Resin)
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "rubberWood");
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "rubberSapling");
        addStaticStackField(out, seen, "ic2.core.Ic2Items", "resin");

        // 3. Vanilla Crops, Seeds, Plants, Mushrooms & Flowers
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
        addUnique(out, seen, new ItemStack(Items.dye, 1, 3)); // Cocoa Beans
        addUnique(out, seen, new ItemStack(Items.nether_wart, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.brown_mushroom, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.red_mushroom, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.yellow_flower, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 0)); // Poppy
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 1)); // Blue Orchid
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 2)); // Allium
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 3)); // Azure Bluet
        addUnique(out, seen, new ItemStack(Blocks.red_flower, 1, 8)); // Oxeye Daisy
        addUnique(out, seen, new ItemStack(Blocks.double_plant, 1, 0)); // Sunflower
        addUnique(out, seen, new ItemStack(Blocks.double_plant, 1, 4)); // Rose Bush

        // 4. Thaumcraft 4 Overworld Magical Trees & Flora
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockMagicalLog", 0); // Greatwood
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockMagicalLog", 1); // Silverwood
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 0); // Greatwood Sapling
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 1); // Silverwood Sapling
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 2); // Shimmerleaf
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 3); // Cinderpearl
        addStaticBlockField(out, seen, "thaumcraft.common.config.ConfigBlocks", "blockCustomPlant", 5); // Vishroom

        // 5. Tinkers' Construct Overworld Slime Island Plants & Gel
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeSapling", 0);
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeGel", 0); // Blue Slime Gel
        addStaticBlockField(out, seen, "tconstruct.world.TinkerWorld", "slimeGel", 1); // Green Slime Gel

        // 6. Natura Overworld & Nether Trees, Saplings, Crops & Berries
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 0); // Barley
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 3); // Cotton
        addStaticItemField(out, seen, "mods.natura.common.NContent", "seeds", 0); // Barley Seeds
        addStaticItemField(out, seen, "mods.natura.common.NContent", "seeds", 1); // Cotton Seeds
        for (int m = 0; m < 4; m++) {
            addStaticItemField(out, seen, "mods.natura.common.NContent", "berryItem", m); // Overworld Berries
            addStaticItemField(out, seen, "mods.natura.common.NContent", "netherBerryItem", m); // Nether Berries
        }
        // Natura Saplings: Redwood, Eucalyptus, Hopseed, Sakura, Ghostwood, Bloodwood, Darkwood, Fusewood
        for (int m = 0; m < 8; m++) {
            addStaticBlockField(out, seen, "mods.natura.common.NContent", "floraSapling", m);
        }
        // Natura Nether Logs (Ghostwood, Bloodwood, Darkwood, Fusewood)
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "tree", 2); // Ghostwood Log
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "bloodwood", 0); // Bloodwood Log
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "darkTree", 0); // Darkwood Log
        addStaticBlockField(out, seen, "mods.natura.common.NContent", "darkTree", 1); // Fusewood Log

        // 7. Pam's HarvestCraft Key Overworld Crops (used across GTNH food/bio/cotton/oil/glue/spice)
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

    /** Overworld &amp; Nether mob drops, animal products &amp; natural magic drops. */
    private static List<ItemStack> buildMobAndMagicDrops(Set<String> seen) {
        List<ItemStack> out = new ArrayList<>();

        // 1. Vanilla Passive Animal & Fishing Products
        addUnique(out, seen, new ItemStack(Items.leather, 1, 0));
        addUnique(out, seen, new ItemStack(Blocks.wool, 1, 0));
        addUnique(out, seen, new ItemStack(Items.feather, 1, 0));
        addUnique(out, seen, new ItemStack(Items.egg, 1, 0));
        addUnique(out, seen, new ItemStack(Items.beef, 1, 0));
        addUnique(out, seen, new ItemStack(Items.porkchop, 1, 0));
        addUnique(out, seen, new ItemStack(Items.chicken, 1, 0));
        addUnique(out, seen, new ItemStack(Items.fish, 1, 0)); // Raw Fish
        addUnique(out, seen, new ItemStack(Items.fish, 1, 1)); // Raw Salmon
        addUnique(out, seen, new ItemStack(Items.fish, 1, 3)); // Pufferfish
        addUnique(out, seen, new ItemStack(Items.dye, 1, 0)); // Ink Sac

        // 2. Vanilla Overworld & Nether Hostile Mob Drops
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
        addUnique(out, seen, new ItemStack(Items.skull, 1, 1)); // Wither Skeleton Skull

        // 3. Thaumcraft 4 Overworld Infused Shards, Amber, Quicksilver & Zombie Brain
        for (int m = 0; m < 6; m++) {
            addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemShard", m);
        }
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemResource", 3); // Quicksilver
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemResource", 6); // Amber
        addStaticItemField(out, seen, "thaumcraft.common.config.ConfigItems", "itemZombieBrain", 0);

        // 4. Tinkers' Construct & Natura Overworld/Nether Mob Drops
        addStaticItemField(out, seen, "tconstruct.world.TinkerWorld", "strangeFood", 0); // Blue Slimeball
        addStaticItemField(out, seen, "tconstruct.world.TinkerWorld", "strangeFood", 1); // Coagulated Blood
        addStaticItemField(out, seen, "tconstruct.tools.TinkerTools", "materials", 8);   // Necrotic Bone
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 6);    // Imp Leather
        addStaticItemField(out, seen, "mods.natura.common.NContent", "plantItem", 7);    // Flame String
        addStaticItemField(out, seen, "mods.natura.common.NContent", "impMeat", 0);      // Raw Imphide

        // 5. Forestry Wild Beehive Combs (Honey, Cocoa, Simmering, Stringy, Frozen, Dripping, Silky)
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
