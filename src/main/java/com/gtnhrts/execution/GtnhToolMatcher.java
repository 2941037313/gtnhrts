package com.gtnhrts.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.world.GtMachineInspector;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GTNH 2.9.0 Tool &amp; Harvest-Level Matcher + AoE/Over-Speed Safety Guard.
 *
 * <p>Integrates directly via pure-client soft-reflection with GTNH's built-in {@code WailaHarvestability}
 * ({@code BlockHelper}, {@code ToolHelper}, {@code ProxyGregTech}, {@code ProxyIguanaTweaks}) alongside
 * Forge harvest levels, GregTech 5u special tools (Wrench / Wire Cutter / Crowbar / Electric Tools),
 * IC2 wrenches, and Tinkers' Construct / IguanaTweaks tool rules.</p>
 *
 * <p>Also classifies 3x3/multi-block AoE tools (TiC Hammer, Excavator, Lumber Axe, Scythe, GT 3x3 Drill mode,
 * Draconic AoE mode, active Terra Shatterer) so surgical RTS demolition NEVER blows collateral holes in the base.</p>
 */
public final class GtnhToolMatcher {
    public static final int SLOT_NONE = GtnhToolMatchLogic.SLOT_NONE;
    public static final int SLOT_REJECTED_ONLY_AOE = GtnhToolMatchLogic.SLOT_REJECTED_ONLY_AOE;
    public static final int SLOT_UNBREAKABLE = GtnhToolMatchLogic.SLOT_UNBREAKABLE;

    /** Threshold above which a block breaks in <= 3 ticks and MUST use strict single-packet targeted breaking. */
    public static final float INSTANT_BREAK_GUARD_THRESHOLD = GtnhToolMatchLogic.INSTANT_BREAK_GUARD_THRESHOLD;

    // Re-export pure DTO types for callers
    public static final class BlockRequirement extends Object {
        public final GtnhToolMatchLogic.BlockRequirement pure;
        public final String requiredToolClass;
        public final int requiredHarvestLevel;
        public final String harvestLevelName;
        public final boolean unbreakable;
        public final boolean specialGtOrModTool;
        public final boolean requiresToolToDrop;

        public BlockRequirement(String requiredToolClass,
                                int requiredHarvestLevel,
                                String harvestLevelName,
                                boolean unbreakable,
                                boolean specialGtOrModTool,
                                boolean requiresToolToDrop) {
            this.pure = new GtnhToolMatchLogic.BlockRequirement(
                    requiredToolClass, requiredHarvestLevel, harvestLevelName,
                    unbreakable, specialGtOrModTool, requiresToolToDrop);
            this.requiredToolClass = pure.requiredToolClass;
            this.requiredHarvestLevel = pure.requiredHarvestLevel;
            this.harvestLevelName = pure.harvestLevelName;
            this.unbreakable = pure.unbreakable;
            this.specialGtOrModTool = pure.specialGtOrModTool;
            this.requiresToolToDrop = pure.requiresToolToDrop;
        }

        public String describe() {
            return pure.describe();
        }
    }

    public static final class ToolCandidate {
        public final GtnhToolMatchLogic.ToolCandidate pure;
        public ToolCandidate(int slotIndex,
                             Set<String> toolClasses,
                             int harvestLevelForReq,
                             boolean canHarvestBlock,
                             boolean effective,
                             float digSpeed,
                             float relHardness,
                             boolean aoeTool,
                             boolean usable) {
            this.pure = new GtnhToolMatchLogic.ToolCandidate(
                    slotIndex, toolClasses, harvestLevelForReq, canHarvestBlock,
                    effective, digSpeed, relHardness, aoeTool, usable);
        }
    }

    public static final class MatchResult {
        public final int slot;
        public final BlockRequirement requirement;
        public final boolean matchedExactToolAndLevel;
        public final boolean instantBreakRisk;
        public final boolean onlyAoEAvailable;
        public final float estimatedRelHardness;
        public final String diagnostic;

        public MatchResult(int slot,
                           BlockRequirement requirement,
                           boolean matchedExactToolAndLevel,
                           boolean instantBreakRisk,
                           boolean onlyAoEAvailable,
                           float estimatedRelHardness,
                           String diagnostic) {
            this.slot = slot;
            this.requirement = requirement;
            this.matchedExactToolAndLevel = matchedExactToolAndLevel;
            this.instantBreakRisk = instantBreakRisk;
            this.onlyAoEAvailable = onlyAoEAvailable;
            this.estimatedRelHardness = estimatedRelHardness;
            this.diagnostic = diagnostic != null ? diagnostic : "";
        }
    }

