package com.gtnhrts.compat.botania;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.inventory.InventoryBasic;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.oredict.OreDictionary;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static com.gtnhrts.client.RtsI18n.zhEn;

/**
 * Optional Botania 1.7.10 bridge. All reflective calls here are reads or recipe predicates.
 * Only a normal player action in BotaniaAutoController may change a station or the world.
 */
public final class BotaniaBridge {
    private BotaniaBridge() {}

    public enum Kind {
        APOTHECARY("花药台", "Petal Apothecary", "petalRecipes", "TileAltar"),
        MANA_POOL("魔力池注魔", "Mana Infusion", "manaInfusionRecipes", "mana.TilePool"),
        RUNIC_ALTAR("符文祭坛", "Runic Altar", "runeAltarRecipes", "TileRuneAltar"),
        TERRA_PLATE("泰拉凝聚板", "Terrestrial Agglomeration Plate", null, "TileTerraPlate"),
        PURE_DAISY("白雏菊净化", "Pure Daisy", "pureDaisyRecipes", "TileSpecialFlower");

        public final String label;
        private final String registry, tile;

        Kind(String zh, String en, String registry, String tile) {
            label = zhEn(zh, en);
            this.registry = registry;
            this.tile = tile;
        }
    }

    public enum Catalyst {
        NONE("", ""), ALCHEMY("炼金催化器", "Alchemy Catalyst"), CONJURATION("炼造催化器", "Conjuration Catalyst");

        public final String label;
        Catalyst(String zh, String en) { label = zhEn(zh, en); }

        public boolean allows(Catalyst required) {
            return required == NONE || this == required;
        }
    }

    public static final class RecipeInfo {
        public final Kind kind;
        public final String id, requirements;
        public final ItemKey output;
        public final int outputCount, mana;
        /** One representative per slot for the UI. Repeated ingredients occupy separate slots. */
        public final List<ItemKey> inputs;
        public final List<List<ItemKey>> choices;
        public final Catalyst catalyst;
        public final ItemKey seed, waterBucket, livingrock, wand;
        public final boolean waterInput, silkTouch;

        private final Object raw;
        private final ItemStack result;
        private final Block daisyOutput;
        private final String runeId;

        private RecipeInfo(Kind kind, Object raw, int index, ItemStack result, List<List<ItemKey>> choices,
                           int mana, Catalyst catalyst, Block daisyOutput, Api api) throws ReflectiveOperationException {
            this.kind = kind;
            this.raw = raw;
            this.result = result.copy();
            this.daisyOutput = daisyOutput;
            this.output = ItemKeyAdapter.fromStack(result);
            this.outputCount = result.stackSize;
            this.choices = List.copyOf(choices);
            this.inputs = choices.stream().map(slot -> slot.get(0)).toList();
            this.id = "botania:" + kind.name() + ":" + index + ":" + output.canonicalKey();
            this.mana = mana;
            this.catalyst = catalyst;
            this.seed = kind == Kind.APOTHECARY ? key(new ItemStack(Items.wheat_seeds)) : null;
            this.waterInput = kind == Kind.PURE_DAISY && read(raw, "getInput") == Blocks.water;
            this.waterBucket = kind == Kind.APOTHECARY || waterInput ? key(new ItemStack(Items.water_bucket)) : null;
            this.silkTouch = kind == Kind.PURE_DAISY
                    && (daisyOutput == Blocks.ice || daisyOutput == Blocks.packed_ice || daisyOutput == Blocks.snow);
            this.livingrock = kind == Kind.RUNIC_ALTAR ? key(new ItemStack(api.block("livingrock"))) : null;
            this.wand = kind == Kind.RUNIC_ALTAR ? key(new ItemStack(api.item("twigWand"), 1, ItemKey.WILDCARD_META)) : null;
            this.runeId = kind == Kind.RUNIC_ALTAR ? ItemKeyAdapter.getCachedRegistryId(api.item("rune")) : "";
            this.requirements = switch (kind) {
                case APOTHECARY -> zhEn("每次加水，最后投入小麦种子", "Water, then wheat seeds to finish");
                case RUNIC_ALTAR -> zhEn("活石 + 森林法杖，收回返还的符文", "Livingrock + Wand of the Forest, collect returned runes");
                case MANA_POOL -> catalyst == Catalyst.NONE ? zhEn("普通注魔", "Normal infusion") : catalyst.label;
                case TERRA_PLATE -> zhEn("下方铺活石与青金石块，接好魔力供应", "Livingrock and lapis base, connected mana supply");
                case PURE_DAISY -> waterInput
                        ? zhEn("水桶 + 封闭空位 + 精准采集工具", "Water bucket, enclosed cell and Silk Touch tool")
                        : silkTouch ? zhEn("需精准采集工具，避免高亮度热源", "Silk Touch tool, keep away from heat")
                        : zhEn("周围八格留空，仅收取本轮放置的方块", "Leave space around the daisy, only own blocks harvested");
            };
        }

