package com.gtnhrts.baritone.world;

import com.gtnhrts.baritone.pathing.MobilityMath;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoor;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockWall;
import net.minecraft.block.material.Material;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Inspects GTNH 2.9.0 player equipment &amp; world mobility blocks for Baritone pathfinding (Item 7):
 * <ul>
 *   <li>OpenBlocks Elevators ({@code BlockElevator} / {@code BlockElevatorRotating});</li>
 *   <li>Adventure Backpack Helicopter Pack (worn in {@code Wearing.getWearingCopter}, checking status &amp; fuel);</li>
 *   <li>GraviSuite Advanced Jetpack / Advanced NanoChestPlate / GraviChestPlate (checking {@code isFlyActive} &amp; EU);</li>
 *   <li>IC2 QuantumSuit (Chestplate jetpack, Leggings high-speed sprint, Boots fall-immunity &amp; jump boost);</li>
 *   <li>IC2 NanoSuit (accurate non-flight &amp; non-step-assist profile);</li>
 *   <li>Boots of the Traveller / Long Fall Boots / Draconic / Thaumostatic Harness / Angel Ring.</li>
 * </ul>
 */
public final class GtnhMobilityInspector {
    private static volatile boolean abReflectionChecked;
    private static volatile Method abGetWearingCopterMethod;
    private static volatile Method abGetWearingJetpackMethod;

    private static final class CachedItemDesc {
        final String baseUnloc;
        final String lowerPrefix;

        CachedItemDesc(String baseUnloc, String lowerPrefix) {
            this.baseUnloc = baseUnloc;
            this.lowerPrefix = lowerPrefix;
        }
    }

    private static final class CachedMobilitySnapshot {
        final WeakReference<EntityPlayerSP> playerRef;
        final int tickExisted;
        final boolean inWater;
        final boolean allowFlyCap;
        final Item bootsItem;
        final Item legsItem;
        final Item chestItem;
        final MobilityProfile profile;

        CachedMobilitySnapshot(EntityPlayerSP player, boolean inWater, boolean allowFlyCap,
                               Item bootsItem, Item legsItem, Item chestItem,
                               MobilityProfile profile) {
            this.playerRef = new WeakReference<>(player);
            this.tickExisted = player.ticksExisted;
            this.inWater = inWater;
            this.allowFlyCap = allowFlyCap;
            this.bootsItem = bootsItem;
            this.legsItem = legsItem;
            this.chestItem = chestItem;
            this.profile = profile;
        }
    }

    private static final ConcurrentHashMap<Item, CachedItemDesc> ITEM_DESC_CACHE = new ConcurrentHashMap<>(128);
    private static volatile CachedMobilitySnapshot cachedSnapshot;

    public static final class MobilityProfile {
        public final boolean canFlyOrJetpack;
        public final boolean canCreativeFly;
        public final boolean canJetpackFly;
        public final boolean isCopterPack;
        public final boolean isHoverMode;
        public final boolean hasStepAssist;
        public final boolean hasFallImmunity;
        public final boolean hasSpeedLeggings;
        public final boolean hasHighSpeed;
        public final boolean hasHighJumpBoots;
        public final double speedMultiplier;
        public final int maxSafeFallHeight;

        public MobilityProfile(boolean canFlyOrJetpack, boolean hasStepAssist,
                               boolean hasFallImmunity, double speedMultiplier) {
            this(canFlyOrJetpack, canFlyOrJetpack, false, false, false,
                    hasStepAssist, hasFallImmunity, false, false, speedMultiplier);
        }

