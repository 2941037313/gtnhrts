package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.CrucibleRecipeInfo;
import com.gtnhrts.features.thaumcraft.AspectInventoryIndex.Source;
import com.gtnhrts.features.thaumcraft.Tc4CrucibleAutoController.CruciblePlanner;
import com.gtnhrts.production.execution.ProductionInventory;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/** TC4 炼金与蒸馏共享的玩家授权。界面增量索引与开工核算相互独立，执行时不相信旧快照。 */
public final class Tc4AspectMaterials {
    private static final Tc4AspectMaterials INSTANCE = new Tc4AspectMaterials();
    private static final Snapshot EMPTY = new Snapshot(List.of(), Map.of(), false, 0, 0, 0);

    public record AspectInfo(String tag, String name, int color, ResourceLocation icon) {}
    public record Material(ItemKey key, int stock, int amount, Map<String, Integer> aspects,
                           boolean selected, boolean eligible) {}
    public record Snapshot(List<AspectInfo> aspects, Map<String, List<Material>> rows,
                           boolean loading, int scanned, int total, int revision) {
        public List<Material> rows(String tag) { return tag == null ? List.of() : rows.getOrDefault(tag, List.of()); }
    }

    private WeakReference<Object> world = new WeakReference<>(null);
    private UUID player;
    private AspectSelectionStore store;
    private AspectInventoryIndex index;
    private List<AspectInfo> registry;
    private String language;
    private Snapshot snapshot;
    private int revision;
    private int accessRevision;
    private long nextPoll;
    private long nextPublish;
    private long nextScan;

    private Tc4AspectMaterials() {}
    public static Tc4AspectMaterials get() { return INSTANCE; }

