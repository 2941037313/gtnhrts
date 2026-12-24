package com.gtnhrts.forge.discover;

import com.gtnhrts.forge.CoreModule;
import com.gtnhrts.forge.R2Runtime;
import com.gtnhrts.rts.api.module.ModuleDescriptor;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.api.module.RtsModule;
import com.gtnhrts.rts.api.module.RtsModuleType;
import com.gtnhrts.rts.core.module.registry.ModuleApi;
import com.gtnhrts.rts.core.module.registry.ModuleCandidate;
import com.gtnhrts.rts.core.module.registry.ModuleFactory;
import cpw.mods.fml.common.discovery.ASMDataTable;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** ASM-based discovery of {@link RtsModuleType}; no central module list is maintained here. */
public final class RtsModuleDiscovery {

    public List<ModuleCandidate> discover(ASMDataTable asmData, R2Runtime runtime) {
        Objects.requireNonNull(asmData, "asmData");
        Objects.requireNonNull(runtime, "runtime");
        List<ASMDataTable.ASMData> entries = new ArrayList<>(
                asmData.getAll(RtsModuleType.class.getName()));
        entries.sort(Comparator.comparing(ASMDataTable.ASMData::getClassName));
        List<ModuleCandidate> candidates = new ArrayList<>(entries.size());
        for (ASMDataTable.ASMData entry : entries) {
            candidates.add(toCandidate(entry, runtime));
        }
        return List.copyOf(candidates);
    }

    private static ModuleCandidate toCandidate(ASMDataTable.ASMData entry, R2Runtime runtime) {
        String className = entry.getClassName();
        Map<String, Object> info = entry.getAnnotationInfo();
        String id = text(info.get("id"));
        String version = text(info.get("version"));
        boolean required = flag(info.get("required"), false);
        boolean defaultEnabled = flag(info.get("defaultEnabled"), false);
        Set<ModuleId> requires = new LinkedHashSet<>();
        for (String dependency : strings(info.get("requires"))) {
            requires.add(new ModuleId(dependency));
        }
        Set<String> optionalMods = new LinkedHashSet<>(strings(info.get("optionalMods")));
        ModuleDescriptor descriptor = new ModuleDescriptor(new ModuleId(id), version, ModuleSide.CLIENT,
                required, defaultEnabled, requires, optionalMods, ModuleApi.CURRENT, ModuleApi.CURRENT);
        ModuleFactory factory;
        if (CoreModule.class.getName().equals(className)) {
            factory = () -> new CoreModule(runtime);
        } else if (isLoadable(className)) {
            factory = () -> instantiate(className);
        } else {
            factory = null;
        }
        return new ModuleCandidate(descriptor, factory, className);
    }

    private static boolean isLoadable(String className) {
        try {
            Class.forName(className, false, RtsModuleDiscovery.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    private static RtsModule instantiate(String className) throws Throwable {
        Class<?> type = Class.forName(className, true, RtsModuleDiscovery.class.getClassLoader());
        if (!RtsModule.class.isAssignableFrom(type)) {
            throw new ClassCastException(className + " does not implement RtsModule");
        }
        return (RtsModule) type.getDeclaredConstructor().newInstance();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean flag(Object value, boolean fallback) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static List<String> strings(Object value) {
        if (value == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
        } else if (value instanceof String string) {
            if (!string.isEmpty()) {
                result.add(string);
            }
        } else if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                Object item = Array.get(value, i);
                if (item != null) {
                    result.add(String.valueOf(item));
                }
            }
        } else {
            result.add(String.valueOf(value));
        }
        return result;
    }
}
