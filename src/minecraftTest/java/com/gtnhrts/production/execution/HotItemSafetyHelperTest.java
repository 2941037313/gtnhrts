package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.gtnhrts.production.execution.HotItemSafetyHelper.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HotItemSafetyHelperTest {
    @ParameterizedTest
    @CsvSource({"silicontetrachloride,204,false", "ethanol,159,false", "methanol,175,false",
            "acetone,178,false", "toluene,178,false", "ethylene,104,false", "chlorine,172,false",
            "oxygen,54,false", "butane,135,false", "liquid_nitrogen,77,true", "liquid_oxygen,90,true",
            "liquid_methane,111,true", "liquid_fluorine,85,true", "cryotheum,50,true", "supercoolant,300,true"})
    void meltingPointIsNotAnInventoryEffect(String name, int kelvin, boolean hazardous) {
        var fluid = new Fluid(name).setTemperature(kelvin);
        var fs = mock(FluidStack.class);
        fs.amount = 1000;
        when(fs.getFluid()).thenReturn(fluid);
        var stack = new ItemStack(new Item());
        var key = ItemKey.fluid(name);
        try (var adapter = mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.getContainedFluid(stack)).thenReturn(fs);
            assertEquals(hazardous, isCryogenicStack(stack));
            assertEquals(hazardous, isHotItem(stack));
            assertEquals(hazardous, isCryogenicKey(key));
            assertEquals(hazardous, isHotKey(key));
            assertEquals(hazardous, ProtectionPolicy.isHazardousFluidDescriptor(name, kelvin));
            assertEquals(hazardous, ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                    0f, "test:cell", 0, name, kelvin, false, null, null));
        }
    }

    @Test void insulatedGloveNamesCannotOverrideTheBaubleProtectionRules() {
        var player = mock(net.minecraft.entity.player.EntityPlayer.class);
        var item = new Item().setUnlocalizedName("heatGlove");
        var glove = new ItemStack(item).setStackDisplayName("隔热手套");
        try (var adapter = mockStatic(ItemKeyAdapter.class)) {
            adapter.when(() -> ItemKeyAdapter.getCachedRegistryId(item)).thenReturn(
                    "dreamcraft:OvenGlove", "TConstruct:glove", "miscutils:GTPP.bauble.fireprotection.0.name",
                    "Botania:superLavaPendant");
            assertFalse(protectsWholeInventory(player, glove));
            assertFalse(protectsWholeInventory(player, glove));
            assertTrue(protectsWholeInventory(player, glove));
            assertTrue(protectsWholeInventory(player, glove));
        }
    }

    @Test void moltenFluidKeysDistinguishTheFilledCarrier() {
        for (String name : new String[]{"molten.glass", "molten.tin"}) {
            assertTrue(isHotKey(ItemKey.of("gregtech:gt.metaitem.99#fluid=" + name, 0)));
            assertFalse(isHotKey(ItemKey.of("IC2:itemFluidCell#fluid=" + name, 0)));
            assertFalse(isHotKey(ItemKey.of("gregtech:gt.metaitem.01#fluid=" + name, 32405)));
            assertTrue(ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                    3f, "gregtech:gt.metaitem.01", 32405, name, 1500, false, null, null));
        }
    }

    @Test void negativeGtDamageOverridesAnOrdinaryFluidName() {
        assertTrue(ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                -1f, "test:cell", 0, "ethanol", 159, false, null, null));
    }
}