        public String displaySummary() {
            return output.displayName + " ×" + outputCount
                    + (mana > 0 ? " · " + mana + zhEn(" 魔力", " mana") : "") + " · " + requirements;
        }

        public boolean returnsRune(ItemKey item) {
            return kind == Kind.RUNIC_ALTAR && item != null && item.registryId.equals(runeId);
        }

        public boolean isWand(ItemKey item) {
            return wand != null && item != null && item.matches(wand);
        }

        public boolean isOutput(ItemStack stack) {
            return stack != null && stack.isItemEqual(result) && ItemStack.areItemStackTagsEqual(result, stack);
        }

        public ItemStack outputStack() { return result.copy(); }
        public Block purifiedBlock() { return daisyOutput; }

        public boolean isPurified(Block block, int metadata) {
            return kind == Kind.PURE_DAISY && block == daisyOutput && metadata == result.getItemDamage();
        }
    }

    public static final class StationSnapshot {
        public final BlockPos3 pos;
        public final Kind kind;
        public final String status;
        public final int mana, manaTarget, capacity;
        public final boolean water, lava, validPlatform;
        public final Catalyst catalyst;
        public final List<ItemKey> contents;

        private StationSnapshot(Api api, World world, TileEntity tile, BlockPos3 pos, Kind kind)
                throws ReflectiveOperationException {
            this.pos = pos;
            this.kind = kind;
            this.water = kind == Kind.APOTHECARY && (boolean) api.water.invoke(tile);
            this.lava = kind == Kind.APOTHECARY && (boolean) api.lava.invoke(tile);
            this.mana = api.mana.containsKey(kind) ? (int) api.mana.get(kind).invoke(tile) : 0;
            this.manaTarget = kind == Kind.RUNIC_ALTAR ? (int) api.target.invoke(tile) : 0;
            this.capacity = kind == Kind.MANA_POOL ? api.poolCapacity.getInt(tile) : 0;
            this.validPlatform = kind != Kind.TERRA_PLATE || checkPlatform(api, world, pos);
            this.catalyst = kind == Kind.MANA_POOL ? catalystUnder(api, world, pos) : Catalyst.NONE;
            var held = new ArrayList<ItemKey>();
            if ((kind == Kind.APOTHECARY || kind == Kind.RUNIC_ALTAR) && tile instanceof IInventory inv) {
                for (int i = 0; i < inv.getSizeInventory(); i++) {
                    ItemStack stack = inv.getStackInSlot(i);
                    if (stack == null) continue;
                    if (i != held.size() || stack.stackSize != 1) {
                        throw new IllegalStateException("Unexpected altar slot layout");
                    }
                    held.add(key(stack));
                }
            }
            this.contents = List.copyOf(held);
            this.status = switch (kind) {
                case APOTHECARY -> (lava ? zhEn("有岩浆", "Lava") : water ? zhEn("有水", "Water") : zhEn("缺水", "Dry"))
                        + " · " + held.size() + "/16";
                case RUNIC_ALTAR -> mana + "/" + manaTarget + zhEn(" 魔力", " mana") + " · " + held.size() + "/16";
                case MANA_POOL -> mana + zhEn(" 魔力", " mana") + (catalyst == Catalyst.NONE ? "" : " · " + catalyst.label);
                case TERRA_PLATE -> validPlatform ? mana + "/500000" + zhEn(" 魔力", " mana") : zhEn("底座不完整", "Incomplete base");
                case PURE_DAISY -> zhEn("周围八格", "Eight surrounding positions");
            };
        }
    }

