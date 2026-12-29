package com.gtnhrts.production.recipe;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GatherableResources}：配置读写/容错、enabled 与维度门、通配/重复条目、默认生成（可 stub）、
 * 维度候选列表与仿真器所需的 {@code gatherDimensions} 语义。
 */
class GatherableResourcesTest {

    /**
     * 测试用临时目录：放在项目 build/tmp 下（而非依赖 java.io.tmpdir / JUnit @TempDir），
     * 避免受限的 Gradle test worker 在系统 %TEMP% 下创建目录被拒绝。每次调用生成独立子目录。
     */
    private static Path tempDir() throws Exception {
        Path base = Paths.get("build", "tmp", "gatherable-resources-test").toAbsolutePath();
        Files.createDirectories(base);
        return Files.createTempDirectory(base, "case-");
    }

    private static GatherableResources.Entry entry(String key, String name, GatherableResources.Source source,
                                                  List<String> dims, Integer tier, boolean enabled, String note) {
        return new GatherableResources.Entry(key, name, source, dims, tier, enabled, note);
    }

    private static GatherableResources.Entry entry(String key, GatherableResources.Source source, String... dims) {
        return new GatherableResources.Entry(key, key, source, Arrays.asList(dims), null, true, "");
    }

    // ------------------------------------------------------------------
    //  序列化 / 文件读写
    // ------------------------------------------------------------------

    @Test
    void roundTripsThroughJsonPreservingAllFields() {
        List<GatherableResources.Entry> source = new ArrayList<>();
        source.add(entry("gregtech:gt.metaitem.01@32450", "Raw Iron", GatherableResources.Source.ORE_VEIN,
                Arrays.asList("Overworld", "Moon"), 0, true, "GT 矿脉: Iron"));
        source.add(entry("minecraft:wheat@0", "Wheat", GatherableResources.Source.CROP,
                Collections.emptyList(), null, true, "CropsNH 作物: wheat (tier 1)"));
        source.add(entry("minecraft:leather@0", "Leather", GatherableResources.Source.DROP,
                Collections.emptyList(), null, false, "disabled example"));
        GatherableResources original = GatherableResources.of(source);

        String json = original.toJson();
        assertTrue(json.contains("\"version\": 1"));
        assertTrue(json.contains("\"schema\": \"gtnhrts:gatherable_resources\""));
        assertTrue(json.contains("\"itemKey\": \"gregtech:gt.metaitem.01@32450\""));
        assertTrue(json.contains("\"tier\": null"));

        GatherableResources parsed = GatherableResources.parseJson(json);
        assertFalse(parsed.isErrored());
        assertEquals(3, parsed.size());
        assertEquals(2, parsed.enabledEntries().size());

        GatherableResources.Entry iron = parsed.find("gregtech:gt.metaitem.01@32450");
        assertNotNull(iron);
        assertEquals("Raw Iron", iron.name);
        assertEquals(GatherableResources.Source.ORE_VEIN, iron.source);
        assertEquals(Arrays.asList("Overworld", "Moon"), iron.dimensions);
        assertEquals(Integer.valueOf(0), iron.tier);
        assertTrue(iron.enabled);
        assertEquals("GT 矿脉: Iron", iron.note);

        GatherableResources.Entry wheat = parsed.find("minecraft:wheat@0");
        assertNotNull(wheat);
        assertNull(wheat.tier);
        assertTrue(wheat.dimensions.isEmpty());
        assertTrue(wheat.enabled);

        GatherableResources.Entry leather = parsed.find("minecraft:leather@0");
        assertNotNull(leather);
        assertFalse(leather.enabled);
        assertFalse(parsed.isObtainable("minecraft:leather@0"));

        // 再序列化应与第一次完全一致（字段顺序稳定、无丢失）。
        assertEquals(json, parsed.toJson());
    }

