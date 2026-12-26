package com.gtnhrts.features;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.features.thaumcraft.Tc4InfusionAutoController;
import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class FilledJarStockTest {
    @Test void selectsTheRequestedAspectAndSkipsAnAlreadyFailedJar() {
        // 满罐 NBT 解析与特化键互转（terra=7 与 potentia=2 绝不合并，按需精准取罐不碰错罐）
        NBTTagCompound terraTag = new NBTTagCompound();
        NBTTagList terraList = new NBTTagList();
        NBTTagCompound terraEntry = new NBTTagCompound();
        terraEntry.setString("key", "terra");
        terraEntry.setInteger("amount", 7);
        terraList.appendTag(terraEntry);
        terraTag.setTag("Aspects", terraList);

        NBTTagCompound potTag = new NBTTagCompound();
        NBTTagList potList = new NBTTagList();
        NBTTagCompound potEntry = new NBTTagCompound();
        potEntry.setString("key", "potentia");
        potEntry.setInteger("amount", 2);
        potList.appendTag(potEntry);
        potTag.setTag("Aspects", potList);

        String terraSuffix = ThaumcraftMagicBridge.filledJarKeySuffix(terraTag);
        String potSuffix = ThaumcraftMagicBridge.filledJarKeySuffix(potTag);
        assertEquals("#jar=terra=7", terraSuffix);
        assertEquals("#jar=potentia=2", potSuffix);
        assertNotEquals(terraSuffix, potSuffix);
        assertEquals(Map.of("potentia", 2), ThaumcraftMagicBridge.readFilledJarAspectsFromNbt(
                ThaumcraftMagicBridge.buildFilledJarNbtFromSuffix(potSuffix)));

        ItemKey terraJarKey = ItemKey.of(ThaumcraftMagicBridge.FILLED_JAR_ID + terraSuffix, 0, "Jar (terra×7)");
        ItemKey potJarKey = ItemKey.of(ThaumcraftMagicBridge.FILLED_JAR_ID + potSuffix, 0, "Jar (potentia×2)");
        assertNotEquals(terraJarKey, potJarKey, "terra=7 and potentia=2 filled jars must never collapse to one ItemKey");
        Map<ItemKey, Integer> chestStock = new LinkedHashMap<>();
        chestStock.put(terraJarKey, 1);
        chestStock.put(potJarKey, 1);
        assertEquals(potJarKey, Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "potentia", 2));
        assertNull(Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "potentia", 2, Set.of(potJarKey)),
                "already-failed jar key must be excluded so PREPARE_ESSENTIA never retries the same failed chest forever");
        assertNull(Tc4InfusionAutoController.findBestFilledJarKeyInStock(chestStock, "auram", 2));
    }
}