    private static final class Api {
        final Class<?> api = type("api.BotaniaAPI");
        final Class<?> pureDaisy = type("common.block.subtile.SubTilePureDaisy");
        final EnumMap<Kind, Class<?>> tiles = new EnumMap<>(Kind.class);
        final EnumMap<Kind, Method> mana = new EnumMap<>(Kind.class);
        final Method subTile, target, water, lava, poolMatch, altarMatch, daisyMatch;
        final java.lang.reflect.Field poolCapacity;

        Api() throws ReflectiveOperationException {
            for (Kind kind : Kind.values()) tiles.put(kind, type("common.block.tile." + kind.tile));
            for (Kind kind : List.of(Kind.MANA_POOL, Kind.RUNIC_ALTAR, Kind.TERRA_PLATE))
                mana.put(kind, tiles.get(kind).getMethod("getCurrentMana"));
            subTile = tiles.get(Kind.PURE_DAISY).getMethod("getSubTile");
            target = tiles.get(Kind.RUNIC_ALTAR).getMethod("getTargetMana");
            water = tiles.get(Kind.APOTHECARY).getMethod("hasWater");
            lava = tiles.get(Kind.APOTHECARY).getMethod("hasLava");
            poolCapacity = tiles.get(Kind.MANA_POOL).getField("manaCap");
            poolMatch = type("api.recipe.RecipeManaInfusion").getMethod("matches", ItemStack.class);
            altarMatch = type("api.recipe.RecipePetals").getMethod("matches", IInventory.class);
            daisyMatch = type("api.recipe.RecipePureDaisy").getMethod("matches", World.class, int.class, int.class,
                    int.class, type("api.subtile.SubTileEntity"), Block.class, int.class);
        }

        private static Class<?> type(String name) throws ClassNotFoundException {
            return Class.forName("vazkii.botania." + name, false, BotaniaBridge.class.getClassLoader());
        }

        // Resolving every field of ModItems would also load unrelated optional integrations.
        Item item(String name) { return GameRegistry.findItem("Botania", name); }
        Block block(String name) { return GameRegistry.findBlock("Botania", name); }

        List<?> recipes(Kind kind) throws ReflectiveOperationException {
            return kind.registry == null ? List.of() : (List<?>) api.getField(kind.registry).get(null);
        }
    }

    private static volatile Api resolved;
    private static final Map<Kind, Catalog> catalogs = new EnumMap<>(Kind.class);
    private record Catalog(List<?> source, String language, List<RecipeInfo> recipes) {}

