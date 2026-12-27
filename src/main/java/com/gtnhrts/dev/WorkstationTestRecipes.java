package com.gtnhrts.dev;

import cpw.mods.fml.common.Loader;
import gregtech.api.GregTechAPI;
import gregtech.api.enums.GTValues;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.Mods;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.enums.TierEU;
import gregtech.api.recipe.RecipeMaps;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.api.util.GTRecipe;
import gregtech.api.util.GTRecipeConstants;
import gregtech.api.util.GTUtility;
import net.minecraft.launchwrapper.Launch;

/** 仅供精简开发客户端的 workstation_order_e2e 场景。完整整合包使用自身的配方表。 */
final class WorkstationTestRecipes {
    private WorkstationTestRecipes() {}

    static void prepare() {
        if (Boolean.getBoolean("gtnhrts.e2e") && Boolean.TRUE.equals(Launch.blackboard.get("fml.deobfuscatedEnvironment"))
                && !Loader.isModLoaded("dreamcraft")) {
            GregTechAPI.sAfterGTPostload.add(WorkstationTestRecipes::register);
        }
    }

    private static void register() {
        // 缺暮色森林时三条护符升级只剩电路 4 和空产物，抢先匹配所有电路 4 配方。
        if (!Mods.TwilightForest.isModLoaded()) {
            var placeholders = RecipeMaps.assemblerRecipes.getAllRecipes().stream()
                    .filter(WorkstationTestRecipes::missingCharm).toList();
            if (placeholders.size() == 3) RecipeMaps.assemblerRecipes.getBackend().removeRecipes(placeholders);
        }
        // 依照 GTNH CoreMod 2.9.106 的原料、批量、耗时和耗电，交给真实的 GT 设备执行。
        GTValues.RA.stdBuilder()
                .itemInputs(GTOreDictUnificator.get(OrePrefixes.wireFine, Materials.Copper, 4),
                        GTOreDictUnificator.get(OrePrefixes.dustSmall, Materials.GalliumArsenide, 1)).circuit(4)
                .itemOutputs(ItemList.Circuit_Parts_Diode.get(4))
                .fluidInputs(Materials.Polyethylene.getMolten(144)).duration(600).eut(TierEU.RECIPE_LV)
                .addTo(RecipeMaps.assemblerRecipes);
        GTValues.RA.stdBuilder()
                .itemInputs(GTOreDictUnificator.get(OrePrefixes.plate, Materials.Polyethylene, 1),
                        GTOreDictUnificator.get(OrePrefixes.foil, Materials.Copper, 4))
                .itemOutputs(ItemList.Circuit_Board_Plastic.get(1))
                .fluidInputs(Materials.SulfuricAcid.getFluid(500)).duration(500).eut(10)
                .addTo(GTRecipeConstants.UniversalChemical);
        GTValues.RA.stdBuilder()
                .itemInputs(ItemList.Circuit_Board_Plastic.get(1), GTOreDictUnificator.get(OrePrefixes.foil, Materials.Copper, 6))
                .itemOutputs(ItemList.Circuit_Board_Plastic_Advanced.get(1))
                .fluidInputs(Materials.IronIIIChloride.getFluid(250)).duration(800).eut(TierEU.RECIPE_LV)
                .addTo(GTRecipeConstants.UniversalChemical);
        GTValues.RA.stdBuilder()
                .itemInputs(ItemList.Circuit_Parts_Diode.get(4), ItemList.Circuit_Advanced.get(2),
                        ItemList.Circuit_Board_Plastic_Advanced.get(1), ItemList.Circuit_Chip_Ram.get(8),
                        GTOreDictUnificator.get(OrePrefixes.wireFine, Materials.Electrum, 16),
                        GTOreDictUnificator.get(OrePrefixes.bolt, Materials.BlueAlloy, 16))
                .itemOutputs(ItemList.Circuit_Data.get(1)).fluidInputs(Materials.SolderingAlloy.getMolten(144))
                .duration(400).eut(120).addTo(RecipeMaps.circuitAssemblerRecipes);
    }

    private static boolean missingCharm(GTRecipe r) {
        return r.mEnabled && !r.mFakeRecipe && r.mDuration == 100 && r.mEUt == 7 && r.mSpecialValue == 0
                && r.mInputs.length == 1 && r.mInputs[0] != null && r.mInputs[0].stackSize == 0
                && GTUtility.getIntegratedCircuit(4).isItemEqual(r.mInputs[0])
                && r.mFluidInputs.length == 0 && r.mFluidOutputs.length == 0
                && r.mOutputs.length == 1 && r.mOutputs[0] == null;
    }
}
