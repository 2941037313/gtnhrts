package com.gtnhrts.rts.automation.search;

import com.gtnhrts.rts.autocore.search.SearchIndexSource;
import com.gtnhrts.rts.autocore.search.SearchRecord;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Best-effort read-only vanilla item/fluid registry probe. Missing classes/registries return an
 * empty list (never throws); recipe/machine/page/blueprint sources are intentionally supplied by
 * their owning registries because no stable vanilla registry exists for them. Reflection keeps
 * the pure core free of Minecraft types and degrades explicitly without a client bootstrap.
 */
public final class MinecraftRegistrySearchSource implements SearchIndexSource {
    private final List<SearchRecord> recipes;
    private final List<SearchRecord> machines;
    private final List<SearchRecord> pages;
    private final List<SearchRecord> blueprints;

    public MinecraftRegistrySearchSource() {
        this(List.of(), List.of(), List.of(), List.of());
    }

    /** Optional public records from P050/P054/page/blueprint owners (no private data). */
    public MinecraftRegistrySearchSource(List<SearchRecord> recipes, List<SearchRecord> machines,
            List<SearchRecord> pages, List<SearchRecord> blueprints) {
        this.recipes = recipes == null ? List.of() : List.copyOf(recipes);
        this.machines = machines == null ? List.of() : List.copyOf(machines);
        this.pages = pages == null ? List.of() : List.copyOf(pages);
        this.blueprints = blueprints == null ? List.of() : List.copyOf(blueprints);
    }

    @Override
    public List<SearchRecord> items() {
        return readItems();
    }

    @Override
    public List<SearchRecord> fluids() {
        return readFluids();
    }

    @Override
    public List<SearchRecord> recipes() {
        return recipes;
    }

    @Override
    public List<SearchRecord> machines() {
        return machines;
    }

    @Override
    public List<SearchRecord> pages() {
        return pages;
    }

    @Override
    public List<SearchRecord> blueprints() {
        return blueprints;
    }

    private static List<SearchRecord> readItems() {
        List<SearchRecord> result = new ArrayList<>();
        try {
            Object registry = staticValue("net.minecraft.item.Item", "itemRegistry", "field_150901_e");
            for (Object[] entry : entries(registry)) {
                String registryName = String.valueOf(entry[0]);
                Object item = entry[1];
                if (item == null || registryName.isEmpty()) {
                    continue;
                }
                String unlocalized = invokeString(item, "getUnlocalizedName", "func_77658_a");
                String translated = unlocalized.isBlank() ? "" : translate(unlocalized + ".name");
                List<String> names = new ArrayList<>();
                if (!translated.isBlank() && !translated.equals(unlocalized + ".name") && translated.length() <= 256) {
                    names.add(translated);
                }
                if (!unlocalized.isBlank()) {
                    names.add(unlocalized);
                }
                names.add(registryName);
                result.add(new SearchRecord("item", registryName, names, namespace(registryName),
                        registryName, "item"));
            }
        } catch (Throwable unavailable) {
            return List.of();
        }
        return List.copyOf(result);
    }

    private static List<SearchRecord> readFluids() {
        List<SearchRecord> result = new ArrayList<>();
        try {
            Object registry = staticValue("net.minecraftforge.fluids.FluidRegistry", "fluids", "fluidRegistry");
            if (registry == null) {
                Class<?> type = Class.forName("net.minecraftforge.fluids.FluidRegistry");
                Method method = find(type, "getRegisteredFluids");
                registry = method == null ? null : method.invoke(null);
            }
            for (Object[] entry : entries(registry)) {
                String name = entry[1] == null ? "" : invokeString(entry[1], "getName", "func_145770_a");
                if (name.isBlank()) {
                    name = String.valueOf(entry[0]);
                }
                if (entry[0] == null && name.isBlank()) {
                    continue;
                }
                String registryName = entry[0] == null ? name : String.valueOf(entry[0]);
                String id = "fluid:" + registryName;
                result.add(new SearchRecord("fluid", id, List.of(name, registryName), namespace(registryName),
                        id, "fluid"));
            }
        } catch (Throwable unavailable) {
            return List.of();
        }
        return List.copyOf(result);
    }

    private static List<Object[]> entries(Object registry) {
        List<Object[]> list = new ArrayList<>();
        if (registry instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                list.add(new Object[] {entry.getKey(), entry.getValue()});
            }
        } else if (registry instanceof Iterable<?> iterable) {
            Method nameForObject = null;
            for (String name : List.of("getNameForObject", "func_148750_c")) {
                try {
                    nameForObject = registry.getClass().getMethod(name, Object.class);
                    break;
                } catch (NoSuchMethodException missing) { /* Try the other mapping. */ }
            }
            if (nameForObject == null) return list;
            for (Object item : iterable) {
                try {
                    Object key = nameForObject.invoke(registry, item);
                    if (key != null) list.add(new Object[] {key, item});
                } catch (ReflectiveOperationException unavailable) { /* Ignore an unreadable entry. */ }
            }
        }
        return list;
    }

    private static Object staticValue(String className, String... fields) throws Exception {
        Class<?> type = Class.forName(className);
        for (String name : fields) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(null);
                if (value != null) {
                    return value;
                }
            } catch (NoSuchFieldException ignored) {
                // Try mapped/alternate names or optional mod registry.
            }
        }
        return null;
    }

    private static Method find(Class<?> type, String... names) {
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                if (method.getParameterCount() == 0) {
                    return method;
                }
            } catch (NoSuchMethodException ignored) {
                // Optional API name.
            }
        }
        return null;
    }

    private static String invokeString(Object target, String... names) {
        if (target == null) {
            return "";
        }
        Method method = find(target.getClass(), names);
        if (method == null) {
            return "";
        }
        try {
            Object value = method.invoke(target);
            return value == null ? "" : String.valueOf(value);
        } catch (Throwable unavailable) {
            return "";
        }
    }

    private static String translate(String key) {
        if (key == null || key.isBlank()) {
            return "";
        }
        try {
            Class<?> type = Class.forName("net.minecraft.util.StatCollector");
            for (Method method : type.getMethods()) {
                if (method.getParameterCount() == 1 && method.getParameterTypes()[0] == String.class
                        && method.getReturnType() == String.class
                        && (method.getName().equals("translateToLocal") || method.getName().equals("func_74838_a"))) {
                    Object value = method.invoke(null, key);
                    return value == null ? "" : String.valueOf(value);
                }
            }
        } catch (Throwable unavailable) {
            return "";
        }
        return "";
    }

    private static String namespace(String registryName) {
        int colon = registryName.indexOf(':');
        return (colon > 0 ? registryName.substring(0, colon) : "minecraft").toLowerCase(Locale.ROOT);
    }
}