    // Soft-reflection caches for GTNH built-in WailaHarvestability & GT MetaGeneratedTool
    private static boolean wailaInit;
    private static boolean wailaAvailable;
    private static Method mWailaGetEffectiveTool;
    private static Method mWailaIsUnbreakable;
    private static Method mWailaIsToolEffective;
    private static Method mWailaCanHarvestLevel;
    private static Method mWailaCanHarvestBlock;
    private static Method mWailaGetHarvestLevelName;
    private static Method mGtGetToolModeName;
    private static Method mGtGetToolMode;

    private GtnhToolMatcher() {}

    private static void ensureWailaInit() {
        if (wailaInit) return;
        wailaInit = true;
        try {
            Class<?> bh = Class.forName("squeek.wailaharvestability.helpers.BlockHelper");
            mWailaGetEffectiveTool = bh.getMethod("getEffectiveToolOf",
                    World.class, int.class, int.class, int.class, Block.class, int.class);
            mWailaIsUnbreakable = bh.getMethod("isBlockUnbreakable",
                    Block.class, World.class, int.class, int.class, int.class);
            Class<?> th = Class.forName("squeek.wailaharvestability.helpers.ToolHelper");
            mWailaIsToolEffective = th.getMethod("isToolEffectiveAgainst",
                    ItemStack.class, Block.class, int.class, String.class);
            mWailaCanHarvestLevel = th.getMethod("canToolHarvestLevel",
                    ItemStack.class, Block.class, int.class, int.class);
            mWailaCanHarvestBlock = th.getMethod("canToolHarvestBlock",
                    ItemStack.class, Block.class, int.class);
            try {
                Class<?> ig = Class.forName("squeek.wailaharvestability.proxy.ProxyIguanaTweaks");
                mWailaGetHarvestLevelName = ig.getMethod("getHarvestLevelName", int.class);
            } catch (Throwable ignored) {}
            wailaAvailable = true;
        } catch (Throwable ignored) {
            wailaAvailable = false;
        }
        try {
            Class<?> mgt = Class.forName("gregtech.api.items.MetaGeneratedTool");
            mGtGetToolMode = mgt.getMethod("getToolMode", ItemStack.class);
            mGtGetToolModeName = mgt.getMethod("getToolModeName", ItemStack.class);
        } catch (Throwable ignored) {}
    }

    public static boolean isWailaHarvestabilityAvailable() {
        ensureWailaInit();
        return wailaAvailable;
    }

    /** Inspects live world block at {@code pos} using GTNH's WailaHarvestability + GT5u + Forge rules. */
    public static BlockRequirement inspectBlockRequirement(World world, BlockPos3 pos) {
        if (world == null || pos == null) {
            return new BlockRequirement("", -1, "", true, false, false);
        }
        Block blk = world.getBlock(pos.x, pos.y, pos.z);
        if (blk == null || blk.isAir(world, pos.x, pos.y, pos.z)) {
            return new BlockRequirement("", -1, "", false, false, false);
        }
        int meta = world.getBlockMetadata(pos.x, pos.y, pos.z);
        float hardness = blk.getBlockHardness(world, pos.x, pos.y, pos.z);
        boolean unbreakable = hardness < 0.0F;
        ensureWailaInit();
        if (!unbreakable && wailaAvailable && mWailaIsUnbreakable != null) {
            try {
                Object ub = mWailaIsUnbreakable.invoke(null, blk, world, pos.x, pos.y, pos.z);
                if (ub instanceof Boolean && (Boolean) ub) unbreakable = true;
            } catch (Throwable ignored) {}
        }
        if (unbreakable) {
            return new BlockRequirement("", -1, "", true, false, true);
        }

        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        boolean isGt = GtMachineInspector.isGregTechTileEntity(te);
        String reg = String.valueOf(GameData.getBlockRegistry().getNameForObject(blk)).toLowerCase(Locale.ROOT);
        String toolClass = blk.getHarvestTool(meta);
        int reqLevel = blk.getHarvestLevel(meta);

        // 1. Check GTNH's built-in WailaHarvestability effective tool resolver
        if ((toolClass == null || toolClass.isEmpty()) && wailaAvailable && mWailaGetEffectiveTool != null) {
            try {
                Object eff = mWailaGetEffectiveTool.invoke(null, world, pos.x, pos.y, pos.z, blk, meta);
                if (eff instanceof String && !((String) eff).isEmpty()) {
                    toolClass = (String) eff;
                }
            } catch (Throwable ignored) {}
        }

        // 2. GT5u special tile overrides (cables need GT Wire Cutter BEFORE generic GT Wrench fallback!)
        String specialOverride = GtnhToolMatchLogic.resolveSpecialToolClass(
                toolClass, isGt, isGt && isGtCableTile(te), reg);
        boolean specialTool = !specialOverride.isEmpty();
        if (specialTool) {
            toolClass = specialOverride;
        }

        String lvlName = "";
        if (reqLevel >= 0 && wailaAvailable && mWailaGetHarvestLevelName != null) {
            try {
                Object nm = mWailaGetHarvestLevelName.invoke(null, reqLevel);
                if (nm instanceof String) lvlName = (String) nm;
            } catch (Throwable ignored) {}
        }
        boolean reqToDrop = specialTool || !blk.getMaterial().isToolNotRequired() || reqLevel >= 0;
        return new BlockRequirement(toolClass != null ? toolClass : "", reqLevel, lvlName, false, specialTool, reqToDrop);
    }

