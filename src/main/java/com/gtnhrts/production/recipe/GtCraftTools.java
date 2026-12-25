package com.gtnhrts.production.recipe;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * GT5U IDMetaTool01 identifies a tool by its working mode. Keep usable tools,
 * replacement choices and explicit recipe pins separate. Never enlarge a recipe's accepted inputs.
 */
public final class GtCraftTools {
    public static final String ID = "gregtech:gt.metatool.01";
    private static final String OPTION = "$craftTool/";
    private static final Map<Integer, Role> roles = new HashMap<>();

    public enum Role {
        SCREWDRIVER("螺丝刀", "Screwdriver", 22, 150,152,154,190),
        FILE("锉刀", "File", 18, 202,204,206,184),
        HARD_HAMMER("锻造锤", "Hammer", 12, 130,132,134),
        SOFT_MALLET("软锤", "Soft mallet", 14),
        WRENCH("扳手", "Wrench", 16, 120,122,124),
        WIRE_CUTTER("剪线钳", "Wire cutter", 26, 196,198,200,192),
        SAW("锯子", "Saw", 10, 110,112,114,140,142,144,188),
        CROWBAR("撬棍", "Crowbar", 20),
        MORTAR("研钵", "Mortar", 24),
        KNIFE("小刀", "Knife", 34, 36,186),
        BRANCH_CUTTER("剪枝器", "Branch cutter", 30,182),
        SCOOP("捕虫网", "Scoop", 28),
        PLUNGER("搋子", "Plunger", 44),
        ROLLING_PIN("擀面杖", "Rolling pin", 46),
        DRILL("电钻", "Drill", 100,102,104),
        SOLDERING_IRON("电烙铁", "Soldering iron", 160,162,164);

        private final String cn, en;
        public final int standard;
        public final List<Integer> variants;

        Role(String cn, String en, int standard, Integer... others) {
            this.cn = cn;
            this.en = en;
            this.standard = standard;
            var ids = new ArrayList<Integer>();
            ids.add(standard);
            Collections.addAll(ids, others);
            this.variants = List.copyOf(ids);
        }

        public String title() { return zhEn(cn, en); }
        public ItemKey key(int meta) {
            if (!variants.contains(meta)) throw new IllegalArgumentException("Unsupported variant " + meta);
            return ItemKey.of(ID, meta, nameOf(meta));
        }

        public String nameOf(int meta) {
            if (meta == 36) return zhEn("屠刀", "Butchery knife");
            if (meta >= 182 && meta <= 192) return zhEn("万能工具", "Multitool") + " · " + title();
            if (meta < 100) return title();
            int base = meta >= 202 ? 202 : meta >= 196 ? 196 : meta / 10 * 10;
            String tier = switch (meta - base) {
                case 0 -> "LV";
                case 2 -> "MV";
                default -> "HV";
            };
            String tool = switch (base) {
                case 110 -> zhEn("链锯", "Chainsaw");
                case 130 -> zhEn("气锤", "Jackhammer");
                case 140 -> zhEn("圆锯", "Buzzsaw");
                case 100,160 -> title();
                default -> zhEn("电动", "Electric ") + title();
            };
            return tool + " (" + tier + ")";
        }
    }

    static {
        for (Role role : Role.values()) for (int meta : role.variants) roles.put(meta, role);
    }

    public static Role role(ItemKey key) {
        if (key == null) return null;
        if (ID.equals(key.registryId)) return roles.get(key.meta);
        if (key.meta >= 0 && key.meta < 8 && ("gregtech:gt.ggfab.d1".equals(key.registryId)
                || "ggfab:gt.ggfab.d1".equals(key.registryId))) {
            return switch (key.meta) {
                case 0 -> Role.FILE;
                case 1 -> Role.WRENCH;
                case 2 -> Role.CROWBAR;
                case 3 -> Role.WIRE_CUTTER;
                case 4 -> Role.HARD_HAMMER;
                case 5 -> Role.SOFT_MALLET;
                case 6 -> Role.SCREWDRIVER;
                default -> Role.SAW;
            };
        }
        return null;
    }

    /** The normal tool is the common member of a mixed ore-dictionary input. */
    public static Role roleOf(IngredientSpec input) {
        if (input == null || !input.nonConsumed || input.isProgrammedCircuit) return null;
        Role role = null;
        for (var alt : input.alternatives) {
            var found = role(alt);
            if (found == null) continue;
            if (role != null && role != found) return null;
            role = found;
        }
        return role;
    }

    public record Choice(int meta, String recipe) {
        public Choice {
            if (recipe == null) recipe = "";
        }

        public boolean matches(ItemKey item) { return item != null && item.meta == meta && ID.equals(item.registryId); }
        private String encode() { return meta + "|" + recipe; }