    /** Cache only a successful lookup. No Loader.instance(), no sticky false during pre-init. */
    private static Api api() {
        Api api = resolved;
        if (api != null) return api;
        try {
            return resolved = new Api();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    public static boolean isAvailable() { return api() != null; }

    private static Object read(Object object, String name) throws ReflectiveOperationException {
        return object.getClass().getMethod(name).invoke(object);
    }

    private static ItemKey key(ItemStack stack) {
        ItemKey item = ItemKeyAdapter.fromStack(stack);
        if (item == null) throw new IllegalArgumentException("Unregistered Botania ingredient");
        return item;
    }

    private static boolean register(Object value) {
        return !(value instanceof ItemStack stack) || !stack.hasTagCompound()
                || ItemKeyAdapter.registerExactRecipeStacks(stack);
    }

    private static List<?> ingredients(Kind kind, Object raw) throws ReflectiveOperationException {
        if (kind == Kind.APOTHECARY || kind == Kind.RUNIC_ALTAR) return (List<?>) read(raw, "getInputs");
        Object input = read(raw, "getInput");
        return input == null ? List.of() : List.of(input);
    }

    /** Called before the first inventory snapshot, so e.g. two different specialFlower tags never alias. */
    public static void prepareRecipeIdentities() {
        Api api = api();
        if (api == null) return;
        for (Kind kind : Kind.values()) {
            try {
                for (Object raw : api.recipes(kind)) {
                    if (raw == null) continue;
                    try {
                        register(read(raw, "getOutput"));
                        for (Object source : ingredients(kind, raw)) register(source);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupportedRecipe) {
                        // Dynamic third-party recipes need not have a static preview.
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError notReady) {
                // getRecipes also registers exact tags, if the optional mod is initialized later.
            }
        }
    }

    public static synchronized List<RecipeInfo> getRecipes(Kind kind) {
        Api api = api();
        if (api == null || kind == null) return List.of();
        try {
            List<?> source = api.recipes(kind);
            String lang = com.gtnhrts.client.RtsI18n.activeLanguageCode();
            Catalog cached = catalogs.get(kind);
            if (cached != null && cached.source.equals(source) && lang.equals(cached.language)) return cached.recipes;
            var recipes = new ArrayList<RecipeInfo>();
            if (kind == Kind.TERRA_PLATE) {
                // TileTerraPlate.areItemsValid checks exactly these three single items, not ore equivalents.
                Item material = api.item("manaResource");
                var slots = new ArrayList<List<ItemKey>>();
                for (int meta = 0; meta < 3; meta++) slots.add(List.of(key(new ItemStack(material, 1, meta))));
                int mana = api.tiles.get(kind).getField("MAX_MANA").getInt(null);
                recipes.add(new RecipeInfo(kind, null, 0, new ItemStack(material, 1, 4),
                        slots, mana, Catalyst.NONE, null, api));
            } else {
                Map<String, List<ItemKey>> oreCache = new LinkedHashMap<>();
                for (int i = 0; i < source.size(); i++) {
                    Object raw = source.get(i);
                    if (raw == null) continue;
                    try {
                        RecipeInfo recipe = parse(api, kind, raw, i, oreCache);
                        if (recipe != null) recipes.add(recipe);
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError invalid) {
                        GtnhRtsMod.LOG.debug("[Botania] Cannot read {} recipe {}", kind, i, invalid);
                    }
                }
            }
            List<RecipeInfo> result = List.copyOf(recipes);
            if (!result.isEmpty()) catalogs.put(kind, new Catalog(new ArrayList<>(source), lang, result));
            return result;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError notReady) {
            return List.of();
        }
    }

    private static RecipeInfo parse(Api api, Kind kind, Object raw, int index, Map<String, List<ItemKey>> ores)
            throws ReflectiveOperationException {
        // HeadRecipe mutates its output from a player-renamed name tag. There is no fixed item to promise.
        if (raw.getClass().getName().equals("vazkii.botania.common.crafting.recipe.HeadRecipe")) return null;
        Object output = read(raw, "getOutput");
        Block daisyBlock = output instanceof Block block ? block : null;
        ItemStack result = daisyBlock != null ? new ItemStack(daisyBlock, 1, (int) read(raw, "getOutputMeta"))
                : (ItemStack) output;
        if (result == null || result.getItem() == null || result.stackSize <= 0 || !register(result)) return null;
        if (kind == Kind.PURE_DAISY && (daisyBlock == null || daisyBlock.hasTileEntity(result.getItemDamage()))) return null;
        var slots = new ArrayList<List<ItemKey>>();
        for (Object input : ingredients(kind, raw)) {
            List<ItemKey> options;
            if (input instanceof String ore) {
                options = ores.computeIfAbsent(ore, name -> {
                    var keys = new LinkedHashSet<ItemKey>();
                    for (ItemStack stack : OreDictionary.getOres(name, false)) {
                        if (stack == null || stack.getItem() == null || !register(stack)) continue;
                        if (kind != Kind.PURE_DAISY || stack.getItem() instanceof ItemBlock) keys.add(key(stack));
                    }
                    return List.copyOf(keys);
                });
            } else if (input instanceof ItemStack stack && stack.getItem() != null && register(stack)) {
                options = List.of(key(stack));
            } else if (kind == Kind.PURE_DAISY && input == Blocks.water) {
                options = List.of(key(new ItemStack(Items.water_bucket)));
            } else if (input instanceof Block block && !block.getMaterial().isLiquid()
                    && Item.getItemFromBlock(block) instanceof ItemBlock) {
                options = List.of(key(new ItemStack(block, 1, ItemKey.WILDCARD_META)));
            } else {
                // No safe place/break pair for arbitrary mod fluids or virtual inputs.
                return null;
            }
            if (options.isEmpty()) return null;
            slots.add(options);
        }
        if (slots.isEmpty() || slots.size() > 16) return null;
        int mana = switch (kind) {
            case MANA_POOL -> (int) read(raw, "getManaToConsume");
            case RUNIC_ALTAR -> (int) read(raw, "getManaUsage");
            default -> 0;
        };
        if (mana < 0 || kind == Kind.RUNIC_ALTAR && mana == 0) return null;
        Catalyst required = kind == Kind.MANA_POOL ? requiredCatalyst(raw) : Catalyst.NONE;
        return new RecipeInfo(kind, raw, index, result, slots, mana, required, daisyBlock, api);
    }

    private static Catalyst requiredCatalyst(Object raw) throws ReflectiveOperationException {
        if ((boolean) read(raw, "isAlchemy")) return Catalyst.ALCHEMY;
        if ((boolean) read(raw, "isConjuration")) return Catalyst.CONJURATION;
        return Catalyst.NONE;
    }

    private static Catalyst catalystUnder(Api api, World world, BlockPos3 pos) throws ReflectiveOperationException {
        Block below = world.getBlock(pos.x, pos.y - 1, pos.z);
        if (below == api.block("alchemyCatalyst")) return Catalyst.ALCHEMY;
        if (below == api.block("conjurationCatalyst")) return Catalyst.CONJURATION;
        return Catalyst.NONE;
    }

    private static boolean checkPlatform(Api api, World world, BlockPos3 pos) throws ReflectiveOperationException {
        Block livingrock = api.block("livingrock");
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                BlockPos3 base = pos.offset(x, -1, z);
                if (!world.blockExists(base.x, base.y, base.z)) return false;
                Block expected = Math.abs(x) == Math.abs(z) ? livingrock : Blocks.lapis_block;
                if (world.getBlock(base.x, base.y, base.z) != expected) return false;
            }
        }
        return true;
    }

    private static boolean isKind(Api api, Kind kind, TileEntity tile) throws ReflectiveOperationException {
        return tile != null && !tile.isInvalid() && api.tiles.get(kind).isInstance(tile)
                && (kind != Kind.PURE_DAISY || api.pureDaisy.isInstance(api.subTile.invoke(tile)));
    }

    public static StationSnapshot readStation(World world, BlockPos3 pos, Kind kind) {
        Api api = api();
        if (api == null || world == null || pos == null || kind == null || !world.blockExists(pos.x, pos.y, pos.z))
            return null;
        try {
            TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
            return isKind(api, kind, tile) ? new StationSnapshot(api, world, tile, pos, kind) : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** Inspect only loaded tiles. The player's permitted workspace, including claims, defines the boundary. */
    public static List<StationSnapshot> scanPermitted(Minecraft mc, Kind kind) {
        Api api = api();
        if (api == null || kind == null || mc == null || mc.thePlayer == null || mc.theWorld == null) return List.of();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var allowed = StorageAccessConfig.get();
        var stations = new LinkedHashMap<BlockPos3, StationSnapshot>();
        for (Object object : mc.theWorld.loadedTileEntityList) {
            if (!(object instanceof TileEntity tile) || tile.isInvalid() || tile.getWorldObj() != mc.theWorld
                    || !api.tiles.get(kind).isInstance(tile)) continue;
            BlockPos3 pos = new BlockPos3(tile.xCoord, tile.yCoord, tile.zCoord);
            if (!allowed.isStationPermitted(pos, feet)) continue;
            StationSnapshot station = readStation(mc.theWorld, pos, kind);
            if (station != null) stations.put(pos, station);
        }
        return stations.values().stream().sorted(Comparator.comparingDouble(s -> s.pos.distSq(feet))).toList();
    }

    /** Verify the actual first matching recipe, including catalysts which take precedence in this pack. */
    public static boolean matches(RecipeInfo recipe, StationSnapshot station, List<ItemKey> selected,
                                  World world, BlockPos3 daisySite) {
        Api api = api();
        if (api == null || recipe == null || station == null || recipe.kind != station.kind
                || selected == null || selected.size() != recipe.choices.size()) return false;
        try {
            for (int i = 0; i < selected.size(); i++) {
                ItemKey item = selected.get(i);
                if (item == null || recipe.choices.get(i).stream().noneMatch(item::matches)) return false;
            }
            if (recipe.kind == Kind.TERRA_PLATE) return station.validPlatform;
            List<?> candidates = api.recipes(recipe.kind);
            if (recipe.kind == Kind.APOTHECARY || recipe.kind == Kind.RUNIC_ALTAR) {
                InventoryBasic inv = new InventoryBasic("Botania", true, 16);
                for (int i = 0; i < selected.size(); i++) {
                    ItemStack sample = ItemKeyAdapter.toStack(selected.get(i), 1);
                    if (sample == null) return false;
                    inv.setInventorySlotContents(i, sample);
                    // A valid shorter rune recipe locks the altar. Never start an unfinishable sequence.
                    if (recipe.kind == Kind.RUNIC_ALTAR || i + 1 == selected.size()) {
                        for (Object candidate : candidates) {
                            if (candidate != null && (boolean) api.altarMatch.invoke(candidate, inv))
                                return i + 1 == selected.size() && candidate == recipe.raw;
                        }
                    }
                }
                return false;
            }
            ItemStack sample = ItemKeyAdapter.toStack(selected.get(0), 1);
            if (sample == null) return false;
            if (recipe.kind == Kind.MANA_POOL) {
                for (Object candidate : candidates) {
                    if (candidate != null && (boolean) api.poolMatch.invoke(candidate, sample)
                            && station.catalyst.allows(requiredCatalyst(candidate))) return candidate == recipe.raw;
                }
            } else if (recipe.kind == Kind.PURE_DAISY && daisySite != null && world != null) {
                if (recipe.isOutput(sample)) return false;
                Block input = recipe.waterInput ? Blocks.water : Block.getBlockFromItem(sample.getItem());
                if (!recipe.waterInput && (!(sample.getItem() instanceof ItemBlock) || input == null || input == Blocks.air
                        || input.hasTileEntity(sample.getItemDamage()) || input.getMaterial().isLiquid())) return false;
                Object daisy = api.subTile.invoke(world.getTileEntity(station.pos.x, station.pos.y, station.pos.z));
                for (Object candidate : candidates) {
                    if (candidate != null && (boolean) api.daisyMatch.invoke(candidate, world,
                            daisySite.x, daisySite.y, daisySite.z, daisy, input, sample.getItemDamage()))
                        return candidate == recipe.raw;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unsupported) {
            return false;
        }
        return false;
    }
}