    /** Evaluates the player's entire 36-slot inventory against {@code pos} using live GTNH rules. */
    public static MatchResult selectBestToolFromInventory(EntityPlayerSP player,
                                                          World world,
                                                          BlockPos3 pos,
                                                          boolean avoidAoE) {
        BlockRequirement req = inspectBlockRequirement(world, pos);
        if (req.unbreakable) {
            return new MatchResult(SLOT_UNBREAKABLE, req, false, false, false, 0.0F,
                    RtsI18n.zhEn("目标方块不可破坏", "Target block is unbreakable"));
        }
        if (player == null || player.inventory == null || world == null) {
            return new MatchResult(SLOT_NONE, req, false, false, false, 0.0F,
                    RtsI18n.zhEn("玩家未在世界中", "Player is not in world"));
        }

        Block blk = world.getBlock(pos.x, pos.y, pos.z);
        int meta = world.getBlockMetadata(pos.x, pos.y, pos.z);
        List<ToolCandidate> candidates = new ArrayList<>();
        ItemStack[] inv = player.inventory.mainInventory;
        int prevSlot = player.inventory.currentItem;
        ItemStack prevHeld = inv[prevSlot];

        int scanLen = GtnhToolMatchLogic.sanitizeMainInventoryScanLength(inv.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = inv[i];
            if (st == null || st.getItem() == null || st.stackSize <= 0) continue;
            ToolCandidate cand = evaluateStackLive(player, world, pos, blk, meta, req, i, st, prevSlot, prevHeld);
            if (cand != null) candidates.add(cand);
        }

        // Compute bare-hand fallback relative hardness for fragile/no-tool-required blocks
        float bareRel = 0.0F;
        try {
            inv[prevSlot] = null;
            bareRel = blk.getPlayerRelativeBlockHardness(player, world, pos.x, pos.y, pos.z);
        } catch (Throwable ignored) {
        } finally {
            player.inventory.currentItem = prevSlot;
            inv[prevSlot] = prevHeld;
        }

        return selectBestTool(req, candidates, avoidAoE, bareRel);
    }

    /**
     * Pure headless-testable GTNH tool selector!
     * Strictly matches required tool class &amp; harvest level, rejects AoE 3x3 tools when {@code avoidAoE == true},
     * and flags {@code instantBreakRisk} whenever {@code relHardness >= INSTANT_BREAK_GUARD_THRESHOLD}.
     */
    public static MatchResult selectBestTool(BlockRequirement req,
                                             List<ToolCandidate> candidates,
                                             boolean avoidAoE,
                                             float bareHandRelHardness) {
        List<GtnhToolMatchLogic.ToolCandidate> pureCands = new ArrayList<>();
        if (candidates != null) {
            for (ToolCandidate c : candidates) {
                if (c != null) pureCands.add(c.pure);
            }
        }
        GtnhToolMatchLogic.MatchResult r = GtnhToolMatchLogic.selectBestTool(
                req != null ? req.pure : null, pureCands, avoidAoE, bareHandRelHardness);
        return new MatchResult(r.slot, req, r.matchedExactToolAndLevel, r.instantBreakRisk,
                r.onlyAoEAvailable, r.estimatedRelHardness, r.diagnostic);
    }