        private static Choice read(Role role, String value) {
            if (value == null) return null;
            int split = value.indexOf('|');
            if (split <= 0) return null;
            try {
                int meta = Integer.parseInt(value.substring(0,split));
                if (!role.variants.contains(meta)) return null;
                String recipe = value.substring(split + 1);
                if (!recipe.isEmpty() && PinnedRecipeSpec.recipeIdentityOf(recipe).isEmpty()) return null;
                return new Choice(meta, recipe);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
    }

    private final Map<Role,Choice> choices;

    public static final GtCraftTools AUTO = new GtCraftTools(Map.of());

    private GtCraftTools(Map<Role,Choice> choices) {
        this.choices = Map.copyOf(choices);
    }

    public Choice get(Role role) { return role == null ? null : choices.get(role); }
    public boolean automatic() { return choices.isEmpty(); }

    public GtCraftTools with(Role role, Choice choice) {
        if (choice != null && !role.variants.contains(choice.meta)) throw new IllegalArgumentException("Wrong tool type");
        if (java.util.Objects.equals(choices.get(role),choice)) return this;
        var copy = new EnumMap<Role,Choice>(Role.class);
        copy.putAll(choices);
        if (choice == null) copy.remove(role);
        else copy.put(role,choice);
        return copy.isEmpty() ? AUTO : new GtCraftTools(copy);
    }

    // Use the existing immutable per-order planning input. A setting is never keyed like a recipe pin,
    // so it participates in snapshot invalidation without locking a parent, favorite or tool recipe.
    Map<String,String> planningInput(Map<String,String> pins) {
        if (choices.isEmpty()) return pins;
        Map<String,String> result = new LinkedHashMap<>(pins);
        choices.forEach((role, choice) -> result.put(OPTION + role.name(),choice.encode()));
        return Collections.unmodifiableMap(result);
    }

    static GtCraftTools fromPlanningInput(Map<String,String> pins) {
        if (pins == null || pins.isEmpty()) return AUTO;
        return decode(pins, OPTION);
    }

    private static GtCraftTools decode(Map<String,String> stored, String prefix) {
        var result = new EnumMap<Role, Choice>(Role.class);
        for (var role : Role.values()) {
            var choice = Choice.read(role,stored.get(prefix + role.name()));
            if (choice != null) result.put(role,choice);
        }
        return result.isEmpty() ? AUTO : new GtCraftTools(result);
    }

    static GtCraftTools load(File path) throws IOException {
        if (path == null || !path.exists()) return AUTO;
        try (var reader = Files.newBufferedReader(path.toPath(), StandardCharsets.UTF_8)) {
            Map<String,String> saved = new com.google.gson.Gson().fromJson(reader,
                    new com.google.gson.reflect.TypeToken<Map<String,String>>() {}.getType());
            return saved == null ? AUTO : decode(saved, "");
        }
    }

    boolean save(File path) {
        Map<String,String> saved = new LinkedHashMap<>();
        for (Role role : Role.values()) if (get(role) != null) saved.put(role.name(),get(role).encode());
        return SuccessfulRecipeRoutes.writeJson(path, saved, new com.google.gson.reflect.TypeToken<Map<String,String>>() {}.getType());
    }

    String preferredRecipe(ItemKey target) {
        var choice = get(role(target));
        return choice != null && choice.matches(target) && !choice.recipe.isBlank() ? choice.recipe : null;
    }

    /** Stable ties preserve a mod's original input order. Non-GT tools and machine molds are untouched. */
    IngredientSpec forStock(IngredientSpec input, Predicate<ItemKey> pinned) {
        if (input.alternatives.size() < 2) return input;
        Role role = roleOf(input);
        if (role == null) return input;
        Choice preference = get(role);
        var copy = new ArrayList<>(input.alternatives);
        copy.sort(Comparator.comparingInt(key -> rank(key,role,preference,pinned)));
        return copy.equals(input.alternatives) ? input : IngredientSpec.tool(copy,input.label);
    }

    private static int rank(ItemKey key, Role role, Choice preference, Predicate<ItemKey> pinned) {
        if (pinned.test(key)) return 0;
        if (preference != null && preference.matches(key)) return 1;
        if (ID.equals(key.registryId) && key.meta == role.standard) return 2;
        if (ID.equals(key.registryId) && key.meta >= 100) return 4;
        return 3;
    }

    public ItemKey example(IngredientSpec input) {
        if (input == null || input.alternatives.isEmpty()) return null;
        return forStock(input, key -> false).alternatives.get(0);
    }

    /** A worn or missing hand tool is never a request to build every electric tier or a pocket tool. */
    List<ItemKey> replacements(IngredientSpec input, Set<ItemKey> visiting, Predicate<ItemKey> pinned) {
        Role role = roleOf(input);
        if (role == null) return input.alternatives;
        Choice choice = get(role);
        boolean repeating = visiting.stream().anyMatch(parent -> role(parent) == role);
        List<ItemKey> result = new ArrayList<>();
        for (var key : new LinkedHashSet<>(input.alternatives)) {
            if (RecipeSelection.matchesAnyVisiting(key,visiting)) continue;
            boolean manual = pinned.test(key);
            boolean ordinary = ID.equals(key.registryId) && key.meta == role.standard && key.meta < 100;
            if (repeating && !ordinary) continue;
            if (manual || ordinary || choice != null && choice.matches(key)
                    || !ID.equals(key.registryId) && !repeating && !SingleUseTools.isSingleUse(key)) result.add(key);
        }
        result.sort(Comparator.comparingInt(key -> rank(key,role,choice,pinned)));
        return result;
    }
}
