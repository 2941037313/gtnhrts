package com.rtsforeman.legacy.building.topdown.client.screen.blueprint;

import com.rtsforeman.legacy.building.topdown.common.blueprint.model.BlueprintFormat;
import com.rtsforeman.legacy.building.topdown.common.blueprint.model.RtsBlueprint;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3i;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 蓝图库的一行快照。解析文件时计算材料和预览，窗口刷新时直接复用。 */
final class BlueprintEntry {
    private final Path path;
    private final String fileName;
    private final String name;
    private final String sizeText;
    private final RtsBlueprint blueprint;
    private final List<BlueprintMaterial> materials;
    private final List<ItemStack> previewItems;
    private final String error;

    private BlueprintEntry(Path path, String fileName, RtsBlueprint blueprint, String error) {
        this.path = path;
        this.fileName = fileName;
        this.name = displayName(fileName, blueprint.name());
        this.blueprint = blueprint;
        this.error = error == null ? "" : error;
        Vec3i size = blueprint.size();
        this.sizeText = this.error.isEmpty() ? size.getX() + "x" + size.getY() + "x" + size.getZ() : "-";
        this.materials = BlueprintMaterial.collect(blueprint);
        List<ItemStack> preview = new ArrayList<>();
        for (BlueprintMaterial material : materials) {
            if (material.isPlaceable()) preview.add(material.preview());
            if (preview.size() >= 18) break;
        }
        this.previewItems = Collections.unmodifiableList(preview);
    }

    Path path() { return path; }
    String fileName() { return fileName; }
    String name() { return name; }
    BlueprintFormat format() { return blueprint.format(); }
    String sizeText() { return sizeText; }
    int blockCount() { return blueprint.blockCount(); }
    RtsBlueprint blueprint() { return blueprint; }
    Map<ResourceLocation, Integer> requiredItems() { return blueprint.requiredItems(); }
    List<BlueprintMaterial> materials() { return materials; }
    List<ItemStack> previewItems() { return previewItems; }
    String error() { return error; }

    static BlueprintEntry from(Path path, String fileName, RtsBlueprint blueprint, String error) {
        return new BlueprintEntry(path, fileName, blueprint, error);
    }

    static BlueprintEntry error(Path path, String fileName, String error) {
        BlueprintFormat format = BlueprintFormat.fromFileName(fileName);
        return new BlueprintEntry(path, fileName, RtsBlueprint.create(fileName, fileName, format,
                Vec3i.NULL_VECTOR, Collections.emptyList()), error == null ? "Parse failed" : error);
    }

    private static String displayName(String fileName, String fallback) {
        String name = BlueprintPanelFiles.stripBlueprintExtension(fileName);
        if (name == null || name.trim().isEmpty()) {
            return fallback == null || fallback.trim().isEmpty() ? "blueprint" : fallback;
        }
        return name;
    }
}