    public static boolean isInstantBreakRisk(float relHardness) {
        return GtnhToolMatchLogic.isInstantBreakRisk(relHardness);
    }

    /** Evaluates a single carried stack against live GTNH WailaHarvestability, Forge, GT5u, and TiC rules. */
    private static ToolCandidate evaluateStackLive(EntityPlayerSP player,
                                                   World world,
                                                   BlockPos3 pos,
                                                   Block blk,
                                                   int meta,
                                                   BlockRequirement req,
                                                   int slotIdx,
                                                   ItemStack st,
                                                   int prevSlot,
                                                   ItemStack prevHeld) {
        boolean usable = isToolStackUsable(st);
        if (!usable) return null;

        Set<String> classes = collectToolClasses(st);
        boolean aoe = isAreaOfEffectTool(st);

        int lvl = -1;
        if (!req.requiredToolClass.isEmpty()) {
            try {
                lvl = st.getItem().getHarvestLevel(st, req.requiredToolClass);
            } catch (Throwable ignored) {}
            if (lvl < 0 && st.hasTagCompound() && st.getTagCompound().hasKey("InfiTool")) {
                NBTTagCompound infi = st.getTagCompound().getCompoundTag("InfiTool");
                if (classes.contains(req.requiredToolClass)) {
                    lvl = Math.max(infi.getInteger("HarvestLevel"), infi.getInteger("HarvestLevel2"));
                }
            }
        }

        boolean effective = false;
        boolean canHarvest = false;
        if (wailaAvailable) {
            try {
                if (mWailaIsToolEffective != null) {
                    Object r = mWailaIsToolEffective.invoke(null, st, blk, meta,
                            req.requiredToolClass.isEmpty() ? null : req.requiredToolClass);
                    if (r instanceof Boolean) effective = (Boolean) r;
                }
                if (mWailaCanHarvestBlock != null && mWailaCanHarvestLevel != null) {
                    boolean chb = (Boolean) mWailaCanHarvestBlock.invoke(null, st, blk, meta);
                    boolean chl = req.requiredHarvestLevel < 0
                            || (Boolean) mWailaCanHarvestLevel.invoke(null, st, blk, meta, req.requiredHarvestLevel);
                    canHarvest = chb && chl;
                }
            } catch (Throwable ignored) {}
        }
        if (!effective) {
            try {
                effective = ForgeHooks.isToolEffective(st, blk, meta)
                        || (!req.requiredToolClass.isEmpty() && classes.contains(req.requiredToolClass));
            } catch (Throwable ignored) {}
        }
        if (!canHarvest) {
            try {
                canHarvest = ForgeHooks.canToolHarvestBlock(blk, meta, st)
                        || (req.requiredHarvestLevel >= 0 && lvl >= req.requiredHarvestLevel && effective)
                        || (req.specialGtOrModTool && classes.contains(req.requiredToolClass));
            } catch (Throwable ignored) {}
        }
        // If WailaHarvestability confirmed harvest level, ensure lvl >= req.requiredHarvestLevel
        if (canHarvest && req.requiredHarvestLevel >= 0 && lvl < req.requiredHarvestLevel) {
            lvl = req.requiredHarvestLevel;
        }

        float digSpeed = 1.0F;
        float relHard = 0.0F;
        try {
            digSpeed = st.getItem().getDigSpeed(st, blk, meta);
            if (slotIdx < 9) {
                player.inventory.currentItem = slotIdx;
            } else {
                player.inventory.mainInventory[prevSlot] = st;
            }
            digSpeed = ForgeEventFactory.getBreakSpeed(player, blk, meta, digSpeed, pos.x, pos.y, pos.z);
            relHard = blk.getPlayerRelativeBlockHardness(player, world, pos.x, pos.y, pos.z);
        } catch (Throwable ignored) {
        } finally {
            player.inventory.currentItem = prevSlot;
            player.inventory.mainInventory[prevSlot] = prevHeld;
        }
        if (digSpeed <= 0.0F && !req.specialGtOrModTool) {
            return null; // IguanaTweaks disabled tool (0 break speed!)
        }

        return new ToolCandidate(slotIdx, classes, lvl, canHarvest, effective, digSpeed, relHard, aoe, true);
    }