        public MobilityProfile(boolean canFlyOrJetpack, boolean canCreativeFly, boolean canJetpackFly,
                               boolean isCopterPack, boolean isHoverMode,
                               boolean hasStepAssist, boolean hasFallImmunity,
                               boolean hasSpeedLeggings, boolean hasHighJumpBoots,
                               double speedMultiplier) {
            this.canFlyOrJetpack = canFlyOrJetpack;
            this.canCreativeFly = canCreativeFly;
            this.canJetpackFly = canJetpackFly;
            this.isCopterPack = isCopterPack;
            this.isHoverMode = isHoverMode;
            this.hasStepAssist = hasStepAssist;
            this.hasFallImmunity = hasFallImmunity;
            this.hasSpeedLeggings = hasSpeedLeggings;
            this.hasHighJumpBoots = hasHighJumpBoots;
            this.speedMultiplier = Math.max(0.5D, Math.min(4.0D, speedMultiplier));
            this.hasHighSpeed = hasSpeedLeggings || this.speedMultiplier >= 1.50D;
            this.maxSafeFallHeight = (hasFallImmunity || canFlyOrJetpack) ? 40 : 3;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT,
                    "Mobility[fly=%s(creative=%s,jetpack=%s,copter=%s,hover=%s), step=%s, fallImm=%s, hiSpeed=%s(legs=%s), hiJump=%s, speed=%.2f]",
                    canFlyOrJetpack, canCreativeFly, canJetpackFly, isCopterPack, isHoverMode,
                    hasStepAssist, hasFallImmunity, hasHighSpeed, hasSpeedLeggings, hasHighJumpBoots, speedMultiplier);
        }
    }

    private GtnhMobilityInspector() {}

    public static MobilityProfile inspect(EntityPlayerSP player) {
        if (player == null) {
            return new MobilityProfile(false, false, false, false, false, false, false, false, false, 1.0D);
        }
        boolean allowFlyCap = player.capabilities != null
                && (player.capabilities.allowFlying || player.capabilities.isFlying);
        boolean inWater = player.isInWater();
        Item bootsItem = null;
        Item legsItem = null;
        Item chestItem = null;
        if (player.inventory != null && player.inventory.armorInventory != null) {
            ItemStack b0 = player.inventory.armorInventory[0];
            ItemStack l1 = player.inventory.armorInventory[1];
            ItemStack c2 = player.inventory.armorInventory[2];
            bootsItem = b0 != null ? b0.getItem() : null;
            legsItem = l1 != null ? l1.getItem() : null;
            chestItem = c2 != null ? c2.getItem() : null;
        }

        CachedMobilitySnapshot snap = cachedSnapshot;
        if (snap != null
                && snap.playerRef.get() == player
                && player.ticksExisted >= snap.tickExisted
                && (player.ticksExisted - snap.tickExisted) < 4
                && snap.inWater == inWater
                && snap.allowFlyCap == allowFlyCap
                && snap.bootsItem == bootsItem
                && snap.legsItem == legsItem
                && snap.chestItem == chestItem) {
            return snap.profile;
        }

        boolean creativeFly = allowFlyCap;
        boolean jetpackFly = false;
        boolean copterPack = false;
        boolean hoverMode = false;
        boolean stepAssist = player.stepHeight >= 1.0F;
        boolean fallImmune = creativeFly || (player.capabilities != null && player.capabilities.disableDamage);
        boolean speedLeggings = false;
        boolean highJumpBoots = false;
        double speedMult = 1.0D;

        if (player.capabilities != null && player.capabilities.getWalkSpeed() > 0.105F) {
            speedMult = Math.max(speedMult, player.capabilities.getWalkSpeed() / 0.1F);
        }
        // Universal attribute speed check: captures EnderIO DarkSteel, Botania TravelBelt, Draconic/Infinity,
        // ThaumicBoots, Tinkers' Traveller's Gear, KAMI, and Speed potions automatically!
        try {
            net.minecraft.entity.ai.attributes.IAttributeInstance moveAttr =
                    player.getEntityAttribute(net.minecraft.entity.SharedMonsterAttributes.movementSpeed);
            if (moveAttr != null && moveAttr.getAttributeValue() > 0.105D) {
                speedMult = Math.max(speedMult, moveAttr.getAttributeValue() / 0.1D);
            }
        } catch (Throwable ignored) {}

        // 1. Adventure Backpack wearables (stored in ExtendedPlayer wearable slot, NOT armorInventory[2]!):
        //    both Helicopter Pack (CopterPack) and Coal/Steam Jetpack (CoalJetpack)
        ItemStack wearingCopter = getAdventureBackpackWearable(player, true);
        if (wearingCopter != null && !inWater) {
            CopterState cs = inspectCopterStack(wearingCopter);
            if (cs.active && cs.fuelAmount > 0) {
                jetpackFly = true;
                copterPack = true;
                hoverMode = cs.hoverMode;
                fallImmune = true;
            }
        }
        ItemStack wearingCoalJetpack = getAdventureBackpackWearable(player, false);
        if (wearingCoalJetpack != null && !inWater) {
            CopterState js = inspectCoalJetpackStack(wearingCoalJetpack);
            if (js.active && js.fuelAmount > 0) {
                jetpackFly = true;
                fallImmune = true;
            }
        }

        // 2. Standard Armor Slots (Chestplate, Leggings, Boots)
        boolean isCreativeMode = player.capabilities != null && player.capabilities.isCreativeMode;
        if (player.inventory != null && player.inventory.armorInventory != null) {
            ItemStack chest = player.inventory.armorInventory[2];
            if (chest != null && chest.getItem() != null) {
                MobilityMath.ChestFlightState cfs = inspectChestplateFlight(chest, inWater, isCreativeMode, allowFlyCap);
                if (cfs.canFly) {
                    if (cfs.creativeLike) {
                        creativeFly = true;
                    } else {
                        jetpackFly = true;
                    }
                    copterPack = copterPack || cfs.isCopter;
                    hoverMode = hoverMode || cfs.hoverMode;
                    fallImmune = true;
                }
            }

            // Leggings (slot 1): Quantum Leggings sprint boost (requires EU charge!)
            ItemStack legs = player.inventory.armorInventory[1];
            if (isSpeedLeggings(legs) && hasUsableElectricChargeOrNonElectric(legs, isCreativeMode)) {
                speedLeggings = true;
                speedMult = Math.max(speedMult, 2.2D);
            }

            // Boots (slot 0): Quantum Boots, Boots of the Traveller, Long Fall Boots, Slime Boots
            ItemStack boots = player.inventory.armorInventory[0];
            if (boots != null && boots.getItem() != null) {
                boolean powered = hasUsableElectricChargeOrNonElectric(boots, isCreativeMode);
                if (powered && isStepAssistBoots(boots)) {
                    stepAssist = true;
                    speedMult = Math.max(speedMult, 1.35D);
                }
                if (powered && isFallImmuneBoots(boots)) {
                    fallImmune = true;
                }
                if (powered && isQuantumBoots(boots)) {
                    highJumpBoots = true;
                }
            }
        }

        boolean canFly = creativeFly || jetpackFly;
        MobilityProfile profile = new MobilityProfile(canFly, creativeFly, jetpackFly, copterPack, hoverMode,
                stepAssist, fallImmune, speedLeggings, highJumpBoots, speedMult);
        cachedSnapshot = new CachedMobilitySnapshot(player, inWater, allowFlyCap, bootsItem, legsItem, chestItem, profile);
        return profile;
    }

    public static final class CopterState {
        public final boolean active;
        public final boolean hoverMode;
        public final int fuelAmount;

        public CopterState(boolean active, boolean hoverMode, int fuelAmount) {
            this.active = active;
            this.hoverMode = hoverMode;
            this.fuelAmount = fuelAmount;
        }
    }

    private static MobilityMath.ChestFlightState inspectChestplateFlight(ItemStack stack,
                                                                         boolean inWater,
                                                                         boolean creativeMode,
                                                                         boolean allowFlying) {
        String combined = describeItem(stack);
        NBTTagCompound tag = stack.getTagCompound();
        boolean hasNbt = tag != null;
        boolean isFlyActive = hasNbt && tag.getBoolean("isFlyActive");
        boolean isHoverActive = hasNbt && tag.getBoolean("isHoverActive");
        boolean ic2Jetpack = hasNbt && tag.getBoolean("jetpack");
        boolean ic2Hover = hasNbt && tag.getBoolean("hoverMode");
        double charge = readElectricCharge(stack);
        CopterState cs = inspectCopterStack(stack);
        int copterStatus = cs.active ? (cs.hoverMode ? 2 : 1) : 0;
        return MobilityMath.classifyFlightDescriptor(
                combined, hasNbt, isFlyActive, isHoverActive,
                ic2Jetpack, ic2Hover, copterStatus, cs.fuelAmount, charge, inWater, creativeMode, allowFlying);
    }

    private static CopterState inspectCopterStack(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) {
            return new CopterState(false, false, 0);
        }
        NBTTagCompound root = stack.getTagCompound();
        NBTTagCompound wearable = root.hasKey("wearableData") ? root.getCompoundTag("wearableData") : root;
        byte status = wearable.getByte("status");
        int fuel = 0;
        if (wearable.hasKey("fuelTank")) {
            NBTTagCompound tank = wearable.getCompoundTag("fuelTank");
            fuel = tank.getInteger("Amount");
        } else if (root.hasKey("Fluid", 10)) {
            fuel = root.getCompoundTag("Fluid").getInteger("Amount");
        }
        return new CopterState(status != 0, status == 2, fuel);
    }

    private static CopterState inspectCoalJetpackStack(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) {
            return new CopterState(false, false, 0);
        }
        NBTTagCompound root = stack.getTagCompound();
        NBTTagCompound wearable = root.hasKey("wearableData") ? root.getCompoundTag("wearableData") : root;
        boolean status = wearable.getBoolean("status");
        int steam = 0;
        if (wearable.hasKey("steamTank")) {
            steam = wearable.getCompoundTag("steamTank").getInteger("Amount");
        }
        return new CopterState(status, false, steam);
    }

    private static ItemStack getAdventureBackpackWearable(EntityPlayer player, boolean copter) {
        if (player == null) return null;
        if (!abReflectionChecked) {
            abReflectionChecked = true;
            try {
                Class<?> wearingCls = Class.forName("com.darkona.adventurebackpack.util.Wearing");
                abGetWearingCopterMethod = wearingCls.getMethod("getWearingCopter", EntityPlayer.class);
                abGetWearingJetpackMethod = wearingCls.getMethod("getWearingJetpack", EntityPlayer.class);
            } catch (Throwable ignored) {
                abGetWearingCopterMethod = null;
                abGetWearingJetpackMethod = null;
            }
        }
        Method m = copter ? abGetWearingCopterMethod : abGetWearingJetpackMethod;
        if (m == null) return null;
        try {
            Object res = m.invoke(null, player);
            return (res instanceof ItemStack) ? (ItemStack) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double readElectricCharge(ItemStack stack) {
        if (stack == null || !stack.hasTagCompound()) return 0.0D;
        NBTTagCompound tag = stack.getTagCompound();
        double d = tag.getDouble("charge");
        double i = tag.getInteger("charge");
        double e = tag.getFloat("electricity"); // GalaxySpace / Galacticraft electric armor
        double rf = tag.getInteger("Energy");   // Draconic / EnderIO / SimplyJetpacks RF armor
        return Math.max(Math.max(d, i), Math.max(e, rf));
    }

    private static boolean hasUsableElectricChargeOrNonElectric(ItemStack stack, boolean creativeMode) {
        if (creativeMode || stack == null || stack.getItem() == null) return true;
        String desc = describeItem(stack);
        boolean electric = desc.contains("ic2") || desc.contains("gravisuite")
                || desc.contains("quantum") || desc.contains("nano") || desc.contains("electric");
        if (!electric) return true;
        return readElectricCharge(stack) >= 200.0D;
    }

    public static boolean isFlightChestplate(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String combined = describeItem(stack);
        if (combined.contains("emt.item.armor.wings") || combined.contains("featherwing")
                || combined.contains("thaumiumreinforcedwing") || combined.contains("nanowing")
                || combined.contains("quantumwing")) {
            return false;
        }
        return combined.contains("jetpack")
                || combined.contains("spacesuitjetplate")
                || combined.contains("spacesuit_jetplate")
                || combined.contains("copter")
                || combined.contains("helicopter")
                || combined.contains("gravichest")
                || combined.contains("gravi_chest")
                || combined.contains("advjetpack")
                || combined.contains("advnano")
                || combined.contains("nanochest")
                || (combined.contains("quantum") && (combined.contains("chest") || combined.contains("body")))
                || combined.contains("hoverharness")
                || combined.contains("thaumostatic")
                || combined.contains("angelring")
                || combined.contains("wings");
    }

    public static boolean isSpeedLeggings(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String combined = describeItem(stack);
        return combined.contains("quantum")
                || combined.contains("ichorcloth")
                || combined.contains("draconic")
                || combined.contains("wyvern")
                || combined.contains("infinity")
                || combined.contains("darksteel")
                || combined.contains("endsteel");
    }

    public static boolean isQuantumBoots(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String combined = describeItem(stack);
        return (combined.contains("quantum") && combined.contains("boot"))
                || combined.contains("pistonboots")
                || combined.contains("darksteel")
                || combined.contains("endsteel")
                || combined.contains("thaumicboots");
    }

    public static boolean isStepAssistBoots(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String combined = describeItem(stack);
        // NOTE: Base IC2 NanoBoots & QuantumBoots do NOT grant vanilla stepHeight >= 1.0F by default!
        // Runtime player.stepHeight >= 1.0F is already checked directly in inspect().
        return combined.contains("traveller")
                || combined.contains("traveler")
                || combined.contains("pistonboots")
                || combined.contains("bootsof")
                || combined.contains("thaumicboots")
                || combined.contains("draconic")
                || combined.contains("wyvern")
                || combined.contains("infinity")
                || combined.contains("gemboots");
    }

    public static boolean isFallImmuneBoots(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String combined = describeItem(stack);
        if (combined.contains("quantum")
                || combined.contains("longfall")
                || combined.contains("slimeboots")
                || combined.contains("meteorboots")
                || combined.contains("comet")
                || combined.contains("thaumicboots")
                || combined.contains("draconic")
                || combined.contains("wyvern")
                || combined.contains("infinity")
                || combined.contains("gemboots")) {
            return true;
        }
        try {
            return EnchantmentHelper.getEnchantmentLevel(Enchantment.featherFalling.effectId, stack) >= 4;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Returns true if {@code block} is an OpenBlocks Elevator (standard or rotating). */
    public static boolean isElevatorBlock(Block block) {
        if (block == null) return false;
        String cls = block.getClass().getName().toLowerCase(Locale.ROOT);
        if (cls.contains("blockelevator") || cls.contains("openblocks.common.block.blockelevator")) {
            return true;
        }
        String unloc = block.getUnlocalizedName();
        return unloc != null && unloc.toLowerCase(Locale.ROOT).contains("openblocks.elevator");
    }

    /**
     * Scans vertically from an elevator at {@code (x, elevY, z)} for a matching-color elevator within OpenBlocks'
     * 20-block range, enforcing {@code <= 4} intervening solid blocks and passable headspace at {@code ty + 1} &amp; {@code ty + 2}.
     */
    public static int findMatchingElevatorY(World world, int x, int elevY, int z, boolean up) {
        if (world == null) return -1;
        return MobilityMath.findMatchingElevatorY(elevY, up, new MobilityMath.ElevatorColumnView() {
            @Override
            public boolean isElevator(int y) {
                return isElevatorBlock(world.getBlock(x, y, z));
            }

            @Override
            public int getMeta(int y) {
                return world.getBlockMetadata(x, y, z);
            }

            @Override
            public boolean isPassableHeadspace(int y) {
                return isPassableElevatorSpace(world, x, y, z);
            }

            @Override
            public boolean isSolidObstruction(int y) {
                Block b = world.getBlock(x, y, z);
                return b != null && b != Blocks.air && b.getMaterial() != null && b.getMaterial().blocksMovement();
            }
        });
    }

    private static boolean isPassableElevatorSpace(World world, int x, int y, int z) {
        if (y < 0 || y >= 256 || !world.blockExists(x, y, z)) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air) return true;
        Material m = b.getMaterial();
        if (m == Material.lava || m == Material.fire || m == Material.portal
                || b == Blocks.cactus || b == Blocks.web) {
            return false;
        }
        if (b instanceof BlockFence || b instanceof BlockWall) return false;
        if (b instanceof BlockFenceGate) return true;
        if (b instanceof BlockDoor) {
            return b != Blocks.iron_door && m != Material.iron;
        }
        if (m == Material.carpet || b == Blocks.snow_layer) {
            return world.getBlockMetadata(x, y, z) <= 2;
        }
        return m == null || !m.blocksMovement();
    }

    private static String describeItem(ItemStack stack) {
        Item item = stack.getItem();
        if (item == null) return "";
        CachedItemDesc cached = ITEM_DESC_CACHE.computeIfAbsent(item, it -> {
            String cls = it.getClass().getName();
            String reg = String.valueOf(Item.itemRegistry.getNameForObject(it));
            String baseUnloc = null;
            try {
                baseUnloc = it.getUnlocalizedName();
            } catch (Throwable ignored) {}
            String lower = (cls + " " + reg + " " + (baseUnloc != null ? baseUnloc : "")).toLowerCase(Locale.ROOT);
            return new CachedItemDesc(baseUnloc, lower);
        });
        String stackUnloc = null;
        try {
            stackUnloc = item.getUnlocalizedName(stack);
        } catch (Throwable ignored) {}
        if (stackUnloc == null || stackUnloc.isEmpty() || Objects.equals(stackUnloc, cached.baseUnloc)) {
            return cached.lowerPrefix;
        }
        return cached.lowerPrefix + " " + stackUnloc.toLowerCase(Locale.ROOT);
    }
}