    private boolean bind(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null || mc.mcDataDir == null
                || !ThaumcraftMagicBridge.isAvailable()) return false;
        UUID id = mc.thePlayer.getUniqueID();
        if (id == null) return false;
        if (world.get() == mc.theWorld && id.equals(player)) return store != null;
        String scope;
        if (mc.isIntegratedServerRunning()) {
            if (mc.getIntegratedServer() == null) return false;
            String folder = mc.getIntegratedServer().getFolderName();
            if (folder == null || folder.isBlank()) return false;
            scope = "sp:" + folder;
        } else {
            ServerData server = mc.func_147104_D();
            if (server == null || server.serverIP == null || server.serverIP.isBlank()) return false;
            scope = "mp:" + server.serverIP;
        }
        world = new WeakReference<>(mc.theWorld);
        player = id;
        store = null;
        index = new AspectInventoryIndex();
        registry = null;
        snapshot = null;
        try {
            store = new AspectSelectionStore(mc.mcDataDir.toPath().resolve("config/gtnhrts/tc4-aspect-materials"),
                    scope, player);
            return true;
        } catch (IOException | SecurityException ex) {
            GtnhRtsMod.LOG.warn("Cannot load TC4 aspect permissions, automatic feeding disabled", ex);
            return false;
        }
    }

    /** 仅在材料界面打开时调用。TC4 与物品注册表查询必须在游戏线程执行。 */
    public Snapshot snapshot(Minecraft mc) {
        if (!bind(mc)) return EMPTY;
        String lang = mc.gameSettings == null ? "" : mc.gameSettings.language;
        if (registry == null || !Objects.equals(lang, language)) {
            language = lang;
            registry = readRegistry();
            index = new AspectInventoryIndex();
            snapshot = null;
        }
        long now = System.nanoTime();
        int access = StorageAccessConfig.get().getRevision();
        boolean changed = false;
        if (snapshot == null || now >= nextPoll || access != accessRevision) {
            accessRevision = access;
            nextPoll = now + 250_000_000L;
            changed = index.replace(StationRegistry.get().getAvailableStockReadOnly(mc.thePlayer),
                    store.selections(), unsafeInventory(mc));
        }
        boolean scanning = index.loading();
        if (scanning && (snapshot == null || now >= nextScan)) {
            nextScan = now + 8_000_000L;
            index.advance(Tc4AspectMaterials::inspect, 24, 1_500_000L);
        }
        if (snapshot == null || changed || scanning && (!index.loading() || now >= nextPublish)) {
            nextPublish = now + 150_000_000L;
            Map<String, AspectInfo> all = new LinkedHashMap<>();
            for (AspectInfo info : registry) all.put(info.tag(), info);
            // 即使卸载附属模组，失效的勾选也能取消。
            for (String tag : store.selections().keySet()) {
                all.putIfAbsent(tag, new AspectInfo(tag, tag, 0xFFFFFF, null));
            }
            snapshot = new Snapshot(List.copyOf(all.values()), index.rows(), index.loading(), index.scanned(),
                    index.total(), ++revision);
        }
        return snapshot;
    }

    static List<AspectInfo> readRegistry() {
        try {
            return readRegistry(Class.forName("thaumcraft.api.aspects.Aspect"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    static List<AspectInfo> readRegistry(Class<?> type) throws ReflectiveOperationException {
        Map<?, ?> registry = (Map<?, ?>) type.getField("aspects").get(null);
        Method getTag = type.getMethod("getTag");
        Method getName = type.getMethod("getName");
        Method getDescription = type.getMethod("getLocalizedDescription");
        Method getColor = type.getMethod("getColor");
        Method getImage = type.getMethod("getImage");
        Map<String, AspectInfo> result = new LinkedHashMap<>();
        for (Object aspect : registry.values()) {
            if (!type.isInstance(aspect)) continue;
            try {
                String tag = ((String) getTag.invoke(aspect)).toLowerCase(Locale.ROOT);
                if (tag.isBlank()) continue;
                String name = (String) getName.invoke(aspect);
                // TC4 的 getName() 只是拉丁 tag 首字母大写。本地化名来自 tc.aspect.<tag>。
                try {
                    String local = (String) getDescription.invoke(aspect);
                    if (local != null && !local.isBlank() && !local.startsWith("tc.aspect.")) name = local;
                } catch (ReflectiveOperationException | LinkageError ignored) {}
                int color = ((Number) getColor.invoke(aspect)).intValue();
                ResourceLocation icon = (ResourceLocation) getImage.invoke(aspect);
                result.put(tag, new AspectInfo(tag, name == null || name.isBlank() ? tag : name, color, icon));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // 单个附属模组的异常条目不应让整张表消失。
            }
        }
        return List.copyOf(result.values());
    }

    public boolean setSelected(Minecraft mc, String tag, ItemKey key, boolean selected) {
        if (!bind(mc) || tag == null || !AspectSelectionStore.concrete(key)) return false;
        if (selected) {
            Source source = inspect(key);
            if (!source.eligible() || source.aspects().getOrDefault(tag, 0) <= 0) return false;
        }
        try {
            if (!store.set(tag, key, selected)) return false;
            snapshot = null;
            return true;
        } catch (IOException | SecurityException ex) {
            GtnhRtsMod.LOG.warn("Cannot save TC4 aspect permissions", ex);
            return false;
        }
    }

    public boolean isSelected(Minecraft mc, String tag, ItemKey key) {
        return bind(mc) && store.contains(tag, key);
    }

    public boolean allows(Minecraft mc, ItemKey key, Map<String, Integer> deficit) {
        if (!bind(mc) || !AspectSelectionStore.concrete(key)) return false;
        Source source = inspect(key);
        return source.eligible() && AspectFeedPlanner.allows(key, source.aspects(), deficit, store.selections());
    }

    public boolean allows(Minecraft mc, ItemStack stack, Map<String, Integer> deficit) {
        if (!bind(mc) || CruciblePlanner.isProtectedFeedStack(stack)) return false;
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        return AspectSelectionStore.concrete(key) && AspectFeedPlanner.allows(key,
                ThaumcraftMagicBridge.getItemAspects(stack), deficit, store.selections());
    }

    public List<ItemKey> plan(Minecraft mc, Map<String, Integer> deficit, List<ItemKey> protectedKeys,
                              CrucibleRecipeInfo recipe) {
        return plan(mc, deficit, protectedKeys, recipe, Map.of());
    }

    public List<ItemKey> plan(Minecraft mc, Map<String, Integer> deficit, List<ItemKey> protectedKeys,
                              CrucibleRecipeInfo recipe, Map<ItemKey, Integer> reserved) {
        return plan(mc, deficit, protectedKeys, recipe, reserved, null);
    }

    /** protectedKeys 按原有矿辞等价整类禁用。reserved 只扣严格相同物品的预留数量。 */
    public List<ItemKey> plan(Minecraft mc, Map<String, Integer> deficit, List<ItemKey> protectedKeys,
                              CrucibleRecipeInfo recipe, Map<ItemKey, Integer> reserved,
                              Predicate<Map<String, Integer>> allowedYield) {
        if (!bind(mc) || deficit == null || deficit.isEmpty() || store.selections().isEmpty()) return List.of();
        Map<ItemKey, Integer> available = StationRegistry.get().getAvailableStockReadOnly(mc.thePlayer);
        Map<ItemKey, Integer> unavailable = unsafeInventory(mc);
        if (reserved != null) reserved.forEach((key, count) -> {
            if (key != null && count != null && count > 0) ItemKey.mergeStock(unavailable, key, count);
        });
        return choose(deficit, available, store.selections(), protectedKeys, recipe, unavailable, allowedYield,
                Tc4AspectMaterials::inspect);
    }

    static List<ItemKey> choose(Map<String, Integer> deficit, Map<ItemKey, Integer> available,
                                Map<String, Set<ItemKey>> selections, List<ItemKey> protectedKeys,
                                CrucibleRecipeInfo recipe, Map<ItemKey, Integer> reserved,
                                Predicate<Map<String, Integer>> allowedYield, Function<ItemKey, Source> lookup) {
        Set<String> duplicated = CruciblePlanner.extractDuplicatedMetalNames(recipe);
        Map<ItemKey, Integer> counts = new HashMap<>();
        Map<ItemKey, Map<String, Integer>> aspects = new HashMap<>();
        Set<ItemKey> requested = new LinkedHashSet<>();
        deficit.forEach((tag, amount) -> {
            if (tag != null && amount != null && amount > 0) requested.addAll(selections.getOrDefault(tag, Set.of()));
        });
        for (ItemKey key : requested) {
            int reserve = reserved == null ? 0 : Math.max(0, reserved.getOrDefault(key, 0));
            int count = available.getOrDefault(key, 0) - reserve;
            if (count <= 0 || !AspectSelectionStore.concrete(key)
                    || CruciblePlanner.isProtectedFeedItem(key, null)) continue;
            Source source = lookup.apply(key);
            ItemKey item = source.key();
            if (!source.eligible() || !key.equals(item) || CruciblePlanner.isProtectedFeedItem(item, protectedKeys)
                    || CruciblePlanner.isSameMetalHighValueForm(item, duplicated)) continue;
            Map<String, Integer> yields = source.aspects();
            if (recipe == null && yields.values().stream().mapToLong(Integer::longValue).sum() > EssentiaBatch.MAX_VIS) continue;
            if (allowedYield != null && !allowedYield.test(yields)) continue;
            counts.put(item, count);
            aspects.put(item, yields);
        }
        return AspectFeedPlanner.plan(deficit, counts, aspects, selections);
    }

    private static Source inspect(ItemKey key) {
        try {
            ItemStack sample = ItemKeyAdapter.toStack(key, 1);
            ItemKey actual = ItemKeyAdapter.fromStack(sample);
            if (key.equals(actual)) {
                return new Source(actual, ThaumcraftMagicBridge.getItemAspects(sample),
                        !CruciblePlanner.isProtectedFeedItem(key, null) && !CruciblePlanner.isProtectedFeedStack(sample));
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return new Source(key, Map.of(), false);
    }

    /** 普通 ItemKey 可能合并同 ID 的改名、附魔等物品，玩家背包中可见的受保护份额先从总数扣除。 */
    private static Map<ItemKey, Integer> unsafeInventory(Minecraft mc) {
        Map<ItemKey, Integer> excluded = new HashMap<>();
        for (ItemStack stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
            if (stack == null || stack.stackSize <= 0 || !CruciblePlanner.isProtectedFeedStack(stack)) continue;
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key != null) ItemKey.mergeStock(excluded, key, stack.stackSize);
        }
        return excluded;
    }
}