    /** Returns true if {@code st} is non-broken, non-Iguana-disabled, and has electric charge if electric. */
    public static boolean isToolStackUsable(ItemStack st) {
        if (st == null || st.getItem() == null || st.stackSize <= 0) return false;
        // IguanaTweaks disables vanilla tools by setting maxDamage <= 1
        if (st.getItem().isDamageable() && st.getMaxDamage() <= 1) return false;
        if (st.hasTagCompound()) {
            NBTTagCompound tag = st.getTagCompound();
            if (tag.hasKey("InfiTool") && tag.getCompoundTag("InfiTool").getBoolean("Broken")) {
                return false;
            }
            // Electric GT/IC2 tools: reject completely uncharged tools (0 EU)
            if (tag.hasKey("GT.ItemCharge")) {
                if (tag.getLong("GT.ItemCharge") <= 0L) return false;
            } else if (tag.hasKey("charge")) {
                // IC2 electric tools (Vajra, Mining Drill, Electric Wrench)
                if (tag.getDouble("charge") <= 0.0 && tag.getInteger("charge") <= 0) return false;
            }
        }
        return true;
    }

    /** Collects all Forge, OreDict, GT5u, IC2, and TiC tool classes supported by {@code st}. */
    public static Set<String> collectToolClasses(ItemStack st) {
        Set<String> out = new HashSet<>();
        if (st == null || st.getItem() == null) return out;
        try {
            Set<String> forgeClasses = st.getItem().getToolClasses(st);
            if (forgeClasses != null) {
                for (String c : forgeClasses) {
                    if (c != null && !c.isEmpty()) out.add(c.toLowerCase(Locale.ROOT));
                }
            }
        } catch (Throwable ignored) {}
        try {
            int[] ids = OreDictionary.getOreIDs(st);
            if (ids != null) {
                for (int id : ids) {
                    String name = OreDictionary.getOreName(id);
                    if ("craftingToolWrench".equals(name)) out.add("wrench");
                    else if ("craftingToolWireCutter".equals(name)) out.add("cutter");
                    else if ("craftingToolCrowbar".equals(name)) out.add("crowbar");
                    else if ("craftingToolSaw".equals(name)) out.add("axe");
                }
            }
        } catch (Throwable ignored) {}
        String reg = String.valueOf(GameData.getItemRegistry().getNameForObject(st.getItem())).toLowerCase(Locale.ROOT);
        int meta = st.getItemDamage();
        if ("gregtech:gt.metatool.01".equals(reg)) {
            if (meta == 16 || meta == 120 || meta == 122 || meta == 124) out.add("wrench");
            else if (meta == 26 || meta == 192 || meta == 196 || meta == 198 || meta == 200) out.add("cutter");
            else if (meta == 20) out.add("crowbar");
            else if (meta == 100 || meta == 102 || meta == 104 || meta == 130 || meta == 132 || meta == 134) {
                out.add("pickaxe");
                out.add("shovel");
            } else if (meta == 110 || meta == 112 || meta == 114) {
                out.add("axe");
            } else if (meta == 32) {
                out.add("shovel");
                out.add("crowbar");
            }
        } else if (reg.contains("ic2:itemtoolwrench") || reg.contains("gravisuite:vajra")) {
            if (reg.contains("wrench")) out.add("wrench");
            if (reg.contains("vajra")) {
                out.add("pickaxe");
                out.add("shovel");
                out.add("axe");
            }
        } else if (reg.startsWith("tconstruct:")) {
            if (reg.contains("pickaxe")) out.add("pickaxe");
            if (reg.contains("shovel") || reg.contains("mattock")) out.add("shovel");
            if (reg.contains("hatchet") || reg.contains("mattock")) out.add("axe");
        }
        return out;
    }

