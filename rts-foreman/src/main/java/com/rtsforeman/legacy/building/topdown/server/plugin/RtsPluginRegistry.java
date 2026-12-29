package com.rtsforeman.legacy.building.topdown.server.plugin;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 内置 RTS 插件定义的查询注册表。
 *
 * <p>在当前正式版阶段，该注册表在运行时刻意保持只读。整合包的扩展切入点在于配方与
 * 物品获取途径；未来可在不改动服务调用方的前提下再叠加数据驱动的插件定义层。
 */
public final class RtsPluginRegistry {
    private static final Map<ResourceLocation, RtsPluginDefinition> BY_ID = new LinkedHashMap<>();
    private static final Map<ResourceLocation, RtsPluginDefinition> BY_ITEM = new LinkedHashMap<>();

    static {
        for (RtsPluginDefinition definition : BuiltInRtsPluginCatalog.definitions()) {
            BY_ID.put(definition.id(), definition);
            BY_ITEM.put(definition.itemId(), definition);
        }
    }

    private RtsPluginRegistry() {
    }

    public static Collection<RtsPluginDefinition> definitions() {
        return BY_ID.values();
    }

    public static RtsPluginDefinition byId(ResourceLocation id) {
        return id == null ? null : BY_ID.get(id);
    }

    public static RtsPluginDefinition byItem(ItemStack stack) {
        if (stack == null || com.rtsforeman.legacy.building.topdown.platform.storage.StackCompat.isEmpty(stack)) {
            return null;
        }
        ResourceLocation itemId = com.rtsforeman.legacy.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(stack.getItem());
        return itemId == null ? null : BY_ITEM.get(itemId);
    }

    public static boolean isPluginItem(ItemStack stack) {
        return byItem(stack) != null;
    }
}
