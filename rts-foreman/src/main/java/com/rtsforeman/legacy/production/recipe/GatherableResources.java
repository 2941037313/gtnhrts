package com.rtsforeman.legacy.production.recipe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.rtsforeman.legacy.GtnhRtsMod;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 可获取自然资源（采集起点）的统一配置与查询入口。
 *
 * <p>所有仿真/规划器共用同一份可编辑配置 {@code <游戏目录>/config/gtnhrts/gatherable_resources.json}：
 * 配置里出现且 {@code enabled=true} 的物品 = 仿真器认可的“可采集缺口叶子”；不在配置里的物品 = 不可获取/缺口。
 * 需要采集的东西（GT 矿脉、小矿、作物、怪物掉落、其它自然资源）都是起点，合成物品都是终点。</p>
 *
 * <h3>配置格式</h3>
 * <pre>{@code
 * {
 *   "version": 1,
 *   "schema": "gtnhrts:gatherable_resources",
 *   "entries": [
 *     { "itemKey": "gregtech:gt.metaitem.01@...", "name": "Raw Iron", "source": "ore_vein",
 *       "dimensions": ["Overworld"], "tier": 0, "enabled": true, "note": "GT 矿脉: ..." }
 *   ]
 * }
 * }</pre>
 *
 * <h3>语义</h3>
 * <ul>
 *   <li>{@code source}：{@code ore_vein|small_ore|crop|drop|plant|other}；未知值按 {@code other} 处理。</li>
 *   <li>{@code dimensions}：空数组 = 不限维度（作物/掉落/大多数世界材料）；非空 = 只有被勾选的维度可采
 *       （名称使用 {@code DimensionDef.getDimensionName} 风格：Overworld、Nether、Twilight Forest、The End、
 *       EndAsteroids、Everglades、Moon、Mars、Asteroids、KuiperBelt…）。</li>
 *   <li>{@code tier}：可空，仅作提示/排序；未填时不参与 tier 过滤。</li>
 *   <li>同一 {@code itemKey} 允许出现多条（不同 source / 不同维度范围）。{@code isObtainable} 取 OR，
 *       可采维度取 enabled 条目的并集；任一条目不限维度时整体不限维度。</li>
 *   <li>{@code itemKey} 使用 {@link ItemKey#canonicalKey()}（{@code registryId@meta}）；支持
 *       {@link ItemKey#WILDCARD_META}（32767）通配 meta 与已有 {@link ItemKey#matches(ItemKey)} 规则。</li>
 * </ul>
 *
 * <h3>容错</h3>
 * <ul>
 *   <li>运行文件不存在 → 自动生成默认条目并写盘（GT 大矿脉含 Ice、小矿、CropsNH 作物、现有世界材料）。</li>
 *   <li>坏 JSON / 结构非法 → WARN 日志 + 空实例，<b>不覆盖坏文件</b>（留给用户修复）。</li>
 *   <li>单条坏条目 → 跳过该条并 WARN，其余照常加载。</li>
 *   <li>运行期数据源（GT/CropsNH）尚未就绪 → 不落盘、不长期缓存，下次 {@link #get()} 重试。</li>
 * </ul>
 *
 * <p>本类的静态初始化不触碰 Minecraft 客户端世界；{@link #defaultFile()} 与默认生成只在真正调用时惰性执行。
 * 渲染/UI 线程可安全遍历 {@link #entries()}/{@link #enabledEntries()} 返回的不可变快照。</p>
 */
public final class GatherableResources {

    /** 运行期配置文件名；位于 {@code <游戏目录>/config/gtnhrts/} 下。 */
    public static final String FILE_NAME = "gatherable_resources.json";
    /** 相对游戏目录的配置子目录。 */
    public static final String CONFIG_SUBDIR = "config/gtnhrts";
    /** 顶层 schema 标识。 */
    public static final String SCHEMA = "gtnhrts:gatherable_resources";
    /** 当前配置版本；更高版本仍尝试读取，仅告警。 */
    public static final int VERSION = 1;

    /** 默认勾选的可访问维度：只勾主世界（其余由用户按“已经能去”的维度勾选）。 */
    public static final String DEFAULT_ACCESSIBLE_DIMENSION = "Overworld";

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().serializeNulls()
            .disableHtmlEscaping().create();
    private static final Object CACHE_LOCK = new Object();
    private static volatile GatherableResources cached;

    /**
     * 常见维度占位顺序（与 {@code DimensionDef} 枚举顺序一致）。即使配置里没有某维度的条目，
     * 维度复选列表也保留这些常用维度；真实注册表（DimensionDef）可用时会并入其全部维度。
     */
    private static final List<String> COMMON_DIMENSIONS = Collections.unmodifiableList(java.util.Arrays.asList(
            "Overworld", "Nether", "Twilight Forest", "The End", "EndAsteroids", "Everglades",
            "Moon", "Mars", "Asteroids", "Ross128b", "Ross128ba", "Pluto", "Triton", "Proteus", "Oberon",
            "Titan", "Callisto", "Ganymede", "Ceres", "Deimos", "Enceladus", "Io", "Europa", "Phobos",
            "Venus", "Mercury", "MakeMake", "Haumea", "CentauriBb", "VegaB", "BarnardC", "BarnardE",
            "BarnardF", "TcetiE", "Miranda", "KuiperBelt", "Neper", "Maahes", "Anubis", "Horus", "Seth",
            "MehenBelt", "DeepDark"));

    /** 资源来源类别；{@link #id} 是 JSON 中写出的字符串。 */
    public enum Source {
        ORE_VEIN("ore_vein"),
        SMALL_ORE("small_ore"),
        CROP("crop"),
        DROP("drop"),
        PLANT("plant"),
        OTHER("other");

        public final String id;

        Source(String id) {
            this.id = id;
        }

        /** 解析 {@code source} 字段；未知/空值返回 {@code null}。 */
        public static Source fromId(String raw) {
            if (raw == null) return null;
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            for (Source s : values()) {
                if (s.id.equals(norm)) return s;
            }
            return null;
        }

        @Override
        public String toString() {
            return id;
        }
    }

    /** 单条可获取资源。不可变；{@code dimensions} 为不可变列表。 */
    public static final class Entry {
        /** 规范键：{@code registryId@meta}。 */
        public final String itemKey;
        public final String name;
        public final Source source;
        /** 可采维度；空列表 = 不限维度。 */
        public final List<String> dimensions;
        /** 可空提示 tier。 */
        public final Integer tier;
        public final boolean enabled;
        public final String note;

        private final ItemKey key;

        public Entry(String itemKey, String name, Source source, List<String> dimensions,
                     Integer tier, boolean enabled, String note) {
            ItemKey parsed = itemKey == null ? null : ItemKey.fromCanonicalKey(itemKey.trim());
            if (parsed == null || parsed.registryId == null || parsed.registryId.isEmpty()) {
                throw new IllegalArgumentException("Invalid itemKey: " + itemKey);
            }
            this.key = parsed;
            this.itemKey = parsed.canonicalKey();
            this.source = source == null ? Source.OTHER : source;
            this.name = name == null || name.trim().isEmpty() ? parsed.displayName : name.trim();
            this.dimensions = sanitizeDimensions(dimensions);
            this.tier = tier;
            this.enabled = enabled;
            this.note = note == null ? "" : note;
        }

        /** 便捷构造：enabled=true、无 note。 */
        public Entry(String itemKey, String name, Source source, List<String> dimensions, Integer tier) {
            this(itemKey, name, source, dimensions, tier, true, "");
        }

        public ItemKey key() {
            return key;
        }

        public String itemKey() {
            return itemKey;
        }

        public String name() {
            return name;
        }

        public Source source() {
            return source;
        }

        public List<String> dimensions() {
            return dimensions;
        }

        public Integer tier() {
            return tier;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public boolean enabled() {
            return enabled;
        }

        public String note() {
            return note;
        }

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("itemKey", itemKey);
            o.addProperty("name", name);
            o.addProperty("source", source.id);
            JsonArray dims = new JsonArray();
            for (String d : dimensions) dims.add(new JsonPrimitive(d));
            o.add("dimensions", dims);
            if (tier == null) o.add("tier", JsonNull.INSTANCE);
            else o.addProperty("tier", tier);
            o.addProperty("enabled", enabled);
            o.addProperty("note", note == null ? "" : note);
            return o;
        }

        @Override
        public String toString() {
            return itemKey + " [" + source.id + (dimensions.isEmpty() ? ", any-dim" : ", " + dimensions)
                    + (tier != null ? ", T" + tier : "") + (enabled ? "" : ", disabled") + "]";
        }
    }

    /** 维度复选列表的候选项：名称 + 可空 tier（来自 GTNEI DimensionHelper；不可用则 null）。 */
    public static final class DimensionOption {
        public final String name;
        public final Integer tier;

        public DimensionOption(String name, Integer tier) {
            this.name = name;
            this.tier = tier;
        }

        public String name() {
            return name;
        }

        public Integer tier() {
            return tier;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DimensionOption)) return false;
            DimensionOption other = (DimensionOption) o;
            return Objects.equals(name, other.name) && Objects.equals(tier, other.tier);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name, tier);
        }

        @Override
        public String toString() {
            return tier == null ? name : name + " (T" + tier + ")";
        }
    }

    /**
     * 默认生成的“可替换数据源”接缝。运行期由 GT/CropsNH/现有世界材料实现；测试可注入 stub。
     * 每个方法返回候选条目（enabled 应为 true），生成器负责合并与排序。
     */
    public interface DefaultSources {
        List<Entry> oreVeins();

        List<Entry> smallOres();

        List<Entry> crops();

        List<Entry> worldMaterials();

        /** 运行期注册数据是否已就绪；未就绪时生成结果只在内存返回，不写盘、不长期缓存。 */
        default boolean isReady() {
            return true;
        }
    }

    // ---------------------------------------------------------------------
    //  状态
    // ---------------------------------------------------------------------

    private final List<Entry> entries;
    private final List<Entry> enabledEntries;
    private final Map<String, List<Entry>> byRegistry;
    private final File file;
    private final boolean generated;
    private final boolean incomplete;
    private final String loadError;
    private volatile List<DimensionOption> dimensionChoicesCache;

    private GatherableResources(List<Entry> entries, File file, boolean generated,
                                boolean incomplete, String loadError) {
        List<Entry> copy = new ArrayList<>();
        if (entries != null) {
            for (Entry e : entries) {
                if (e != null) copy.add(e);
            }
        }
        this.entries = Collections.unmodifiableList(copy);
        List<Entry> enabled = new ArrayList<>();
        Map<String, List<Entry>> index = new LinkedHashMap<>();
        for (Entry e : copy) {
            if (e.enabled) enabled.add(e);
            index.computeIfAbsent(e.key().registryId, ignored -> new ArrayList<>()).add(e);
        }
        this.enabledEntries = Collections.unmodifiableList(enabled);
        Map<String, List<Entry>> immutableIndex = new LinkedHashMap<>();
        for (Map.Entry<String, List<Entry>> ie : index.entrySet()) {
            immutableIndex.put(ie.getKey(), Collections.unmodifiableList(ie.getValue()));
        }
        this.byRegistry = Collections.unmodifiableMap(immutableIndex);
        this.file = file;
        this.generated = generated;
        this.incomplete = incomplete;
        this.loadError = loadError;
    }

    // ---------------------------------------------------------------------
    //  全局入口（默认运行文件）
    // ---------------------------------------------------------------------

    /** 游戏目录下的运行期配置文件：{@code <mcDataDir>/config/gtnhrts/gatherable_resources.json}。 */
    public static File defaultFile() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc != null && mc.mcDataDir != null) {
                return new File(new File(mc.mcDataDir, CONFIG_SUBDIR), FILE_NAME);
            }
        } catch (Throwable ignored) {
            // 无头环境/尚未启动客户端：退回当前工作目录。
        }
        return new File(new File("config/gtnhrts"), FILE_NAME);
    }

    /** 默认勾选的可访问维度（只主世界）。返回不可变列表。 */
    public static List<String> defaultAccessibleDimensions() {
        return Collections.singletonList(DEFAULT_ACCESSIBLE_DIMENSION);
    }

    /**
     * 返回缓存的默认实例。首次调用（或上次生成时运行期数据未就绪）会读取/生成默认配置文件。
     * 坏文件返回空实例（不会重写坏文件）。
     */
    public static GatherableResources get() {
        GatherableResources current = cached;
        if (current != null && !current.incomplete) return current;
        synchronized (CACHE_LOCK) {
            current = cached;
            if (current != null && !current.incomplete) return current;
            cached = loadDefaultInternal();
            return cached;
        }
    }

    /** 确保默认配置文件存在并重新读取；等价于 {@link #load()} / {@link #reload()}，返回并缓存新实例。 */
    public static GatherableResources ensureDefault() {
        synchronized (CACHE_LOCK) {
            cached = loadDefaultInternal();
            return cached;
        }
    }

    /** 读取默认运行文件；不存在则生成默认并写盘；坏文件 → 日志 + 空实例（不覆盖）。 */
    public static GatherableResources load() {
        return ensureDefault();
    }

    /** 丢弃缓存后重新读取默认运行文件（用户编辑配置后调用）。坏文件不会被覆盖。 */
    public static GatherableResources reload() {
        synchronized (CACHE_LOCK) {
            cached = null;
            cached = loadDefaultInternal();
            return cached;
        }
    }

    /**
     * 从任意文件加载（测试/隔离用途，不影响默认实例缓存）。
     * 文件不存在 → 生成默认并写盘；坏文件 → 日志 + 空实例且**不覆盖**。
     */
    public static GatherableResources load(File file) {
        if (file == null) return empty();
        return loadInternal(file.getAbsoluteFile(), true);
    }

    /**
     * 测试/注入接缝：从任意文件加载，文件缺失时用给定 {@code sources} 生成默认并写盘。
     * 不影响默认实例缓存；坏文件仍只返回空实例且不覆盖。
     */
    static GatherableResources loadWithSources(File file, DefaultSources sources) {
        if (file == null) return empty();
        return loadInternal(file.getAbsoluteFile(), true, sources == null ? emptySources() : sources);
    }

    /** 解析 JSON 文本（不读写文件）。坏内容 → 日志 + 空实例。 */
    public static GatherableResources parseJson(String json) {
        return parseJson(json, null);
    }

    /** 解析 JSON 文本；{@code sourceFile} 仅用于日志/实例记录。 */
    public static GatherableResources parseJson(String json, File sourceFile) {
        if (json == null) {
            return error(sourceFile, "JSON 内容为空");
        }
        try {
            JsonElement rootEl = new JsonParser().parse(json);
            if (rootEl == null || rootEl.isJsonNull()) {
                return error(sourceFile, "JSON 为空");
            }
            JsonArray array;
            if (rootEl.isJsonArray()) {
                array = rootEl.getAsJsonArray();
            } else if (rootEl.isJsonObject()) {
                JsonObject root = rootEl.getAsJsonObject();
                Integer version = asInt(root.get("version"));
                if (version != null && version > VERSION) {
                    GtnhRtsMod.LOG.warn("[GatherableResources] 配置版本 {} 高于当前支持的 {}（{}）；仍尝试读取。",
                            version, VERSION, sourceFile);
                }
                String schema = asString(root.get("schema"));
                if (schema != null && !schema.isEmpty() && !SCHEMA.equalsIgnoreCase(schema.trim())) {
                    GtnhRtsMod.LOG.warn("[GatherableResources] 未知 schema '{}'（期望 {}，{}）；仍尝试读取。",
                            schema, SCHEMA, sourceFile);
                }
                JsonElement entriesEl = root.get("entries");
                if (entriesEl == null || !entriesEl.isJsonArray()) {
                    return error(sourceFile, "缺少 entries 数组");
                }
                array = entriesEl.getAsJsonArray();
            } else {
                return error(sourceFile, "根节点不是对象或条目数组");
            }
            List<Entry> parsed = new ArrayList<>();
            int skipped = 0;
            for (JsonElement el : array) {
                Entry entry = parseEntry(el);
                if (entry == null) skipped++;
                else parsed.add(entry);
            }
            if (skipped > 0) {
                GtnhRtsMod.LOG.warn("[GatherableResources] {} 中有 {} 条无效条目已跳过。", sourceFile, skipped);
            }
            return new GatherableResources(parsed, sourceFile, false, false, null);
        } catch (Throwable t) {
            return error(sourceFile, "JSON 解析失败: " + t);
        }
    }

    /** 空实例（用于坏文件/无可用数据）。 */
    public static GatherableResources empty() {
        return new GatherableResources(Collections.emptyList(), null, false, false, null);
    }

    /** 由给定条目直接构造实例（测试/程序化用途，不读写文件）。 */
    public static GatherableResources of(List<Entry> entries) {
        return new GatherableResources(entries, null, false, false, null);
    }

    /** 空数据源；默认生成为空（仅测试/极端降级用）。 */
    public static DefaultSources emptySources() {
        return new DefaultSources() {
            @Override public List<Entry> oreVeins() { return Collections.emptyList(); }
            @Override public List<Entry> smallOres() { return Collections.emptyList(); }
            @Override public List<Entry> crops() { return Collections.emptyList(); }
            @Override public List<Entry> worldMaterials() { return Collections.emptyList(); }
        };
    }

    // ---------------------------------------------------------------------
    //  实例查询 API
    // ---------------------------------------------------------------------

    /** 全部条目（含 disabled），不可变快照。 */
    public List<Entry> entries() {
        return entries;
    }

    /** 仅 enabled 条目，不可变快照。 */
    public List<Entry> enabledEntries() {
        return enabledEntries;
    }

    /** 配置来源文件（可能为 null：内存实例）。 */
    public File file() {
        return file;
    }

    /** 是否由“无文件 → 默认生成”得到。 */
    public boolean generated() {
        return generated;
    }

    /** 运行期数据未就绪/未能写盘，下次 {@link #get()} 会重试。 */
    public boolean incomplete() {
        return incomplete;
    }

    /** 坏文件/解析失败原因；正常为 null。 */
    public String loadError() {
        return loadError;
    }

    public boolean isErrored() {
        return loadError != null;
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** 与 {@code key} 匹配的全部条目（含 disabled；精确 + 通配 meta），按文件顺序。 */
    public List<Entry> findAll(ItemKey key) {
        if (key == null) return Collections.emptyList();
        List<Entry> byReg = byRegistry.get(key.registryId);
        if (byReg == null || byReg.isEmpty()) return Collections.emptyList();
        List<Entry> out = null;
        for (Entry e : byReg) {
            if (key.matches(e.key())) {
                if (out == null) out = new ArrayList<>(2);
                out.add(e);
            }
        }
        return out == null ? Collections.emptyList() : Collections.unmodifiableList(out);
    }

    public List<Entry> findAll(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key == null ? Collections.emptyList() : findAll(key);
    }

    /** 首条匹配条目（含 disabled，按文件顺序）；无则 null。 */
    public Entry find(ItemKey key) {
        List<Entry> all = findAll(key);
        return all.isEmpty() ? null : all.get(0);
    }

    public Entry find(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key == null ? null : find(key);
    }

    /** 首条 enabled 的匹配条目；无则 null。 */
    public Entry findEnabled(ItemKey key) {
        for (Entry e : findAll(key)) {
            if (e.enabled) return e;
        }
        return null;
    }

    public Entry findEnabled(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key == null ? null : findEnabled(key);
    }

    /**
     * 该物品是否配置为可获取：至少一条 enabled 条目命中（维度无关）。
     * 维度门槛请用 {@link #gatherDimensions(ItemKey)} / {@link #isObtainableIn(ItemKey, Collection)}。
     */
    public boolean isObtainable(ItemKey key) {
        for (Entry e : findAll(key)) {
            if (e.enabled) return true;
        }
        return false;
    }

    public boolean isObtainable(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key != null && isObtainable(key);
    }

    /**
     * 仿真器用的合并可采维度：<b>null = 不可获取/全部 disabled</b>；空集 = 不限维度（任何维度可采）；
     * 非空 = 仅这些维度可采（enabled 条目的维度并集）。
     */
    public Set<String> gatherDimensions(ItemKey key) {
        if (key == null) return null;
        List<Entry> matches = findAll(key);
        if (matches.isEmpty()) return null;
        LinkedHashSet<String> union = new LinkedHashSet<>();
        boolean any = false;
        for (Entry e : matches) {
            if (!e.enabled) continue;
            any = true;
            if (e.dimensions.isEmpty()) return Collections.emptySet();
            union.addAll(e.dimensions);
        }
        if (!any) return null;
        return Collections.unmodifiableSet(union);
    }

    public Set<String> gatherDimensions(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return gatherDimensions(key);
    }

    /**
     * enabled 条目的维度并集（空列表 = 不限维度，或该物品不可获取——请先看 {@link #isObtainable(ItemKey)}）。
     */
    public List<String> obtainableDimensions(ItemKey key) {
        Set<String> dims = gatherDimensions(key);
        if (dims == null || dims.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(dims));
    }

    public List<String> obtainableDimensions(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key == null ? Collections.emptyList() : obtainableDimensions(key);
    }

    /**
     * 配置 + 维度门是否同时满足：至少一条 enabled 条目，且其 dimensions 为空（不限）或与
     * {@code accessibleDims} 有交集。{@code accessibleDims} 为 null/空集表示只允许“不限维度”的条目。
     * 不含库存/电压判断（由仿真器负责）。维度名做大小写/空白/下划线/连字符不敏感比较。
     */
    public boolean isObtainableIn(ItemKey key, Collection<String> accessibleDims) {
        Set<String> dims = gatherDimensions(key);
        if (dims == null) return false;
        if (dims.isEmpty()) return true;
        if (accessibleDims == null || accessibleDims.isEmpty()) return false;
        for (String accessible : accessibleDims) {
            if (accessible == null || accessible.trim().isEmpty()) continue;
            if (containsDimension(dims, accessible)) return true;
        }
        return false;
    }

    public boolean isObtainableIn(String canonicalKey, Collection<String> accessibleDims) {
        ItemKey key = parseKey(canonicalKey);
        return key != null && isObtainableIn(key, accessibleDims);
    }

    /** 单个维度是否允许采集该物品（等价于 accessibleDims 只含 {@code dimension}）。 */
    public boolean isDimensionAllowed(ItemKey key, String dimension) {
        if (dimension == null) return isObtainableIn(key, Collections.emptyList());
        return isObtainableIn(key, Collections.singletonList(dimension));
    }

    public boolean isDimensionAllowed(String canonicalKey, String dimension) {
        ItemKey key = parseKey(canonicalKey);
        return key != null && isDimensionAllowed(key, dimension);
    }

    /** enabled 条目里最小的非空 tier（排序/展示用）；不可获取或无 tier 返回 0。 */
    public int minTier(ItemKey key) {
        int min = Integer.MAX_VALUE;
        for (Entry e : findAll(key)) {
            if (e.enabled && e.tier != null) min = Math.min(min, e.tier);
        }
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    public int minTier(String canonicalKey) {
        ItemKey key = parseKey(canonicalKey);
        return key == null ? 0 : minTier(key);
    }

    /**
     * 维度复选列表候选：Overworld 永远第一，其余按 (tier, 常用顺序, 名称) 排序；
     * 覆盖配置里出现过的所有维度 + 常用维度占位 +（可用时）DimensionDef 全部维度。
     * tier 来自 GTNEI DimensionHelper 反射；不可用则 null（不根据条目 tier 猜测维度 tier）。
     */
    public List<DimensionOption> dimensionChoices() {
        List<DimensionOption> cachedChoices = dimensionChoicesCache;
        if (cachedChoices != null) return cachedChoices;
        List<DimensionOption> built = buildDimensionChoices();
        dimensionChoicesCache = built;
        return built;
    }

    /** 维度名清单（{@link #dimensionChoices()} 的名称部分，顺序一致）。 */
    public List<String> knownDimensions() {
        List<DimensionOption> choices = dimensionChoices();
        List<String> names = new ArrayList<>(choices.size());
        for (DimensionOption o : choices) names.add(o.name);
        return Collections.unmodifiableList(names);
    }

    /** 已知 tier 的维度 → tier（LinkedHashMap，顺序同 {@link #dimensionChoices()}）。 */
    public Map<String, Integer> dimensionTiers() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (DimensionOption o : dimensionChoices()) {
            if (o.tier != null) out.put(o.name, o.tier);
        }
        return Collections.unmodifiableMap(out);
    }

    // ---------------------------------------------------------------------
    //  序列化 / 保存
    // ---------------------------------------------------------------------

    /** 当前实例的规范 JSON 文本（pretty printing，UTF-8 安全）。 */
    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.addProperty("schema", SCHEMA);
        JsonArray array = new JsonArray();
        for (Entry e : entries) array.add(e.toJson());
        root.add("entries", array);
        return PRETTY.toJson(root);
    }

    /** 写回实例关联的文件（内存实例返回 false）。 */
    public boolean save() {
        return file != null && writeFile(file, toJson());
    }

    /** 写到任意文件（原子替换；失败返回 false 并告警）。 */
    public boolean save(File target) {
        return target != null && writeFile(target, toJson());
    }

    @Override
    public String toString() {
        return "GatherableResources{entries=" + entries.size() + ", enabled=" + enabledEntries.size()
                + ", generated=" + generated + ", incomplete=" + incomplete
                + (loadError != null ? ", error=" + loadError : "")
                + (file != null ? ", file=" + file : "") + "}";
    }

    // ---------------------------------------------------------------------
    //  默认生成
    // ---------------------------------------------------------------------

    /** 用运行期数据源（GT / CropsNH / 现有世界材料）生成默认条目（未合并去重前的原始收集）。 */
    public static List<Entry> generateDefaultEntries() {
        return generateDefaultEntries(RuntimeSources.INSTANCE);
    }

    /**
     * 用给定数据源生成默认条目：收集 → 按 (itemKey, source) 合并（维度并集、最小 tier、note 合并）→
     * 按 (source 序, itemKey) 稳定排序。单个数据源抛异常只跳过该来源，不影响其它来源。
     */
    public static List<Entry> generateDefaultEntries(DefaultSources sources) {
        Objects.requireNonNull(sources, "sources");
        Map<String, Entry> merged = new LinkedHashMap<>();
        appendCandidates(merged, "oreVeins", new SourceCall() {
            @Override public List<Entry> call() { return sources.oreVeins(); }
        });
        appendCandidates(merged, "smallOres", new SourceCall() {
            @Override public List<Entry> call() { return sources.smallOres(); }
        });
        appendCandidates(merged, "crops", new SourceCall() {
            @Override public List<Entry> call() { return sources.crops(); }
        });
        appendCandidates(merged, "worldMaterials", new SourceCall() {
            @Override public List<Entry> call() { return sources.worldMaterials(); }
        });
        List<Entry> out = new ArrayList<>(merged.values());
        out.sort(new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                int bySource = Integer.compare(a.source.ordinal(), b.source.ordinal());
                if (bySource != 0) return bySource;
                int byKey = a.itemKey.compareTo(b.itemKey);
                if (byKey != 0) return byKey;
                return Integer.compare(a.dimensions.size(), b.dimensions.size());
            }
        });
        return Collections.unmodifiableList(out);
    }

    private interface SourceCall {
        List<Entry> call();
    }

    private static void appendCandidates(Map<String, Entry> merged, String label, SourceCall call) {
        List<Entry> batch;
        try {
            batch = call.call();
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 默认生成来源 {} 失败，已跳过：{}", label, t.toString(), t);
            return;
        }
        if (batch == null) return;
        for (Entry e : batch) {
            if (e == null || !e.enabled) continue;
            String id = e.itemKey + "|" + e.source.id;
            Entry prior = merged.get(id);
            merged.put(id, prior == null ? e : mergeEntries(prior, e));
        }
    }

    private static Entry mergeEntries(Entry a, Entry b) {
        List<String> dims;
        if (a.dimensions.isEmpty() || b.dimensions.isEmpty()) {
            dims = Collections.emptyList();
        } else {
            dims = new ArrayList<>(a.dimensions);
            for (String d : b.dimensions) {
                if (!containsDimension(dims, d)) dims.add(d);
            }
        }
        Integer tier;
        if (a.tier == null) tier = b.tier;
        else if (b.tier == null) tier = a.tier;
        else tier = Math.min(a.tier, b.tier);
        String name = a.name != null && !a.name.isEmpty() ? a.name : b.name;
        return new Entry(a.itemKey, name, a.source, dims, tier, true, mergeNotes(a.note, b.note));
    }

    private static String mergeNotes(String a, String b) {
        String left = a == null ? "" : a.trim();
        String right = b == null ? "" : b.trim();
        if (left.isEmpty()) return right;
        if (right.isEmpty() || left.equals(right) || left.contains(right)) return left;
        if (right.contains(left)) return right;
        LinkedHashSet<String> parts = new LinkedHashSet<>();
        for (String s : left.split(";\\s*")) {
            if (!s.trim().isEmpty()) parts.add(s.trim());
        }
        for (String s : right.split(";\\s*")) {
            if (!s.trim().isEmpty()) parts.add(s.trim());
        }
        StringBuilder sb = new StringBuilder();
        int added = 0;
        for (String part : parts) {
            int extra = part.length() + (sb.length() > 0 ? 2 : 0);
            if (sb.length() > 0 && sb.length() + extra > 320) {
                return sb.append(" … (+").append(parts.size() - added).append(")").toString();
            }
            if (sb.length() > 0) sb.append("; ");
            sb.append(part);
            added++;
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    //  默认世界材料（现有 addWorldMaterials / INTRINSIC_RAW_WORLD_KEYS / RawMaterials 清单）
    // ---------------------------------------------------------------------

    private static final String[][] FIXED_WORLD_MATERIALS = {
            // 植物（原版原木 / 树苗 / 甘蔗 / IC2 树脂）
            {"minecraft:reeds@0", "Sugar Canes", "plant", "甘蔗（INTRINSIC_RAW_WORLD_KEYS）"},
            {"ic2:itemharz@0", "Sticky Resin", "plant", "植物树脂（INTRINSIC_RAW_WORLD_KEYS）"},
            {"IC2:itemHarz@0", "Sticky Resin", "plant", "植物树脂（addWorldMaterials 实际注册名）"},
            {"minecraft:log@0", "Oak Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:log@1", "Spruce Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:log@2", "Birch Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:log@3", "Jungle Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:log2@0", "Acacia Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:log2@1", "Dark Oak Log", "plant", "原木（addWorldMaterials / logWood）"},
            {"minecraft:sapling@0", "Oak Sapling", "plant", "树苗（treeSapling）"},
            {"minecraft:sapling@1", "Spruce Sapling", "plant", "树苗（treeSapling）"},
            {"minecraft:sapling@2", "Birch Sapling", "plant", "树苗（treeSapling）"},
            {"minecraft:sapling@3", "Jungle Sapling", "plant", "树苗（treeSapling）"},
            {"minecraft:sapling@4", "Acacia Sapling", "plant", "树苗（treeSapling）"},
            {"minecraft:sapling@5", "Dark Oak Sapling", "plant", "树苗（treeSapling）"},
            // 生物掉落
            {"minecraft:leather@0", "Leather", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:string@0", "String", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:feather@0", "Feather", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:bone@0", "Bone", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:slime_ball@0", "Slimeball", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:ender_pearl@0", "Ender Pearl", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:blaze_rod@0", "Blaze Rod", "drop", "生物掉落（INTRINSIC_RAW_WORLD_KEYS）"},
            // 世界方块 / 矿物 / 原版材料
            {"minecraft:cobblestone@0", "Cobblestone", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:stone@0", "Stone", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:gravel@0", "Gravel", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:sand@0", "Sand", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:sand@1", "Red Sand", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:dirt@0", "Dirt", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:clay_ball@0", "Clay Ball", "other", "世界材料（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:flint@0", "Flint", "other", "世界材料（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:netherrack@0", "Netherrack", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:soul_sand@0", "Soul Sand", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:end_stone@0", "End Stone", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:obsidian@0", "Obsidian", "other", "世界方块（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:coal@0", "Coal", "other", "世界矿物（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:redstone@0", "Redstone", "other", "世界矿物（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:glowstone_dust@0", "Glowstone Dust", "other", "世界矿物（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:quartz@0", "Nether Quartz", "other", "世界矿物（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:dye@4", "Lapis Lazuli", "other", "世界矿物（INTRINSIC_RAW_WORLD_KEYS）"},
            {"minecraft:iron_ore@0", "Iron Ore", "other", "addWorldMaterials"},
            {"minecraft:gold_ore@0", "Gold Ore", "other", "addWorldMaterials"},
            {"minecraft:diamond@0", "Diamond", "other", "addWorldMaterials"},
            {"minecraft:emerald@0", "Emerald", "other", "addWorldMaterials"},
            // 天然原始流体（INTRINSIC_RAW_WORLD_KEYS；不限维度，v1 不做油气田范围预测）
            {"fluid:water@0", "Water", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:lava@0", "Lava", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:air@0", "Air", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:oil@0", "Oil", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:naturalgas@0", "Natural Gas", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:oilheavy@0", "Heavy Oil", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:oilmedium@0", "Medium Oil", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:oillight@0", "Light Oil", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:saltwater@0", "Salt Water", "other", "世界流体（INTRINSIC_RAW_WORLD_KEYS）"},
            {"fluid:gas_natural_gas@0", "Natural Gas (GT)", "other", "世界流体（GTNH 2.9 注册名）"},
            {"fluid:liquid_light_oil@0", "Light Oil (GT)", "other", "世界流体（GTNH 2.9 注册名）"},
            {"fluid:liquid_medium_oil@0", "Medium Oil (GT)", "other", "世界流体（GTNH 2.9 注册名）"},
            {"fluid:liquid_heavy_oil@0", "Heavy Oil (GT)", "other", "世界流体（GTNH 2.9 注册名）"},
    };

    /**
     * 现有世界材料默认项：{@code INTRINSIC_RAW_WORLD_KEYS} + {@code addWorldMaterials} 附加项 +
     * 原版树苗 + OreDictionary 的 {@code logWood}/{@code treeSapling}（模组原木/树苗）。
     * 全部 dimensions 为空（不限维度，与现有 RawMaterials 的维度盲口径一致；用户可自行收紧）。
     */
    public static List<Entry> defaultWorldMaterialEntries() {
        List<Entry> out = new ArrayList<>();
        for (String[] row : FIXED_WORLD_MATERIALS) {
            Source source = Source.fromId(row[2]);
            try {
                out.add(new Entry(row[0], row[1], source == null ? Source.OTHER : source,
                        Collections.emptyList(), null, true, row[3]));
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[GatherableResources] 跳过无效默认世界材料 {}：{}", row[0], t.toString());
            }
        }
        addOreDictionaryPlants(out, "logWood", Source.PLANT, "原木（OreDictionary logWood）");
        addOreDictionaryPlants(out, "treeSapling", Source.PLANT, "树苗（OreDictionary treeSapling）");
        return out;
    }

    private static void addOreDictionaryPlants(List<Entry> out, String tag, Source source, String note) {
        try {
            if (!net.minecraftforge.oredict.OreDictionary.doesOreNameExist(tag)) return;
            List<net.minecraft.item.ItemStack> stacks =
                    net.minecraftforge.oredict.OreDictionary.getOres(tag);
            if (stacks == null || stacks.isEmpty()) return;
            for (net.minecraft.item.ItemStack stack : stacks) {
                if (stack == null) continue;
                try {
                    Entry e = GatherOreSource.entryFromStack(stack, source, Collections.emptyList(), null, note);
                    if (e != null) out.add(e);
                } catch (Throwable ignored) {
                    // 单个模组物品坏掉不影响其它条目。
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[GatherableResources] OreDictionary 枚举 {} 失败：{}", tag, t.toString());
        }
    }

    // ---------------------------------------------------------------------
    //  运行期默认数据源
    // ---------------------------------------------------------------------

    private static final class RuntimeSources implements DefaultSources {
        static final RuntimeSources INSTANCE = new RuntimeSources();

        @Override public List<Entry> oreVeins() {
            return GatherOreSource.collectVeins();
        }

        @Override public List<Entry> smallOres() {
            return GatherOreSource.collectSmallOres();
        }

        @Override public List<Entry> crops() {
            return GatherCropSource.collect();
        }

        @Override public List<Entry> worldMaterials() {
            return defaultWorldMaterialEntries();
        }

        @Override public boolean isReady() {
            try {
                return GatherOreSource.isReady() && GatherCropSource.isReady();
            } catch (Throwable t) {
                return true;
            }
        }
    }

    // ---------------------------------------------------------------------
    //  文件读写 / 缓存内部实现
    // ---------------------------------------------------------------------

    private static GatherableResources loadDefaultInternal() {
        return loadInternal(defaultFile(), true);
    }

    private static GatherableResources loadInternal(File file, boolean generateIfMissing) {
        return loadInternal(file, generateIfMissing, RuntimeSources.INSTANCE);
    }

    private static GatherableResources loadInternal(File file, boolean generateIfMissing, DefaultSources sources) {
        if (file == null) return empty();
        if (file.isFile()) {
            try {
                byte[] bytes = Files.readAllBytes(file.toPath());
                return parseJson(new String(bytes, StandardCharsets.UTF_8), file);
            } catch (IOException e) {
                GtnhRtsMod.LOG.warn("[GatherableResources] 读取 {} 失败，回退为空：{}", file, e.toString());
                return new GatherableResources(Collections.emptyList(), file, false, false,
                        "读取失败: " + e);
            } catch (Throwable t) {
                GtnhRtsMod.LOG.warn("[GatherableResources] 读取 {} 异常，回退为空：{}", file, t.toString(), t);
                return new GatherableResources(Collections.emptyList(), file, false, false,
                        "读取异常: " + t);
            }
        }
        if (!generateIfMissing) return empty();
        if (sources == null) sources = RuntimeSources.INSTANCE;
        List<Entry> generatedEntries;
        boolean ready;
        try {
            generatedEntries = generateDefaultEntries(sources);
            ready = sources.isReady();
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 生成默认可获取资源失败：{}", t.toString(), t);
            return new GatherableResources(Collections.emptyList(), file, true, true,
                    "默认生成失败: " + t);
        }
        GatherableResources result = new GatherableResources(generatedEntries, file, true, false, null);
        if (!ready) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 运行期矿脉/作物数据尚未就绪，暂不写入 {}（下次调用重试）。",
                    file);
            return new GatherableResources(generatedEntries, file, true, true, null);
        }
        boolean wrote = writeFile(file, result.toJson());
        if (!wrote) {
            return new GatherableResources(generatedEntries, file, true, true, "写入默认配置失败");
        }
        GtnhRtsMod.LOG.info("[GatherableResources] 已生成默认可获取资源 {}（{} 条，enabled {} 条）。",
                file, generatedEntries.size(), result.enabledEntries.size());
        return result;
    }

    private static GatherableResources error(File sourceFile, String message) {
        GtnhRtsMod.LOG.warn("[GatherableResources] 配置文件 {} 无效（{}），回退为空且不覆盖原文件。",
                sourceFile, message);
        return new GatherableResources(Collections.emptyList(), sourceFile, false, false, message);
    }

    private static boolean writeFile(File file, String json) {
        if (file == null || json == null) return false;
        Path tmp = null;
        try {
            File absolute = file.getAbsoluteFile();
            File parent = absolute.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                GtnhRtsMod.LOG.warn("[GatherableResources] 无法创建配置目录 {}", parent);
                return false;
            }
            tmp = new File(parent, absolute.getName() + ".tmp").toPath();
            Files.write(tmp, json.getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp, absolute.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, absolute.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[GatherableResources] 写入 {} 失败：{}", file, t.toString(), t);
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    // ---------------------------------------------------------------------
    //  JSON 解析小工具 / 维度工具
    // ---------------------------------------------------------------------

    private static Entry parseEntry(JsonElement el) {
        if (el == null || !el.isJsonObject()) return null;
        try {
            JsonObject o = el.getAsJsonObject();
            String rawKey = asString(o.get("itemKey"));
            if (rawKey == null || rawKey.trim().isEmpty()) return null;
            ItemKey parsed = parseKey(rawKey);
            if (parsed == null) return null;
            String name = asString(o.get("name"));
            Source source = Source.fromId(asString(o.get("source")));
            if (source == null) {
                GtnhRtsMod.LOG.warn("[GatherableResources] 条目 {} 的 source '{}' 未知，按 other 处理。",
                        rawKey, asString(o.get("source")));
                source = Source.OTHER;
            }
            List<String> dims = parseDimensions(o.get("dimensions"));
            Integer tier = asInt(o.get("tier"));
            Boolean enabled = asBoolean(o.get("enabled"));
            String note = asString(o.get("note"));
            return new Entry(parsed.canonicalKey(), name, source, dims, tier,
                    enabled == null || enabled, note);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ItemKey parseKey(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return ItemKey.fromCanonicalKey(trimmed);
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<String> parseDimensions(JsonElement el) {
        if (el == null || el.isJsonNull()) return Collections.emptyList();
        List<String> raw = new ArrayList<>();
        if (el.isJsonArray()) {
            for (JsonElement d : el.getAsJsonArray()) {
                if (d != null && d.isJsonPrimitive()) raw.add(d.getAsString());
            }
        } else if (el.isJsonPrimitive()) {
            String s = el.getAsString();
            if (s != null) {
                for (String part : s.split("[,;]")) raw.add(part);
            }
        }
        return sanitizeDimensions(raw);
    }

    private static String asString(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        try {
            return el.getAsString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static Integer asInt(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        try {
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isNumber()) return p.getAsInt();
                if (p.isString()) {
                    String s = p.getAsString().trim();
                    if (s.isEmpty()) return null;
                    return Integer.parseInt(s);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Boolean asBoolean(JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        try {
            if (el.isJsonPrimitive()) {
                JsonPrimitive p = el.getAsJsonPrimitive();
                if (p.isBoolean()) return p.getAsBoolean();
                if (p.isString()) {
                    String s = p.getAsString().trim().toLowerCase(Locale.ROOT);
                    if ("true".equals(s) || "yes".equals(s) || "1".equals(s)) return Boolean.TRUE;
                    if ("false".equals(s) || "no".equals(s) || "0".equals(s)) return Boolean.FALSE;
                }
                if (p.isNumber()) return p.getAsInt() != 0;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 归一化维度名：去首尾空白、转小写、去空白/下划线/连字符；用于大小写不敏感匹配。 */
    static String normalizeDimension(String dim) {
        if (dim == null) return "";
        String lower = dim.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == ' ' || c == '_' || c == '-') continue;
            sb.append(c);
        }
        return sb.toString();
    }

    private static boolean containsDimension(Collection<String> dims, String candidate) {
        String wanted = normalizeDimension(candidate);
        if (wanted.isEmpty()) return false;
        for (String d : dims) {
            if (normalizeDimension(d).equals(wanted)) return true;
        }
        return false;
    }

    private static List<String> sanitizeDimensions(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        LinkedHashMap<String, String> dedup = new LinkedHashMap<>();
        for (String d : raw) {
            if (d == null) continue;
            String trimmed = d.trim();
            if (trimmed.isEmpty()) continue;
            if ("*".equals(trimmed) || "any".equalsIgnoreCase(trimmed)) return Collections.emptyList();
            String norm = normalizeDimension(trimmed);
            if (!norm.isEmpty()) dedup.putIfAbsent(norm, trimmed);
        }
        if (dedup.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(dedup.values()));
    }

    private List<DimensionOption> buildDimensionChoices() {
        LinkedHashMap<String, String> names = new LinkedHashMap<>();
        for (String n : COMMON_DIMENSIONS) names.putIfAbsent(normalizeDimension(n), n);
        for (String n : GatherOreSource.dimensionDisplayNames()) {
            if (n != null && !n.trim().isEmpty()) names.putIfAbsent(normalizeDimension(n), n.trim());
        }
        // 覆盖配置里出现过的所有维度（不限维度的条目不产生维度名）。
        for (Entry e : entries) {
            for (String d : e.dimensions) {
                if (d != null && !d.trim().isEmpty()) names.putIfAbsent(normalizeDimension(d), d.trim());
            }
        }
        Map<String, Integer> tiers = GatherOreSource.dimensionTiers();
        final List<String> commonOrder = COMMON_DIMENSIONS;
        List<DimensionOption> options = new ArrayList<>(names.size());
        for (String display : names.values()) {
            options.add(new DimensionOption(display, tiers.get(normalizeDimension(display))));
        }
        options.sort(new Comparator<DimensionOption>() {
            @Override public int compare(DimensionOption a, DimensionOption b) {
                boolean aOver = "overworld".equals(normalizeDimension(a.name));
                boolean bOver = "overworld".equals(normalizeDimension(b.name));
                if (aOver != bOver) return aOver ? -1 : 1;
                int at = a.tier == null ? Integer.MAX_VALUE : a.tier;
                int bt = b.tier == null ? Integer.MAX_VALUE : b.tier;
                if (at != bt) return Integer.compare(at, bt);
                int ai = commonOrder.indexOf(a.name);
                int bi = commonOrder.indexOf(b.name);
                if (ai != bi) {
                    if (ai < 0) return 1;
                    if (bi < 0) return -1;
                    return Integer.compare(ai, bi);
                }
                return a.name.compareToIgnoreCase(b.name);
            }
        });
        return Collections.unmodifiableList(options);
    }
}