    @Test
    void savesToFileAndLoadsBack() throws Exception {
        Path tmp = tempDir();
        File file = tmp.resolve("gatherable_resources.json").toFile();
        GatherableResources original = GatherableResources.of(Arrays.asList(
                entry("minecraft:log@0", "Oak Log", GatherableResources.Source.PLANT,
                        Collections.emptyList(), null, true, "原木"),
                entry("fluid:water@0", "Water", GatherableResources.Source.OTHER,
                        Collections.emptyList(), null, true, "世界流体")));
        assertTrue(original.save(file));
        assertTrue(file.isFile());

        GatherableResources loaded = GatherableResources.load(file);
        assertFalse(loaded.isErrored());
        assertFalse(loaded.generated());
        assertEquals(2, loaded.size());
        assertTrue(loaded.isObtainable("minecraft:log@0"));
        assertTrue(loaded.isObtainable("fluid:water@0"));
        assertEquals("原木", loaded.find("minecraft:log@0").note);

        // 用户编辑 enabled=false 后重新加载应生效。
        String edited = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                .replaceFirst("\"enabled\": true,\\s*\"note\": \"原木\"", "\"enabled\": false,\n      \"note\": \"原木\"");
        Files.write(file.toPath(), edited.getBytes(StandardCharsets.UTF_8));
        GatherableResources reloaded = GatherableResources.load(file);
        assertFalse(reloaded.isObtainable("minecraft:log@0"));
        assertTrue(reloaded.isObtainable("fluid:water@0"));
        assertNotNull(reloaded.find("minecraft:log@0"));
    }