    /** Detects multi-block AoE tools (TiC Hammer/Excavator/LumberAxe/Scythe, GT 3x3 Drill mode, Draconic AoE, TerraPick). */
    public static boolean isAreaOfEffectTool(ItemStack st) {
        if (st == null || st.getItem() == null) return false;
        ensureWailaInit();
        String reg = String.valueOf(GameData.getItemRegistry().getNameForObject(st.getItem()));
        String cls = st.getItem().getClass().getName();
        String disp = "";
        try {
            disp = st.getDisplayName();
        } catch (Throwable ignored) {}
        String gtModeName = "";
        boolean gtMultiMode = false;
        if (mGtGetToolModeName != null && reg != null && reg.toLowerCase(Locale.ROOT).contains("gregtech:gt.metatool")) {
            try {
                Object mn = mGtGetToolModeName.invoke(st.getItem(), st);
                if (mn instanceof String) gtModeName = (String) mn;
            } catch (Throwable ignored) {}
            try {
                Object m = mGtGetToolMode.invoke(null, st);
                if (m instanceof Number && ((Number) m).intValue() > 0) gtMultiMode = true;
            } catch (Throwable ignored) {}
        }
        int digAoeNbt = 0;
        if (st.hasTagCompound()) {
            NBTTagCompound tag = st.getTagCompound();
            if (tag.hasKey("DigAOE")) digAoeNbt = Math.max(digAoeNbt, tag.getInteger("DigAOE"));
            if (tag.hasKey("enabled") && tag.getBoolean("enabled") && reg != null
                    && reg.toLowerCase(Locale.ROOT).contains("terrapick")) {
                digAoeNbt = Math.max(digAoeNbt, 1);
            }
        }
        return isAoEToolDescriptor(reg, cls, disp, st.getItemDamage(), gtModeName, gtMultiMode, digAoeNbt);
    }

    /** Pure headless-testable AoE tool classifier. */
    public static boolean isAoEToolDescriptor(String registryId,
                                              String className,
                                              String displayName,
                                              int meta,
                                              String gtModeName,
                                              boolean gtMultiMode,
                                              int nbtDigAoe) {
        return GtnhToolMatchLogic.isAoEToolDescriptor(
                registryId, className, displayName, meta, gtModeName, gtMultiMode, nbtDigAoe);
    }

    /** Searches available storage stock (e.g. AE2 Wireless Terminal or readable chests) for a matching 1x1 tool. */
    public static ItemKey findMatchingSafeToolInStock(BlockRequirement req, Map<ItemKey, Integer> stock) {
        if (req == null || req.unbreakable || stock == null || stock.isEmpty()) return null;
        String want = req.requiredToolClass;
        ItemKey best = null;
        int bestPriority = -1;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || e.getValue() == null || e.getValue() <= 0) continue;
            ItemStack proto = ItemKeyAdapter.toStack(k);
            if (proto == null || proto.getItem() == null) continue;
            if (!isToolStackUsable(proto)) continue;
            if (isAreaOfEffectTool(proto)) continue;
            Set<String> classes = collectToolClasses(proto);
            if (!want.isEmpty() && !classes.contains(want)) continue;

            int lvl = -1;
            if (!want.isEmpty()) {
                try {
                    lvl = proto.getItem().getHarvestLevel(proto, want);
                } catch (Throwable ignored) {}
                if (lvl < 0 && proto.hasTagCompound() && proto.getTagCompound().hasKey("InfiTool")) {
                    NBTTagCompound infi = proto.getTagCompound().getCompoundTag("InfiTool");
                    lvl = Math.max(infi.getInteger("HarvestLevel"), infi.getInteger("HarvestLevel2"));
                }
                if (lvl < 0 && k.registryId != null && k.registryId.contains("#tic=")) {
                    int headMat = GtnhToolMatchLogic.parseTicHeadMaterialId(k.registryId);
                    if (headMat >= 0) {
                        com.gtnhrts.tinkers.TinkersRecipeBridge.MaterialSpec ms =
                                com.gtnhrts.tinkers.TinkersRecipeBridge.getMaterialSpec(headMat);
                        if (ms != null) {
                            lvl = ms.harvestLevel;
                        }
                    }
                }
            }
            if (req.requiredHarvestLevel >= 0) {
                if (lvl >= 0 && lvl < req.requiredHarvestLevel) continue;
                if (lvl < 0 && k.registryId != null && k.registryId.contains("#tic=")) continue;
            }

            int prio = 10 + Math.max(0, lvl) * 5;
            if ("gregtech:gt.metatool.01".equalsIgnoreCase(k.registryId)) prio += 10;
            if (prio > bestPriority) {
                bestPriority = prio;
                best = k;
            }
        }
        return best;
    }

    private static boolean isGtCableTile(TileEntity te) {
        if (te == null) return false;
        try {
            Object mte = te.getClass().getMethod("getMetaTileEntity").invoke(te);
            if (mte != null) {
                String cn = mte.getClass().getName().toLowerCase(Locale.ROOT);
                return cn.contains("cable") || cn.contains("wire");
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
