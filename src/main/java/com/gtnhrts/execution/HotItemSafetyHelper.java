package com.gtnhrts.execution;

import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.Potion;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Anti-scald / anti-hot-ingot protection for GTNH 2.9.0.
 *
 * <p>Detects GregTech hot ingots ({@code ingotHot*}, {@code gt.metaitem.01} meta 12000..12999) and
 * checks whether the player has heat protection (full Hazmat / Nano / Quantum suit, Fire Resistance,
 * or GT5u {@code GTUtility.isWearingFullHeatHazmat}). When unprotected, {@link ProductionJob}
 * coordinates zero-dwell hot-ingot transfers directly into a Vacuum Freezer or safe buffer storage
 * and refuses to prefetch or leave hot ingots sitting idle in the player's inventory.</p>
 */
public final class HotItemSafetyHelper {
    private static boolean gtHazmatReflectInit;
    private static Method mIsWearingFullHeatHazmat;
    private static Method mIsWearingFullFrostHazmat;
    private static Method mGetHeatDamageFromItem;
    private static Method mProtectsAgainstHazardFully;
    private static Object enumHazardHeat;
    private static Object enumHazardFrost;
    private static Method mBaublesGetBaubles;

    /**
     * Pure-Java headless-testable heat and cryogenic frostbite protection policy.
     * <ul>
     *   <li>Trusts {@code HazardProtection.isWearingFullHeatHazmat == false} when reflection succeeds
     *       (never falling through to armor string heuristics on {@code Boolean.FALSE});</li>
     *   <li>Excludes IC2 NanoSuit ({@code "nano"}) from fallback heat-protective armor heuristics;</li>
     *   <li>Never lets {@code Potion.fireResistance} or {@code isImmuneToFire()} suppress cryogenic
     *       ({@code <= 220K}, e.g. {@code liquid_nitrogen}, {@code liquid_oxygen}, {@code liquid_helium},
     *       {@code cryotheum}) frostbite hazard protection.</li>
     * </ul>
     */
    public static final class ProtectionPolicy {
        private ProtectionPolicy() {}

        public static boolean isCryogenicTemperature(int temperatureKelvin) {
            return temperatureKelvin <= 220;
        }

        public static boolean isCryogenicFluidName(String fluidName) {
            if (fluidName == null || fluidName.isEmpty()) return false;
            String fl = fluidName.trim().toLowerCase(Locale.ROOT);
            return fl.contains("liquid_nitrogen")
                    || fl.contains("liquid_oxygen")
                    || fl.contains("liquid_helium")
                    || fl.contains("liquid_air")
                    || fl.contains("liquid_hydrogen")
                    || fl.contains("liquid_argon")
                    || fl.contains("cryotheum");
        }

        public static boolean isArmorPieceFallbackHeatProtective(String armorClassName, String armorUnlocName) {
            String cls = armorClassName != null ? armorClassName.toLowerCase(Locale.ROOT) : "";
            String unloc = armorUnlocName != null ? armorUnlocName.toLowerCase(Locale.ROOT) : "";
            // IC2 NanoSuit ("nano") does NOT protect against GTNH EBF hot ingots!
            return cls.contains("hazmat") || cls.contains("quantum") || cls.contains("gravichest")
                    || unloc.contains("hazmat") || unloc.contains("quantum")
                    || unloc.contains("scuba") || unloc.contains("rubberboots");
        }

        public static boolean isProtectedAgainstHazard(boolean creativeMode,
                                                       boolean isCryogenic,
                                                       boolean immuneToFire,
                                                       boolean hasFireResistance,
                                                       Boolean hazmatReflectResult,
                                                       int fallbackProtectedArmorPieces) {
            return isProtectedAgainstHazard(creativeMode, isCryogenic, immuneToFire, hasFireResistance,
                    hazmatReflectResult, false, fallbackProtectedArmorPieces);
        }