    @Test
    void badFileYieldsEmptyInstanceAndIsNeverOverwritten() throws Exception {
        Path tmp = tempDir();
        File file = tmp.resolve("gatherable_resources.json").toFile();
        String broken = "{ this is not valid json !!!";
        Files.write(file.toPath(), broken.getBytes(StandardCharsets.UTF_8));

        GatherableResources loaded = GatherableResources.load(file);
        assertTrue(loaded.isErrored());
        assertFalse(loaded.generated());
        assertNotNull(loaded.loadError());
        assertTrue(loaded.isEmpty());
        assertTrue(loaded.entries().isEmpty());
        assertFalse(loaded.isObtainable("minecraft:cobblestone@0"));
        assertNull(loaded.gatherDimensions("minecraft:cobblestone@0"));
        // 坏文件原样保留，未被默认内容覆盖。
        assertEquals(broken, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void structurallyInvalidFilesAreRejected() {
        for (String bad : new String[]{"", "null", "42", "\"text\"", "{}", "{\"entries\": {}}"}) {
            GatherableResources r = GatherableResources.parseJson(bad);
            assertTrue(r.isErrored(), "should reject: " + bad);
            assertTrue(r.isEmpty(), "should be empty: " + bad);
        }
        GatherableResources allInvalid = GatherableResources.parseJson("[1, 2, 3]");
        assertFalse(allInvalid.isErrored());
        assertTrue(allInvalid.isEmpty());
        // 裸数组（旧/手写简写）可读，非对象条目被跳过。
        GatherableResources array = GatherableResources.parseJson(
                "[{\"itemKey\":\"minecraft:coal@0\",\"name\":\"Coal\",\"source\":\"other\"}, 7, {\"name\":\"no key\"}]");
        assertFalse(array.isErrored());
        assertEquals(1, array.size());
        assertTrue(array.isObtainable("minecraft:coal@0"));
    }

    @Test
    void toleratesMissingOptionalFieldsAndUnknownSource() {
        String json = "{\"version\": 1, \"schema\": \"gtnhrts:gatherable_resources\", \"entries\": ["
                + "{\"itemKey\": \"minecraft:log\", \"source\": \"weird_source\", \"dimensions\": \"Overworld, Moon\","
                + " \"tier\": \"2\", \"enabled\": \"false\", \"note\": \"raw\"},"
                + "{\"itemKey\": \"minecraft:gravel@0\"}"
                + "]}";
        GatherableResources r = GatherableResources.parseJson(json);
        assertFalse(r.isErrored());
        assertEquals(2, r.size());

        GatherableResources.Entry log = r.find("minecraft:log@0");
        assertNotNull(log);
        assertEquals("minecraft:log@0", log.itemKey);
        assertEquals(GatherableResources.Source.OTHER, log.source);
        assertEquals(Arrays.asList("Overworld", "Moon"), log.dimensions);
        assertEquals(Integer.valueOf(2), log.tier);
        assertFalse(log.enabled);
        assertEquals("raw", log.note);

        GatherableResources.Entry gravel = r.find("minecraft:gravel@0");
        assertNotNull(gravel);
        assertTrue(gravel.enabled, "missing enabled must default to true");
        assertEquals(GatherableResources.Source.OTHER, gravel.source);
        assertTrue(gravel.dimensions.isEmpty());
        assertNull(gravel.tier);
    }

    @Test
    void loadingMissingFileGeneratesDefaultsAndWritesThem() throws Exception {
        Path tmp = tempDir();
        File file = tmp.resolve("nested/config/gtnhrts/gatherable_resources.json").toFile();
        assertFalse(file.exists());

        GatherableResources r = GatherableResources.loadWithSources(file, stubSources());
        assertFalse(r.isErrored());
        assertTrue(r.generated());
        assertFalse(r.incomplete());
        assertTrue(file.isFile(), "missing config should be generated and persisted");
        assertEquals(6, r.size());

        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertTrue(text.contains("\"version\": 1"));
        assertTrue(text.contains("\"schema\": \"gtnhrts:gatherable_resources\""));
        assertEquals(text, r.toJson());

        // 再读文件：不再生成，内容一致（不重复追加条目）。
        GatherableResources again = GatherableResources.load(file);
        assertFalse(again.generated());
        assertEquals(r.size(), again.size());
        assertTrue(again.isObtainable("minecraft:cobblestone@0"));
    }

    // ------------------------------------------------------------------
    //  默认生成（stub）
    // ------------------------------------------------------------------

    /** 4 条矿脉候选（含重复 key 跨维度/重复 note）、1 条小矿、2 个作物产物、2 条世界材料。 */
    private static GatherableResources.DefaultSources stubSources() {
        return new GatherableResources.DefaultSources() {
            @Override public List<GatherableResources.Entry> oreVeins() {
                return Arrays.asList(
                        entry("gregtech:gt.metaitem.01@32450", "Raw Iron", GatherableResources.Source.ORE_VEIN,
                                Arrays.asList("Overworld"), 1, true, "GT 矿脉: Iron"),
                        entry("gregtech:gt.metaitem.01@32450", "Raw Iron", GatherableResources.Source.ORE_VEIN,
                                Arrays.asList("Moon", "Overworld"), 2, true, "GT 矿脉: Iron Moon"),
                        entry("gregtech:gt.metaitem.01@32440", "Raw Tin", GatherableResources.Source.ORE_VEIN,
                                Arrays.asList("Asteroids"), 3, true, "GT 矿脉: Tin"));
            }

            @Override public List<GatherableResources.Entry> smallOres() {
                return Collections.singletonList(entry("gregtech:gt.metaitem.02@123", "Crushed Copper",
                        GatherableResources.Source.SMALL_ORE, Arrays.asList("Overworld"), 0, true, "GT 小矿: Copper"));
            }

            @Override public List<GatherableResources.Entry> crops() {
                return Arrays.asList(
                        entry("minecraft:wheat@0", "Wheat", GatherableResources.Source.CROP,
                                Collections.emptyList(), null, true, "CropsNH 作物: wheat (tier 1)"),
                        entry("minecraft:wheat@0", "Wheat", GatherableResources.Source.CROP,
                                Collections.emptyList(), null, true, "CropsNH 作物: wheat2 (tier 2)"));
            }

            @Override public List<GatherableResources.Entry> worldMaterials() {
                return Arrays.asList(
                        entry("minecraft:cobblestone@0", "Cobblestone", GatherableResources.Source.OTHER,
                                Collections.emptyList(), null, true, "世界方块"),
                        entry("minecraft:coal@0", "Coal", GatherableResources.Source.OTHER,
                                Collections.emptyList(), null, true, "世界矿物"));
            }
        };
    }

    @Test
    void defaultGenerationMergesDuplicatesUnionsDimensionsAndSortsStably() {
        List<GatherableResources.Entry> generated = GatherableResources.generateDefaultEntries(stubSources());

        // 3 ore_vein candidates (Raw Iron x2 merged -> 1; Raw Tin) + 1 small_ore + 1 crop + 2 other = 6.
        assertEquals(6, generated.size());
        Set<String> identity = new LinkedHashSet<>();
        for (GatherableResources.Entry e : generated) {
            assertTrue(identity.add(e.itemKey + "|" + e.source.id), "duplicate (itemKey, source): " + e);
            assertTrue(e.enabled);
        }

        GatherableResources resources = GatherableResources.of(generated);
        GatherableResources.Entry iron = resources.find("gregtech:gt.metaitem.01@32450");
        assertNotNull(iron);
        assertEquals(GatherableResources.Source.ORE_VEIN, iron.source);
        assertEquals(Arrays.asList("Overworld", "Moon"), iron.dimensions, "dimension union in first-seen order");
        assertEquals(Integer.valueOf(1), iron.tier, "merged tier = min non-null");
        assertTrue(iron.note.contains("GT 矿脉: Iron"), "notes merged: " + iron.note);
        assertTrue(iron.note.contains("GT 矿脉: Iron Moon"), "notes merged: " + iron.note);
        assertEquals("Raw Iron", iron.name);

        GatherableResources.Entry wheat = resources.find("minecraft:wheat@0");
        assertNotNull(wheat);
        assertEquals(GatherableResources.Source.CROP, wheat.source);
        assertTrue(wheat.dimensions.isEmpty(), "crop is dimension-unrestricted");
        assertTrue(wheat.note.contains("wheat (tier 1)") && wheat.note.contains("wheat2 (tier 2)"));

        // 排序：先 source 序（ore_vein → small_ore → crop → drop → plant → other），再 itemKey。
        assertEquals(GatherableResources.Source.ORE_VEIN, generated.get(0).source);
        assertEquals(GatherableResources.Source.ORE_VEIN, generated.get(1).source);
        assertEquals(GatherableResources.Source.SMALL_ORE, generated.get(2).source);
        assertEquals(GatherableResources.Source.CROP, generated.get(3).source);
        assertEquals(GatherableResources.Source.OTHER, generated.get(4).source);
        assertEquals(GatherableResources.Source.OTHER, generated.get(5).source);
        assertEquals("gregtech:gt.metaitem.01@32440", generated.get(0).itemKey);
        assertEquals("gregtech:gt.metaitem.01@32450", generated.get(1).itemKey);
        assertEquals("minecraft:coal@0", generated.get(4).itemKey);
        assertEquals("minecraft:cobblestone@0", generated.get(5).itemKey);

        // 同一 itemKey 不同 source 不合并（obtainable=OR、维度=并集）。
        List<GatherableResources.Entry> sameKeyDifferentSources = new ArrayList<>();
        sameKeyDifferentSources.add(entry("minecraft:coal@0", GatherableResources.Source.SMALL_ORE,
                "Overworld"));
        sameKeyDifferentSources.add(entry("minecraft:coal@0", GatherableResources.Source.OTHER));
        GatherableResources multi = GatherableResources.of(
                GatherableResources.generateDefaultEntries(new GatherableResources.DefaultSources() {
                    @Override public List<GatherableResources.Entry> oreVeins() { return Collections.emptyList(); }
                    @Override public List<GatherableResources.Entry> smallOres() { return sameKeyDifferentSources.subList(0, 1); }
                    @Override public List<GatherableResources.Entry> crops() { return Collections.emptyList(); }
                    @Override public List<GatherableResources.Entry> worldMaterials() { return sameKeyDifferentSources.subList(1, 2); }
                }));
        assertEquals(2, multi.findAll("minecraft:coal@0").size());
        assertTrue(multi.gatherDimensions("minecraft:coal@0").isEmpty(), "unrestricted entry wins => any dim");
        assertTrue(multi.isObtainable("minecraft:coal@0"));
        assertTrue(multi.isObtainableIn("minecraft:coal@0", Collections.emptyList()));
    }

    @Test
    void failingOrNullSourceDoesNotBreakOtherDefaultSources() {
        GatherableResources.DefaultSources partial = new GatherableResources.DefaultSources() {
            @Override public List<GatherableResources.Entry> oreVeins() { throw new IllegalStateException("boom"); }
            @Override public List<GatherableResources.Entry> smallOres() { return null; }
            @Override public List<GatherableResources.Entry> crops() {
                throw new NoClassDefFoundError("cropsnh missing");
            }
            @Override public List<GatherableResources.Entry> worldMaterials() {
                return Collections.singletonList(entry("minecraft:cobblestone@0", GatherableResources.Source.OTHER));
            }
        };
        List<GatherableResources.Entry> generated = GatherableResources.generateDefaultEntries(partial);
        assertEquals(1, generated.size());
        assertEquals("minecraft:cobblestone@0", generated.get(0).itemKey);
        assertTrue(GatherableResources.generateDefaultEntries(GatherableResources.emptySources()).isEmpty());
    }

    @Test
    void runtimeDefaultGenerationNeverThrowsAndCoversExistingWorldMaterials() {
        List<GatherableResources.Entry> generated = GatherableResources.generateDefaultEntries();
        assertNotNull(generated);
        // 无头/无 GT 环境也必须至少有现有世界材料清单（不要求 GT/CropsNH 数据存在）。
        GatherableResources r = GatherableResources.of(generated);
        assertTrue(r.isObtainable("minecraft:cobblestone@0"));
        assertTrue(r.isObtainable("minecraft:log@0"));
        assertTrue(r.isObtainable("minecraft:sapling@0"));
        assertTrue(r.isObtainable("minecraft:leather@0"));
        assertTrue(r.isObtainable("minecraft:string@0"));
        assertTrue(r.isObtainable("minecraft:feather@0"));
        assertTrue(r.isObtainable("minecraft:bone@0"));
        assertTrue(r.isObtainable("minecraft:slime_ball@0"));
        assertTrue(r.isObtainable("minecraft:ender_pearl@0"));
        assertTrue(r.isObtainable("minecraft:blaze_rod@0"));
        assertTrue(r.isObtainable("minecraft:reeds@0"));
        assertTrue(r.isObtainable("minecraft:clay_ball@0"));
        assertTrue(r.isObtainable("minecraft:coal@0"));
        assertTrue(r.isObtainable("minecraft:redstone@0"));
        assertTrue(r.isObtainable("minecraft:glowstone_dust@0"));
        assertTrue(r.isObtainable("minecraft:quartz@0"));
        assertTrue(r.isObtainable("minecraft:dye@4"));
        assertTrue(r.isObtainable("fluid:water@0"));
        assertTrue(r.isObtainable("fluid:lava@0"));

        // 来源分类抽查。
        assertEquals(GatherableResources.Source.PLANT, r.find("minecraft:log@0").source);
        assertEquals(GatherableResources.Source.PLANT, r.find("minecraft:sapling@0").source);
        assertEquals(GatherableResources.Source.PLANT, r.find("minecraft:reeds@0").source);
        assertEquals(GatherableResources.Source.DROP, r.find("minecraft:leather@0").source);
        assertEquals(GatherableResources.Source.DROP, r.find("minecraft:blaze_rod@0").source);
        assertEquals(GatherableResources.Source.OTHER, r.find("minecraft:cobblestone@0").source);
        assertEquals(GatherableResources.Source.OTHER, r.find("fluid:water@0").source);

        // 世界材料不限维度。
        assertTrue(r.gatherDimensions("minecraft:cobblestone@0").isEmpty());
        assertTrue(r.isObtainableIn("minecraft:cobblestone@0", Collections.emptyList()));

        // 无重复 (itemKey, source)。
        Set<String> ids = new LinkedHashSet<>();
        for (GatherableResources.Entry e : generated) {
            assertTrue(ids.add(e.itemKey + "|" + e.source.id), "duplicate default entry: " + e);
        }
        // 若运行环境恰好能拿到 GT 数据，也不应出现空维度 ore_vein 条目。
        for (GatherableResources.Entry e : generated) {
            if (e.source == GatherableResources.Source.ORE_VEIN
                    || e.source == GatherableResources.Source.SMALL_ORE) {
                assertFalse(e.dimensions.isEmpty(), "ore entries must carry dimensions: " + e);
            }
            if (e.dimensions.isEmpty()) assertNull(e.tier, "unrestricted entries should not claim a tier: " + e);
        }
    }

    // ------------------------------------------------------------------
    //  enabled / 维度门 / 合并语义
    // ------------------------------------------------------------------

    private static GatherableResources sample() {
        List<GatherableResources.Entry> list = new ArrayList<>();
        list.add(entry("test:a@0", "A", GatherableResources.Source.ORE_VEIN, Arrays.asList("Overworld"), 0, true, ""));
        list.add(entry("test:b@0", "B", GatherableResources.Source.ORE_VEIN, Arrays.asList("Overworld"), 0, false, "off"));
        list.add(entry("test:c@0", "C", GatherableResources.Source.ORE_VEIN, Arrays.asList("Overworld"), 2, true, ""));
        list.add(entry("test:c@0", "C", GatherableResources.Source.SMALL_ORE, Arrays.asList("Moon"), 1, true, ""));
        list.add(entry("test:c@0", "C", GatherableResources.Source.CROP, Arrays.asList("Mars"), 0, false, "disabled"));
        list.add(entry("test:d@0", "D", GatherableResources.Source.CROP, Collections.emptyList(), null, true, "any"));
        list.add(entry("test:e@0", "E", GatherableResources.Source.ORE_VEIN, Arrays.asList("Overworld"), 3, true, ""));
        list.add(entry("test:e@0", "E", GatherableResources.Source.DROP, Collections.emptyList(), null, true, "any"));
        return GatherableResources.of(list);
    }

    @Test
    void obtainabilityHonoursEnabledFlagAndDuplicates() {
        GatherableResources r = sample();
        assertTrue(r.isObtainable("test:a@0"));
        assertFalse(r.isObtainable("test:b@0"), "only disabled entry => not obtainable");
        assertNotNull(r.find("test:b@0"), "find includes disabled entries");
        assertNull(r.findEnabled("test:b@0"), "findEnabled skips disabled entries");
        assertEquals("B", r.find("test:b@0").name);
        assertTrue(r.isObtainable("test:c@0"), "at least one enabled duplicate => obtainable");
        assertEquals("A", r.findEnabled("test:a@0").name);
        assertFalse(r.isObtainable("test:missing@0"));
        assertNull(r.find("test:missing@0"));
        assertFalse(r.isObtainable((ItemKey) null));
        assertNull(r.gatherDimensions((ItemKey) null));

        // 只保留了 enabled 条目的快照。
        assertEquals(8, r.entries().size());
        assertEquals(6, r.enabledEntries().size());
        assertFalse(r.enabledEntries().stream().anyMatch(e -> !e.enabled));
    }

    @Test
    void gatherDimensionsImplementsNullEmptyAndUnionSemantics() {
        GatherableResources r = sample();

        // 不可获取（不存在 / 仅 disabled）=> null。
        assertNull(r.gatherDimensions("test:b@0"));
        assertNull(r.gatherDimensions("test:missing@0"));
        // 仅一个受限条目 => 该维度集合。
        assertEquals(Collections.singleton("Overworld"), r.gatherDimensions("test:a@0"));
        // 多个 enabled 条目 => 并集（disabled 的 Mars 不计入）。
        assertEquals(new LinkedHashSet<>(Arrays.asList("Overworld", "Moon")), r.gatherDimensions("test:c@0"));
        // 有不限维度条目 => 空集（any）。
        Set<String> dDims = r.gatherDimensions("test:d@0");
        assertNotNull(dDims);
        assertTrue(dDims.isEmpty());
        assertTrue(r.gatherDimensions("test:e@0").isEmpty());

        assertEquals(Arrays.asList("Overworld", "Moon"), r.obtainableDimensions("test:c@0"));
        assertTrue(r.obtainableDimensions("test:d@0").isEmpty());
        assertTrue(r.obtainableDimensions("test:b@0").isEmpty());
        assertEquals(Collections.singletonList("Overworld"), r.obtainableDimensions("test:a@0"));

        // minTier：enabled 条目最小非空 tier；disabled 的 0 不参与。
        assertEquals(0, r.minTier("test:a@0"));
        assertEquals(1, r.minTier("test:c@0"), "min(2,1) ignoring disabled 0");
        assertEquals(0, r.minTier("test:d@0"));
        assertEquals(0, r.minTier("test:b@0"));
        assertEquals(0, r.minTier("test:missing@0"));
    }

    @Test
    void dimensionGateMatchesAccessibleDimensions() {
        GatherableResources r = sample();

        // 受限条目：只有勾选维度里有交集才可采。
        assertTrue(r.isObtainableIn("test:a@0", Collections.singletonList("Overworld")));
        assertTrue(r.isObtainableIn("test:a@0", Arrays.asList("Overworld", "Moon")));
        assertFalse(r.isObtainableIn("test:a@0", Collections.singletonList("Moon")));
        assertFalse(r.isObtainableIn("test:a@0", Collections.emptyList()));
        assertFalse(r.isObtainableIn("test:a@0", null));

        // 多条目并集：任一 enabled 条目命中即可；disabled 的 Mars 不算。
        assertTrue(r.isObtainableIn("test:c@0", Collections.singletonList("Moon")));
        assertTrue(r.isObtainableIn("test:c@0", Collections.singletonList("Overworld")));
        assertFalse(r.isObtainableIn("test:c@0", Collections.singletonList("Mars")));
        assertFalse(r.isObtainableIn("test:c@0", Collections.singletonList("Asteroids")));

        // 不限维度：任何 accessible 集合（含空集）都通过。
        assertTrue(r.isObtainableIn("test:d@0", Collections.emptyList()));
        assertTrue(r.isObtainableIn("test:d@0", null));
        assertTrue(r.isObtainableIn("test:d@0", Collections.singletonList("Mars")));
        assertTrue(r.isObtainableIn("test:e@0", Collections.emptyList()));

        // 不可获取永远 false。
        assertFalse(r.isObtainableIn("test:b@0", Collections.singletonList("Overworld")));
        assertFalse(r.isObtainableIn("test:missing@0", Collections.singletonList("Overworld")));

        assertTrue(r.isDimensionAllowed("test:a@0", "Overworld"));
        assertFalse(r.isDimensionAllowed("test:a@0", "Moon"));
        assertTrue(r.isDimensionAllowed("test:d@0", "Mars"));
    }

    @Test
    void dimensionComparisonIgnoresCaseSpacesUnderscoresAndHyphens() {
        GatherableResources r = GatherableResources.of(Arrays.asList(
                entry("test:tf@0", GatherableResources.Source.ORE_VEIN, "Twilight Forest"),
                entry("test:end@0", GatherableResources.Source.ORE_VEIN, "The End")));

        assertTrue(r.isObtainableIn("test:tf@0", Collections.singletonList("twilight_forest")));
        assertTrue(r.isObtainableIn("test:tf@0", Collections.singletonList("TwilightForest")));
        assertTrue(r.isObtainableIn("test:tf@0", Collections.singletonList(" TWILIGHT FOREST ")));
        assertTrue(r.isObtainableIn("test:end@0", Collections.singletonList("the-end")));
        assertTrue(r.isObtainableIn("test:end@0", Collections.singletonList("TheEnd")));
        assertFalse(r.isObtainableIn("test:tf@0", Collections.singletonList("The End")));
        assertFalse(r.isObtainableIn("test:end@0", Collections.singletonList("Twilight Forest")));
    }

    @Test
    void wildcardMetaEntriesMatchConcreteKeys() {
        GatherableResources r = GatherableResources.of(Arrays.asList(
                entry("minecraft:log@32767", "Any Log", GatherableResources.Source.PLANT,
                        Collections.singletonList("Overworld"), null, true, "wildcard")));
        ItemKey oak = ItemKey.of("minecraft:log", 0);
        ItemKey spruce = ItemKey.of("minecraft:log", 1);
        assertTrue(r.isObtainable(oak));
        assertTrue(r.isObtainable(spruce));
        assertTrue(r.isObtainableIn(spruce, Collections.singletonList("Overworld")));
        assertFalse(r.isObtainableIn(spruce, Collections.singletonList("Moon")));
        assertEquals(Collections.singleton("Overworld"), r.gatherDimensions(spruce));
        assertNotNull(r.find(spruce));
        assertEquals("minecraft:log@32767", r.find(spruce).itemKey);
        assertFalse(r.isObtainable(ItemKey.of("minecraft:log2", 0)));
        // 通配查询可命中所有具体变体。
        assertTrue(r.findAll(ItemKey.of("minecraft:log", ItemKey.WILDCARD_META)).size() == 1);
    }

    @Test
    void entryNormalisesKeysAndDimensions() {
        GatherableResources.Entry e = entry("minecraft:log", "Oak Log", GatherableResources.Source.PLANT,
                Arrays.asList("Overworld", "overworld", " Moon ", "", "*", "Moon"), 1, true, null);
        assertEquals("minecraft:log@0", e.itemKey);
        assertTrue(e.dimensions.isEmpty(), "'*' means any dimension, so the list becomes empty");
        assertEquals("", e.note);

        GatherableResources.Entry dedup = entry("minecraft:log@0", null, null,
                Arrays.asList("Overworld", "overworld", " Moon ", "Moon", ""), null, true, null);
        assertEquals(Arrays.asList("Overworld", "Moon"), dedup.dimensions);
        assertEquals(GatherableResources.Source.OTHER, dedup.source);
        assertNotNull(dedup.name);
        assertFalse(dedup.name.isEmpty());

        assertThrows(IllegalArgumentException.class, () -> entry("  ", "bad", GatherableResources.Source.OTHER,
                Collections.emptyList(), null, true, ""));
    }

    @Test
    void entriesAndDimensionsAreUnmodifiableSnapshots() {
        GatherableResources r = sample();
        assertThrows(UnsupportedOperationException.class, () -> r.entries().add(r.entries().get(0)));
        assertThrows(UnsupportedOperationException.class, () -> r.enabledEntries().remove(0));
        assertThrows(UnsupportedOperationException.class, () -> r.find("test:a@0").dimensions.add("Moon"));
        assertThrows(UnsupportedOperationException.class, () -> r.obtainableDimensions("test:a@0").add("Moon"));
        assertThrows(UnsupportedOperationException.class, () -> r.gatherDimensions("test:a@0").add("Moon"));
    }

    // ------------------------------------------------------------------
    //  维度候选列表（UI 复选）与默认维度
    // ------------------------------------------------------------------

    @Test
    void defaultAccessibleDimensionsIsOnlyOverworld() {
        List<String> defaults = GatherableResources.defaultAccessibleDimensions();
        assertEquals(Collections.singletonList("Overworld"), defaults);
        assertThrows(UnsupportedOperationException.class, () -> defaults.add("Moon"));
    }

    @Test
    void dimensionChoicesStartWithOverworldAndCoverConfigAndPlaceholders() {
        GatherableResources r = GatherableResources.of(Arrays.asList(
                entry("test:ore@0", GatherableResources.Source.ORE_VEIN, "Moon"),
                entry("test:ice@0", GatherableResources.Source.ORE_VEIN, "KuiperBelt"),
                entry("test:custom@0", GatherableResources.Source.ORE_VEIN, "My Custom Dim"),
                entry("test:plant@0", GatherableResources.Source.PLANT)));

        List<GatherableResources.DimensionOption> choices = r.dimensionChoices();
        assertFalse(choices.isEmpty());
        assertEquals("Overworld", choices.get(0).name, "Overworld must always be first");

        List<String> names = new ArrayList<>();
        for (GatherableResources.DimensionOption o : choices) names.add(o.name);
        assertTrue(names.containsAll(Arrays.asList(
                "Overworld", "Nether", "Twilight Forest", "The End", "EndAsteroids", "Everglades", "Moon",
                "KuiperBelt", "My Custom Dim")), "choices: " + names);
        assertEquals(new LinkedHashSet<>(names).size(), names.size(), "dimension choices must be unique: " + names);
        assertEquals(names, r.knownDimensions(), "knownDimensions mirrors dimensionChoices order");

        // 无条目也能保留常用维度占位。
        GatherableResources onlyPlants = GatherableResources.of(Collections.singletonList(
                entry("test:plant@0", GatherableResources.Source.PLANT)));
        List<String> placeholderNames = onlyPlants.knownDimensions();
        assertTrue(placeholderNames.containsAll(Arrays.asList(
                "Overworld", "Nether", "Twilight Forest", "The End", "EndAsteroids", "Everglades", "Moon")));
        assertEquals("Overworld", placeholderNames.get(0));

        // tier：GTNEI DimensionHelper 可用时应拿到真实 tier；不可用时全部 null（不猜）。
        Map<String, Integer> tiers = r.dimensionTiers();
        assertNotNull(tiers);
        for (GatherableResources.DimensionOption o : choices) {
            if (o.tier != null) {
                assertEquals(o.tier, tiers.get(o.name), "tiers map must agree with options: " + o);
            }
        }
        if (tiers.containsKey("Moon")) {
            assertEquals(Integer.valueOf(1), tiers.get("Moon"));
            assertEquals(Integer.valueOf(0), tiers.get("Overworld"));
            if (tiers.containsKey("Mars")) {
                assertTrue(names.indexOf("Moon") < names.indexOf("Mars"), "tier order: " + names);
            }
        }
    }
}
