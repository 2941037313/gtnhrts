package com.gtnhrts.api.ui;

import com.gtnhrts.ai.AiToolSchema;
import com.gtnhrts.production.recipe.ItemKey;
import cpw.mods.fml.common.Loader;
import net.minecraftforge.fluids.FluidRegistry;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Search one catalogue and the live storage snapshot with identical rules. */
public final class InventoryQuery {
    private final String mod;
    private final String text;
    private final String[] tokens;
    private final Map<String, Boolean> modMatches = new HashMap<>();

    private InventoryQuery(String mod, String text) {
        this.mod = mod;
        this.text = AiToolSchema.normalizeSearchText(text);
        this.tokens = this.text.indexOf(' ') >= 0 ? this.text.split("\\s+") : null;
    }

    public static InventoryQuery parse(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!value.startsWith("@")) return new InventoryQuery("", value);
        int space = 1;
        while (space < value.length() && !Character.isWhitespace(value.charAt(space))) space++;
        return new InventoryQuery(value.substring(1, space).toLowerCase(Locale.ROOT), value.substring(space).trim());
    }

    public boolean empty() { return mod.isEmpty() && text.isEmpty(); }

    /** Forge uses a synthetic "fluid:" item key. NEI filters fluids by their registered owner. */
    public static String owner(ItemKey key) {
        String id = key.registryId;
        if (key.isFluid() || key.isSmelteryFluid()) {
            try {
                var fluid = FluidRegistry.getFluid(key.isFluid() ? key.getFluidName() : key.getSmelteryFluidName());
                if (fluid != null) id = FluidRegistry.getDefaultFluidName(fluid);
            } catch (RuntimeException | LinkageError unavailable) {
                // A plan can reference an absent fluid. Leave its original namespace searchable.
            }
        }
        int separator = id.indexOf(':');
        return separator > 0 ? id.substring(0, separator) : id;
    }

    public boolean acceptsMod(ItemKey key) {
        if (mod.isEmpty()) return true;
        String owner = owner(key);
        return modMatches.computeIfAbsent(owner, name -> {
            if (name.toLowerCase(Locale.ROOT).contains(mod)) return true;
            try {
                var container = Loader.instance().getIndexedModList().get(name);
                return container != null && container.getName().toLowerCase(Locale.ROOT).contains(mod);
            } catch (RuntimeException | LinkageError unavailable) {
                return false;
            }
        });
    }

    public boolean matches(ItemKey key, boolean pattern, int stock) {
        return text.isEmpty() || score(AiToolSchema.normalizeSearchText(key.displayName),
                key.registryId.toLowerCase(Locale.ROOT), key.canonicalKey().toLowerCase(Locale.ROOT), pattern, stock) > 0;
    }

    int score(String display, String registry, String canonical, boolean craftable, int count) {
        if (text.isEmpty()) return count > 0 ? 2 : 1;
        int score = AiToolSchema.scorePreNormalizedItemSearchMatch(text, tokens, display, registry, canonical, craftable, count);
        if (score > 0 || display == null || tokens != null || !hasChinese(display)) return score;
        return ChineseSearch.contains(display, text) ? 2400 : 0;
    }

    private static boolean hasChinese(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) >= '\u3400' && value.charAt(i) <= '\u9fff') return true;
        }
        return false;
    }

    /** Optional integrations must never make the terminal depend on a particular NEC distribution. */
    private static final class ChineseSearch {
        private static MethodHandle matcher = load();

        private static MethodHandle load() {
            var lookup = MethodHandles.publicLookup();
            try {
                if (Loader.isModLoaded("nechar")) {
                    var type = Class.forName("net.moecraft.nechar.NecharUtils");
                    var fn = lookup.findStatic(type, "contain",
                            MethodType.methodType(boolean.class, String.class, String.class, Boolean.class));
                    return MethodHandles.insertArguments(fn, 2, Boolean.TRUE);
                }
                if (Loader.isModLoaded("nech")) {
                    var type = Class.forName("com.asdflj.nech.API");
                    var instance = type.getField("INSTANCE").get(null);
                    var fn = lookup.findVirtual(type, "contains",
                            MethodType.methodType(boolean.class, CharSequence.class, CharSequence.class, boolean.class));
                    return MethodHandles.insertArguments(fn.bindTo(instance), 2, false)
                            .asType(MethodType.methodType(boolean.class, String.class, String.class));
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
            return null;
        }

        static boolean contains(String name, String query) {
            if (matcher == null) return false;
            try {
                return (boolean) matcher.invokeExact(name, query);
            } catch (Throwable failure) {
                if (failure instanceof VirtualMachineError e) throw e;
                matcher = null;
                return false;
            }
        }
    }
}