        public static boolean isProtectedAgainstHazard(boolean creativeMode,
                                                       boolean isCryogenic,
                                                       boolean immuneToFire,
                                                       boolean hasFireResistance,
                                                       Boolean hazmatReflectResult,
                                                       boolean hasBaubleGloveProtection,
                                                       int fallbackProtectedArmorPieces) {
            if (creativeMode) return true;
            if (isCryogenic) {
                // Fire Resistance / fire immunity NEVER protects against cryogenic (<= 220K) frostbite!
                if (hazmatReflectResult != null) {
                    return hazmatReflectResult;
                }
                return fallbackProtectedArmorPieces >= 4;
            }
            if (immuneToFire || hasFireResistance) {
                return true;
            }
            if (hazmatReflectResult != null) {
                // Trust HazardProtection.isWearingFullHeatHazmat == false without falling through to armor string heuristic!
                return hazmatReflectResult || hasBaubleGloveProtection;
            }
            return hasBaubleGloveProtection || fallbackProtectedArmorPieces >= 4;
        }
    }

    private HotItemSafetyHelper() {}

    /** Returns true if {@code stack} deals heat/scald or cryogenic frostbite damage when carried unprotected in GTNH. */
    public static boolean isHotItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        // 0. Exact GTNH 2.9.0 GTUtility.getHeatDamageFromItem(stack) != 0 (positive = heat, negative = frost!)
        initGtHazmatReflect();
        if (mGetHeatDamageFromItem != null) {
            try {
                Object dmg = mGetHeatDamageFromItem.invoke(null, stack);
                if (dmg instanceof Number && ((Number) dmg).floatValue() != 0.0f) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            int[] oreIds = OreDictionary.getOreIDs(stack);
            for (int id : oreIds) {
                String ore = OreDictionary.getOreName(id);
                if (ore != null && (ore.startsWith("ingotHot") || ore.startsWith("cellPlasma"))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}

        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase(Locale.ROOT);
        int meta = stack.getItemDamage();
        // GT5u MetaGenerated_Item_01: 12000..12999 is OrePrefixes.ingotHot; also check BartWorks/GT++ hot ingots
        if (reg.contains("gt.metaitem.01") && meta >= 12000 && meta < 13000) {
            return true;
        }
        if (reg.contains("ingothot") || reg.contains("hot_ingot") || reg.contains("hotingot")) {
            return true;
        }
        // Hot or cryogenic fluid containers (molten metals, steam, lava, liquid O2/N2/He, cryotheum -> scald/frostbite!)
        try {
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs != null && fs.amount > 0 && fs.getFluid() != null) {
                int temp = fs.getFluid().getTemperature(fs);
                if (temp >= 373 || ProtectionPolicy.isCryogenicTemperature(temp)
                        || ProtectionPolicy.isCryogenicFluidName(fs.getFluid().getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        String unloc = stack.getItem().getUnlocalizedName(stack);
        if (unloc != null) {
            String lu = unloc.toLowerCase(Locale.ROOT);
            if (lu.contains("ingothot") || lu.contains("hot_ingot") || lu.contains("hotingot")) {
                return true;
            }
        }
        String disp = stack.getDisplayName();
        return isHotDisplayName(disp);
    }

    /** Returns true if {@code key} represents a hot ingot, molten/hot fluid, molten/hot fluid cell, or frostbite-hazard item. */
    public static boolean isHotKey(ItemKey key) {
        if (key == null || key.isSmelteryFluid()) return false;
        if (key.isFluid()) {
            return isHotFluidName(key.getFluidName());
        }
        if (isCryogenicKey(key)) {
            return true;
        }
        for (String tag : key.oreTags) {
            if (tag != null && (tag.startsWith("ingotHot") || tag.startsWith("cellPlasma"))) {
                return true;
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        if (reg.contains("gt.metaitem.01") && key.meta >= 12000 && key.meta < 13000) {
            return true;
        }
        if (reg.contains("ingothot") || reg.contains("hot_ingot") || reg.contains("hotingot")) {
            return true;
        }
        if (reg.contains("#fluid=")) {
            int idx = reg.indexOf("#fluid=");
            return isHotFluidName(reg.substring(idx + 7));
        }
        return isHotDisplayName(key.displayName);
    }

    /** Returns true if {@code key} is specifically a cryogenic ({@code <= 220K}) frostbite hazard rather than heat. */
    public static boolean isCryogenicKey(ItemKey key) {
        if (key == null || key.isSmelteryFluid()) return false;
        if (key.isFluid()) {
            return isCryogenicFluidName(key.getFluidName());
        }
        String contained = extractContainedFluidName(key);
        if (contained != null) {
            return isCryogenicFluidName(contained);
        }
        for (String tag : key.oreTags) {
            if (tag != null) {
                String lt = tag.toLowerCase(Locale.ROOT);
                if (lt.contains("liquidnitrogen") || lt.contains("liquidoxygen")
                        || lt.contains("liquidhelium") || lt.contains("liquidair")
                        || lt.contains("liquidargon") || lt.contains("liquidhydrogen")
                        || lt.contains("cryotheum")) {
                    return true;
                }
            }
        }
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        if (ProtectionPolicy.isCryogenicFluidName(reg)) {
            return true;
        }
        return false;
    }

    /** Returns true if {@code stack} is specifically a cryogenic ({@code <= 220K}) frostbite hazard item/container. */
    public static boolean isCryogenicStack(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        initGtHazmatReflect();
        if (mGetHeatDamageFromItem != null) {
            try {
                Object dmg = mGetHeatDamageFromItem.invoke(null, stack);
                if (dmg instanceof Number && ((Number) dmg).floatValue() < 0.0f) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            net.minecraftforge.fluids.FluidStack fs = ItemKeyAdapter.getContainedFluid(stack);
            if (fs != null && fs.amount > 0 && fs.getFluid() != null) {
                int temp = fs.getFluid().getTemperature(fs);
                if (ProtectionPolicy.isCryogenicTemperature(temp)
                        || ProtectionPolicy.isCryogenicFluidName(fs.getFluid().getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Returns true if the given fluid registry name is cryogenic ({@code <= 220K}). */
    public static boolean isCryogenicFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        if (ProtectionPolicy.isCryogenicFluidName(fluidName)) return true;
        String fl = fluidName.trim().toLowerCase(Locale.ROOT);
        try {
            net.minecraftforge.fluids.Fluid f = net.minecraftforge.fluids.FluidRegistry.getFluid(fl);
            if (f != null && ProtectionPolicy.isCryogenicTemperature(f.getTemperature())) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Returns true if the given fluid registry name is scalding (>= 373K) or cryogenic (<= 220K). */
    public static boolean isHotFluidName(String fluidName) {
        if (fluidName == null || fluidName.isEmpty()) return false;
        String fl = fluidName.trim().toLowerCase(Locale.ROOT);
        if (fl.startsWith("molten.") || fl.contains("plasma") || fl.equals("lava") || fl.equals("steam")
                || fl.contains("superheated") || ProtectionPolicy.isCryogenicFluidName(fl)) {
            return true;
        }
        try {
            net.minecraftforge.fluids.Fluid f = net.minecraftforge.fluids.FluidRegistry.getFluid(fl);
            if (f != null) {
                int temp = f.getTemperature();
                if (temp >= 373 || ProtectionPolicy.isCryogenicTemperature(temp)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isHotDisplayName(String disp) {
        if (disp == null || disp.isEmpty()) return false;
        String ld = disp.toLowerCase(Locale.ROOT);
        if ((ld.startsWith("hot ") || ld.contains(" hot ")) && ld.contains("ingot")) {
            return true;
        }
        return (disp.startsWith("热") || disp.contains("炽热")) && disp.contains("锭");
    }

    /**
     * Hazard-aware player protection check: routes cryogenic ({@code <= 220K}) items/fluids to frost-hazmat
     * protection (so {@code Potion.fireResistance} / {@code isImmuneToFire()} never suppresses frostbite protection!)
     * and heat hazards to {@link #isPlayerHeatProtected(EntityPlayer)}.
     */
    public static boolean isPlayerProtectedAgainst(EntityPlayer player, ItemKey key) {
        if (player == null) return false;
        if (key == null || !isHotKey(key)) return true;
        if (isCryogenicKey(key)) {
            return isPlayerFrostProtected(player);
        }
        return isPlayerHeatProtected(player);
    }

    /** Overload checking exact {@link ItemStack} hazard type (cryogenic vs heat). */
    public static boolean isPlayerProtectedAgainst(EntityPlayer player, ItemStack stack) {
        if (player == null) return false;
        if (stack == null || !isHotItem(stack)) return true;
        if (isCryogenicStack(stack)) {
            return isPlayerFrostProtected(player);
        }
        return isPlayerHeatProtected(player);
    }

    /** Returns true if {@code player} is currently immune to GTNH cryogenic frostbite damage. */
    public static boolean isPlayerFrostProtected(EntityPlayer player) {
        if (player == null) return false;
        boolean creative = player.capabilities != null && player.capabilities.isCreativeMode;
        if (creative) return true;

        initGtHazmatReflect();
        Boolean frostHazmat = null;
        if (mIsWearingFullFrostHazmat != null) {
            try {
                Object res = mIsWearingFullFrostHazmat.invoke(null, player);
                if (res instanceof Boolean) {
                    frostHazmat = (Boolean) res;
                }
            } catch (Throwable ignored) {}
        }
        if (frostHazmat != null) {
            return ProtectionPolicy.isProtectedAgainstHazard(false, true, false, false, frostHazmat, 0);
        }
        int protectedPieces = countFallbackProtectiveArmorPieces(player, enumHazardFrost);
        return ProtectionPolicy.isProtectedAgainstHazard(false, true, false, false, null, protectedPieces);
    }

    /** Returns true if {@code player} is currently immune to GTNH hot-ingot scald damage. */
    public static boolean isPlayerHeatProtected(EntityPlayer player) {
        if (player == null) return false;
        boolean creative = player.capabilities != null && player.capabilities.isCreativeMode;
        if (creative) return true;
        boolean fireImmune = player.isImmuneToFire();
        boolean fireRes = false;
        try {
            fireRes = player.isPotionActive(Potion.fireResistance);
        } catch (Throwable ignored) {}
        if (fireImmune || fireRes) {
            return true;
        }

        initGtHazmatReflect();
        Boolean heatHazmat = null;
        if (mIsWearingFullHeatHazmat != null) {
            try {
                Object res = mIsWearingFullHeatHazmat.invoke(null, player);
                if (res instanceof Boolean) {
                    heatHazmat = (Boolean) res;
                }
            } catch (Throwable ignored) {}
        }
        boolean baubleGloves = isWearingHeatProofGlovesInBaubles(player);
        if (heatHazmat != null) {
            // Trust HazardProtection.isWearingFullHeatHazmat (both TRUE and FALSE) without falling through to armor string heuristic!
            return ProtectionPolicy.isProtectedAgainstHazard(
                    false, false, false, false, heatHazmat, baubleGloves, 0);
        }

        int protectedPieces = countFallbackProtectiveArmorPieces(player, enumHazardHeat);
        return ProtectionPolicy.isProtectedAgainstHazard(
                false, false, false, false, null, baubleGloves, protectedPieces);
    }

    private static int countFallbackProtectiveArmorPieces(EntityPlayer player, Object enumHazard) {
        if (player == null || player.inventory == null || player.inventory.armorInventory == null) {
            return 0;
        }
        int protectedPieces = 0;
        for (ItemStack armor : player.inventory.armorInventory) {
            if (armor == null || armor.getItem() == null) continue;
            if (isSingleItemFullHazardProtection(player, armor, enumHazard)) {
                return 4;
            }
            String cls = armor.getItem().getClass().getName();
            String unloc = armor.getUnlocalizedName();
            if (ProtectionPolicy.isArmorPieceFallbackHeatProtective(cls, unloc)) {
                protectedPieces++;
            }
        }
        return protectedPieces;
    }

    private static boolean isWearingHeatProofGlovesInBaubles(EntityPlayer player) {
        if (player == null) return false;
        // 1. Baubles / Baubles Expanded slots (GTNH 2.9.0 Heat-Proof Gloves / Insulated Gloves / Rings)
        if (mBaublesGetBaubles != null) {
            try {
                Object invObj = mBaublesGetBaubles.invoke(null, player);
                if (invObj instanceof net.minecraft.inventory.IInventory) {
                    net.minecraft.inventory.IInventory inv = (net.minecraft.inventory.IInventory) invObj;
                    for (int i = 0; i < inv.getSizeInventory(); i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st == null || st.getItem() == null) continue;
                        if (isSingleItemFullHazardProtection(player, st, enumHazardHeat) || isHeatGloveItem(st)) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        // 2. Tinkers' Construct Glove accessory slot (TPlayerStats.armor slot 1)
        try {
            Class<?> clsStats = Class.forName("tconstruct.armor.player.TPlayerStats");
            Method mGet = clsStats.getMethod("get", EntityPlayer.class);
            Object stats = mGet.invoke(null, player);
            if (stats != null) {
                java.lang.reflect.Field fArmor = clsStats.getField("armor");
                Object armorInv = fArmor.get(stats);
                if (armorInv instanceof net.minecraft.inventory.IInventory) {
                    net.minecraft.inventory.IInventory inv = (net.minecraft.inventory.IInventory) armorInv;
                    for (int i = 0; i < inv.getSizeInventory(); i++) {
                        ItemStack st = inv.getStackInSlot(i);
                        if (st != null && (isSingleItemFullHazardProtection(player, st, enumHazardHeat) || isHeatGloveItem(st))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isSingleItemFullHazardProtection(EntityPlayer player, ItemStack stack, Object enumHazard) {
        if (stack == null || stack.getItem() == null || enumHazard == null) return false;
        if (mProtectsAgainstHazardFully != null) {
            try {
                Object res = mProtectsAgainstHazardFully.invoke(null, player, stack, enumHazard);
                if (Boolean.TRUE.equals(res)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean isHeatGloveItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        String reg = String.valueOf(Item.itemRegistry.getNameForObject(stack.getItem())).toLowerCase(Locale.ROOT);
        String unloc = stack.getItem().getUnlocalizedName(stack);
        String lu = unloc != null ? unloc.toLowerCase(Locale.ROOT) : "";
        String disp = stack.getDisplayName() != null ? stack.getDisplayName().toLowerCase(Locale.ROOT) : "";
        boolean isGlove = reg.contains("glove") || lu.contains("glove") || disp.contains("glove") || disp.contains("手套");
        if (!isGlove) return false;
        // GTNH Insulated / Asbestos / Hazmat / Heat / Thermal / Rubber / Leather-insulated Gloves
        return reg.contains("heat") || reg.contains("hazmat") || reg.contains("asbestos") || reg.contains("insulat")
                || reg.contains("thermal") || reg.contains("fire") || reg.contains("gtnh") || reg.contains("dreamcraft")
                || lu.contains("heat") || lu.contains("hazmat") || lu.contains("asbestos") || lu.contains("insulat")
                || lu.contains("thermal") || lu.contains("fire")
                || disp.contains("heat") || disp.contains("insulat") || disp.contains("asbestos") || disp.contains("hazmat")
                || disp.contains("防烫") || disp.contains("隔热") || disp.contains("石棉") || disp.contains("耐热") || disp.contains("绝缘");
    }

    /** Returns the first hot ItemKey currently sitting in the player's main inventory, or null if none. */
    public static ItemKey findHotItemInInventory(Minecraft mc) {
        java.util.List<ItemKey> all = findAllHotItemsInInventory(mc);
        return all.isEmpty() ? null : all.get(0);
    }

    /** Returns all distinct hot ItemKeys currently sitting in the player's main inventory. */
    public static java.util.List<ItemKey> findAllHotItemsInInventory(Minecraft mc) {
        java.util.List<ItemKey> out = new java.util.ArrayList<>();
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return out;
        java.util.Set<ItemKey> seen = new java.util.LinkedHashSet<>();
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && st.stackSize > 0 && isHotItem(st)) {
                ItemKey k = ItemKeyAdapter.fromStack(st);
                if (k != null && seen.add(k)) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    /** Returns true if the given planned stage is a Vacuum Freezer cooling step. */
    public static boolean isVacuumFreezerStage(ProductionPlan.PlannedStage stage) {
        if (stage == null || stage.recipe == null || stage.recipe.machineId == null) return false;
        String mid = stage.recipe.machineId.toLowerCase(Locale.ROOT);
        return mid.contains("vacuumfreezer") || mid.contains("vacuum_freezer");
    }

    /**
     * Extracts the lowercase contained fluid name from a fluid-bearing cell/bucket {@link ItemKey}
     * (e.g. {@code "IC2:itemFluidCell#fluid=molten.tin"} -&gt; {@code "molten.tin"}), or {@code null} if none.
     */
    public static String extractContainedFluidName(ItemKey key) {
        if (key == null || key.registryId == null) return null;
        int idx = key.registryId.indexOf("#fluid=");
        if (idx < 0) return null;
        String fn = key.registryId.substring(idx + 7).trim();
        return fn.isEmpty() ? null : fn.toLowerCase(Locale.ROOT);
    }

    /**
     * Bug #94: Checks whether a carried hot item or hot fluid cell (e.g. {@code IC2:itemFluidCell#fluid=molten.tin})
     * directly satisfies a planned stage input (either solid {@code ingotHot*} or fluid {@code fluid:molten.tin}),
     * preventing fetch-then-offload infinite loops when delivering molten metals to an Assembler / Solidifier!
     */
    public static boolean hotItemMatchesInput(ItemKey carriedHot, ItemKey stageInput) {
        if (carriedHot == null || stageInput == null) return false;
        if (stageInput.matches(carriedHot) || carriedHot.matches(stageInput)) {
            return true;
        }
        if (stageInput.isFluid()) {
            String carriedFluid = extractContainedFluidName(carriedHot);
            String reqFluid = stageInput.getFluidName();
            return carriedFluid != null && reqFluid != null && carriedFluid.equalsIgnoreCase(reqFluid);
        }
        if (carriedHot.isFluid()) {
            String reqFluid = extractContainedFluidName(stageInput);
            String carriedFluid = carriedHot.getFluidName();
            return carriedFluid != null && reqFluid != null && carriedFluid.equalsIgnoreCase(reqFluid);
        }
        return false;
    }

    /** Returns true if any input of {@code stage} is a hot item. */
    public static boolean stageConsumesHotItem(ProductionPlan.PlannedStage stage) {
        if (stage == null) return false;
        for (ItemKey k : stage.consumedInputs.keySet()) {
            if (isHotKey(k)) return true;
        }
        return false;
    }

    /** Returns true if the primary output of {@code stage} is a hot item. */
    public static boolean stageProducesHotItem(ProductionPlan.PlannedStage stage) {
        return stage != null && stage.recipe != null && isHotKey(stage.recipe.primaryOutput);
    }

    /**
     * Batch Fix #44 (Zero-Dwell Anti-Scald): When the player lacks heat protection and a fetch list
     * mixes non-hot inputs (e.g. Quantum Eyes, empty UFCs, tools) with hot items / molten fluid cells,
     * strictly defer ALL hot items until every non-hot input is already in inventory!
     * Returns only the non-hot entries when both exist; returns the original map when protected or homogeneous.
     */
    public static java.util.Map<ItemKey, Integer> filterDeferredHotDeficits(
            java.util.Map<ItemKey, Integer> mandatoryDeficits, boolean playerHeatProtected) {
        if (playerHeatProtected || mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
            return mandatoryDeficits;
        }
        java.util.Map<ItemKey, Integer> nonHot = new java.util.LinkedHashMap<>();
        boolean hasHot = false;
        for (java.util.Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (isHotKey(e.getKey())) {
                hasHot = true;
            } else {
                nonHot.put(e.getKey(), e.getValue());
            }
        }
        return (hasHot && !nonHot.isEmpty()) ? nonHot : mandatoryDeficits;
    }

    /** Per-item hazard-aware overload honoring cryogenic vs heat protection separately. */
    public static java.util.Map<ItemKey, Integer> filterDeferredHotDeficits(
            java.util.Map<ItemKey, Integer> mandatoryDeficits, EntityPlayer player) {
        if (mandatoryDeficits == null || mandatoryDeficits.isEmpty()) {
            return mandatoryDeficits;
        }
        java.util.Map<ItemKey, Integer> safeNow = new java.util.LinkedHashMap<>();
        boolean hasUnprotectedHazard = false;
        for (java.util.Map.Entry<ItemKey, Integer> e : mandatoryDeficits.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (isHotKey(k) && !isPlayerProtectedAgainst(player, k)) {
                hasUnprotectedHazard = true;
            } else {
                safeNow.put(k, e.getValue());
            }
        }
        return (hasUnprotectedHazard && !safeNow.isEmpty()) ? safeNow : mandatoryDeficits;
    }

    /** Returns true if {@code map} contains any hot item or hot/cryogenic fluid key. */
    public static boolean containsAnyHotKey(java.util.Map<ItemKey, Integer> map) {
        if (map == null || map.isEmpty()) return false;
        for (java.util.Map.Entry<ItemKey, Integer> e : map.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0 && isHotKey(e.getKey())) {
                return true;
            }
        }
        return false;
    }

    private static void initGtHazmatReflect() {
        if (gtHazmatReflectInit) return;
        gtHazmatReflectInit = true;
        // GTNH 2.9.0 moved full hazard protection to gregtech.api.hazards.HazardProtection!
        try {
            Class<?> clsHp = Class.forName("gregtech.api.hazards.HazardProtection");
            for (Method m : clsHp.getMethods()) {
                if ("isWearingFullHeatHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullHeatHazmat = m;
                } else if ("isWearingFullFrostHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullFrostHazmat = m;
                } else if ("protectsAgainstHazardFully".equals(m.getName()) && m.getParameterTypes().length == 3) {
                    mProtectsAgainstHazardFully = m;
                }
            }
            Class<?> clsHaz = Class.forName("gregtech.api.hazards.Hazard");
            Object[] consts = clsHaz.getEnumConstants();
            if (consts != null) {
                for (Object c : consts) {
                    String name = String.valueOf(c);
                    if ("HEAT".equals(name)) {
                        enumHazardHeat = c;
                    } else if ("FROST".equals(name)) {
                        enumHazardFrost = c;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> clsUtil = Class.forName("gregtech.api.util.GTUtility");
            for (Method m : clsUtil.getMethods()) {
                if (mIsWearingFullHeatHazmat == null
                        && "isWearingFullHeatHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullHeatHazmat = m;
                } else if (mIsWearingFullFrostHazmat == null
                        && "isWearingFullFrostHazmat".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mIsWearingFullFrostHazmat = m;
                } else if ("getHeatDamageFromItem".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    mGetHeatDamageFromItem = m;
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> clsBaubles = Class.forName("baubles.api.BaublesApi");
            mBaublesGetBaubles = clsBaubles.getMethod("getBaubles", EntityPlayer.class);
        } catch (Throwable ignored) {}
    }
}
