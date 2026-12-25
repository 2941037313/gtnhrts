package com.gtnhrts.rts.autocore.recipe.favorite;

import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.recipe.FuelSpec;
import com.gtnhrts.rts.api.recipe.Ingredient;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.recipe.Recipe;
import com.gtnhrts.rts.api.recipe.RecipeConditions;
import com.gtnhrts.rts.api.recipe.RecipeFlag;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.recipe.RecipeKind;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.core.store.CanonicalJson;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Strict JSON shape, canonical checksums and bounded field summaries for P077. */
final class FavoriteJson {

    static final String GENERATOR = "gtnhrts-rts2/favorites";

    private FavoriteJson() {}

    static final class DecodeFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String path;

        DecodeFailure(String path) {
            super(path);
            this.path = path == null ? "$" : path;
        }
    }

    static final class TooNewException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String path;

        TooNewException(String path) {
            super(path);
            this.path = path;
        }
    }

    static Json.Obj object(Object... pairs) {
        if ((pairs.length & 1) != 0) {
            throw new IllegalArgumentException("object needs key/value pairs");
        }
        Map<String, Json> fields = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            fields.put((String) pairs[index], (Json) pairs[index + 1]);
        }
        return new Json.Obj(fields);
    }

    static Json.Arr array(List<Json> items) {
        return new Json.Arr(items);
    }

    static Json.Str str(String value) {
        return new Json.Str(value);
    }

    static Json.Num num(long value) {
        return new Json.Num(BigDecimal.valueOf(value));
    }

    static Json.Bool bool(boolean value) {
        return new Json.Bool(value);
    }

    static Json.Nil nil() {
        return new Json.Nil();
    }

    static void fail(String path) {
        throw new DecodeFailure(path);
    }

    static Json.Obj asObject(Json value, String path) {
        if (value instanceof Json.Obj object) {
            return object;
        }
        throw new DecodeFailure(path);
    }

    static Json.Arr asArray(Json value, String path) {
        if (value instanceof Json.Arr array) {
            return array;
        }
        throw new DecodeFailure(path);
    }

    static String asString(Json value, String path) {
        if (value instanceof Json.Str string) {
            return string.value();
        }
        throw new DecodeFailure(path);
    }

    static boolean asBool(Json value, String path) {
        if (value instanceof Json.Bool bool) {
            return bool.value();
        }
        throw new DecodeFailure(path);
    }

    static int asInt(Json value, String path) {
        if (!(value instanceof Json.Num number)) {
            throw new DecodeFailure(path);
        }
        try {
            BigDecimal normalized = number.value().stripTrailingZeros();
            if (normalized.scale() > 0) {
                throw new DecodeFailure(path);
            }
            return number.value().intValueExact();
        } catch (ArithmeticException invalid) {
            throw new DecodeFailure(path);
        }
    }

    static long asLong(Json value, String path) {
        if (!(value instanceof Json.Num number)) {
            throw new DecodeFailure(path);
        }
        try {
            BigDecimal normalized = number.value().stripTrailingZeros();
            if (normalized.scale() > 0) {
                throw new DecodeFailure(path);
            }
            return number.value().longValueExact();
        } catch (ArithmeticException invalid) {
            throw new DecodeFailure(path);
        }
    }

    static <E extends Enum<E>> E asEnum(Json value, String path, Class<E> type) {
        String text = asString(value, path);
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException invalid) {
            throw new DecodeFailure(path);
        }
    }

    static Json.Obj exact(Json value, String path, String... names) {
        Json.Obj object = asObject(value, path);
        Set<String> expected = new LinkedHashSet<>(List.of(names));
        if (expected.size() != names.length || !object.fields().keySet().equals(expected)) {
            throw new DecodeFailure(path);
        }
        return object;
    }

    static Json required(Json.Obj object, String name, String path) {
        Json value = object.fields().get(name);
        if (value == null) {
            throw new DecodeFailure(path + "." + name);
        }
        return value;
    }

    static Integer peekInt(Json.Obj object, String name) {
        Json value = object.fields().get(name);
        if (!(value instanceof Json.Num number)) {
            return null;
        }
        try {
            return number.value().intValueExact();
        } catch (ArithmeticException invalid) {
            return null;
        }
    }

    static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            char[] digits = "0123456789abcdef".toCharArray();
            StringBuilder out = new StringBuilder(64);
            for (byte b : digest) {
                int value = b & 0xff;
                out.append(digits[value >>> 4]).append(digits[value & 0x0f]);
            }
            return out.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 unavailable", missing);
        }
    }

    static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256Prefixed(byte[] bytes) {
        return "sha256:" + sha256Hex(bytes);
    }

    // --------------------------------------------------------------------- resource keys

    static Json.Obj encodeResourceKey(ResourceKey key) {
        Objects.requireNonNull(key, "key");
        if (key instanceof ItemKey item) {
            return object("kind", str("item"), "itemId", str(item.itemId()),
                    "meta", num(item.meta()), "normalizedNbt", str(item.normalizedNbt()));
        }
        if (key instanceof FluidKey fluid) {
            return object("kind", str("fluid"), "fluidName", str(fluid.fluidName()),
                    "normalizedNbt", str(fluid.normalizedNbt()));
        }
        throw new FavoriteException(FavoriteCodes.INVALID, FavoriteCodes.INVALID_KEY);
    }

    static ResourceKey decodeResourceKey(Json raw, String path) {
        Json.Obj object = asObject(raw, path);
        String kind = asString(required(object, "kind", path), path + ".kind");
        if ("item".equals(kind)) {
            exact(raw, path, "kind", "itemId", "meta", "normalizedNbt");
            String itemId = asString(required(object, "itemId", path), path + ".itemId");
            int meta = asInt(required(object, "meta", path), path + ".meta");
            String nbt = asString(required(object, "normalizedNbt", path), path + ".normalizedNbt");
            try {
                return ItemKey.of(itemId, meta, nbt);
            } catch (RuntimeException invalid) {
                throw new DecodeFailure(path);
            }
        }
        if ("fluid".equals(kind)) {
            exact(raw, path, "kind", "fluidName", "normalizedNbt");
            String fluidName = asString(required(object, "fluidName", path), path + ".fluidName");
            String nbt = asString(required(object, "normalizedNbt", path), path + ".normalizedNbt");
            try {
                return FluidKey.of(fluidName, nbt);
            } catch (RuntimeException invalid) {
                throw new DecodeFailure(path);
            }
        }
        throw new DecodeFailure(path + ".kind");
    }

    static ResourceKey decodeTargetKey(Json raw, String path) {
        ResourceKey key = decodeResourceKey(raw, path);
        if (!(key instanceof ItemKey) && !(key instanceof FluidKey)) {
            throw new DecodeFailure(path);
        }
        return key;
    }

    // --------------------------------------------------------------------- recipe model

    static Json.Obj encodeRecipe(Recipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        Map<String, Json> fields = recipeFeatureFields(recipe);
        Map<String, Json> ordered = new LinkedHashMap<>();
        ordered.put("id", str(recipe.id().canonical()));
        ordered.put("sourceId", str(recipe.sourceId()));
        ordered.putAll(fields);
        return new Json.Obj(ordered);
    }

    static Json.Obj encodeRecipeFeatures(Recipe recipe) {
        return new Json.Obj(recipeFeatureFields(recipe));
    }

    private static Map<String, Json> recipeFeatureFields(Recipe recipe) {
        Map<String, Json> fields = new LinkedHashMap<>();
        fields.put("kind", str(recipe.kind().name()));
        fields.put("machineGroup", str(recipe.machineGroup()));
        List<Json> inputs = new ArrayList<>();
        for (Ingredient ingredient : recipe.inputs()) {
            inputs.add(encodeIngredient(ingredient));
        }
        fields.put("inputs", array(inputs));
        List<Json> outputs = new ArrayList<>();
        for (OutputSpec output : recipe.outputs()) {
            outputs.add(encodeOutput(output));
        }
        fields.put("outputs", array(outputs));
        fields.put("conditions", encodeConditions(recipe.conditions()));
        fields.put("fuel", recipe.fuel() == null ? nil() : encodeFuel(recipe.fuel()));
        fields.put("durationTicks", num(recipe.durationTicks()));
        List<String> flagNames = new ArrayList<>();
        for (RecipeFlag flag : recipe.flags()) {
            flagNames.add(flag.name());
        }
        flagNames.sort(String::compareTo);
        List<Json> flagJson = new ArrayList<>();
        for (String flag : flagNames) {
            flagJson.add(str(flag));
        }
        fields.put("flags", array(flagJson));
        return fields;
    }

    private static Json.Obj encodeIngredient(Ingredient ingredient) {
        List<Json> items = new ArrayList<>();
        for (ItemKey item : ingredient.anyOfItems()) {
            items.add(encodeResourceKey(item));
        }
        List<Json> fluids = new ArrayList<>();
        for (FluidKey fluid : ingredient.anyOfFluids()) {
            fluids.add(encodeResourceKey(fluid));
        }
        return object(
                "anyOfItems", array(items),
                "anyOfFluids", array(fluids),
                "count", num(ingredient.count()),
                "use", str(ingredient.use().name()),
                "consumeChanceBp", num(ingredient.consumeChanceBp()),
                "batchQuantum", num(ingredient.batchQuantum()),
                "toolUsesPerBatch", num(ingredient.toolUsesPerBatch()));
    }

    private static Json.Obj encodeOutput(OutputSpec output) {
        return object(
                "item", output.item() == null ? nil() : encodeResourceKey(output.item()),
                "fluid", output.fluid() == null ? nil() : encodeResourceKey(output.fluid()),
                "count", num(output.count()),
                "chanceBp", num(output.chanceBp()),
                "role", str(output.role().name()));
    }

    private static Json.Obj encodeConditions(RecipeConditions conditions) {
        List<Json> controller = new ArrayList<>();
        for (ItemKey item : conditions.controllerAnyOf()) {
            controller.add(encodeResourceKey(item));
        }
        List<String> machineIds = new ArrayList<>(conditions.allowedMachineIds());
        machineIds.sort(String::compareTo);
        List<Json> machines = new ArrayList<>();
        for (String id : machineIds) {
            machines.add(str(id));
        }
        return object(
                "minTier", num(conditions.minTier()),
                "requiredHeatK", num(conditions.requiredHeatK()),
                "cleanroom", bool(conditions.cleanroom()),
                "requiredCircuit", num(conditions.requiredCircuit()),
                "controllerAnyOf", array(controller),
                "allowedMachineIds", array(machines),
                "requireFormedStructure", bool(conditions.requireFormedStructure()),
                "requireMaintenance", bool(conditions.requireMaintenance()));
    }

    private static Json.Obj encodeFuel(FuelSpec fuel) {
        List<Json> items = new ArrayList<>();
        for (ItemKey item : fuel.anyOfItems()) {
            items.add(encodeResourceKey(item));
        }
        List<Json> fluids = new ArrayList<>();
        for (FluidKey fluid : fuel.anyOfFluids()) {
            fluids.add(encodeResourceKey(fluid));
        }
        return object(
                "anyOfItems", array(items),
                "anyOfFluids", array(fluids),
                "minUnitsPerBatch", num(fuel.minUnitsPerBatch()),
                "burnTicksPerUnit", num(fuel.burnTicksPerUnit()),
                "residualAllowed", bool(fuel.residualAllowed()));
    }

    static Recipe decodeRecipe(Json raw, String path) {
        Json.Obj object = exact(raw, path, "id", "sourceId", "kind", "machineGroup", "inputs",
                "outputs", "conditions", "fuel", "durationTicks", "flags");
        try {
            RecipeId id = new RecipeId(asString(required(object, "id", path), path + ".id"));
            String sourceId = asString(required(object, "sourceId", path), path + ".sourceId");
            RecipeKind kind = asEnum(required(object, "kind", path), path + ".kind", RecipeKind.class);
            String machineGroup = asString(required(object, "machineGroup", path), path + ".machineGroup");
            Json.Arr inArray = asArray(required(object, "inputs", path), path + ".inputs");
            List<Ingredient> inputs = new ArrayList<>();
            for (int index = 0; index < inArray.items().size(); index++) {
                inputs.add(decodeIngredient(inArray.items().get(index), path + ".inputs[" + index + "]"));
            }
            Json.Arr outArray = asArray(required(object, "outputs", path), path + ".outputs");
            List<OutputSpec> outputs = new ArrayList<>();
            for (int index = 0; index < outArray.items().size(); index++) {
                outputs.add(decodeOutput(outArray.items().get(index), path + ".outputs[" + index + "]"));
            }
            RecipeConditions conditions = decodeConditions(required(object, "conditions", path),
                    path + ".conditions");
            Json fuelRaw = required(object, "fuel", path);
            FuelSpec fuel = fuelRaw instanceof Json.Nil ? null : decodeFuel(fuelRaw, path + ".fuel");
            int duration = asInt(required(object, "durationTicks", path), path + ".durationTicks");
            Set<RecipeFlag> flags = new LinkedHashSet<>();
            Json.Arr flagArray = asArray(required(object, "flags", path), path + ".flags");
            for (int index = 0; index < flagArray.items().size(); index++) {
                RecipeFlag flag = asEnum(flagArray.items().get(index), path + ".flags[" + index + "]",
                        RecipeFlag.class);
                if (!flags.add(flag)) {
                    throw new DecodeFailure(path + ".flags[" + index + "]");
                }
            }
            return new Recipe(id, sourceId, kind, machineGroup, inputs, outputs, conditions, fuel,
                    duration, flags);
        } catch (DecodeFailure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            if (invalid instanceof FavoriteException) {
                throw invalid;
            }
            throw new DecodeFailure(path);
        }
    }

    private static Ingredient decodeIngredient(Json raw, String path) {
        Json.Obj object = exact(raw, path, "anyOfItems", "anyOfFluids", "count", "use",
                "consumeChanceBp", "batchQuantum", "toolUsesPerBatch");
        List<ItemKey> items = new ArrayList<>();
        Json.Arr itemArray = asArray(required(object, "anyOfItems", path), path + ".anyOfItems");
        for (int index = 0; index < itemArray.items().size(); index++) {
            ResourceKey key = decodeResourceKey(itemArray.items().get(index),
                    path + ".anyOfItems[" + index + "]");
            if (!(key instanceof ItemKey item)) {
                throw new DecodeFailure(path + ".anyOfItems[" + index + "]");
            }
            items.add(item);
        }
        List<FluidKey> fluids = new ArrayList<>();
        Json.Arr fluidArray = asArray(required(object, "anyOfFluids", path), path + ".anyOfFluids");
        for (int index = 0; index < fluidArray.items().size(); index++) {
            ResourceKey key = decodeResourceKey(fluidArray.items().get(index),
                    path + ".anyOfFluids[" + index + "]");
            if (!(key instanceof FluidKey fluid)) {
                throw new DecodeFailure(path + ".anyOfFluids[" + index + "]");
            }
            fluids.add(fluid);
        }
        try {
            return new Ingredient(items, fluids,
                    asInt(required(object, "count", path), path + ".count"),
                    asEnum(required(object, "use", path), path + ".use", com.gtnhrts.rts.api.recipe.IngredientUse.class),
                    asInt(required(object, "consumeChanceBp", path), path + ".consumeChanceBp"),
                    asInt(required(object, "batchQuantum", path), path + ".batchQuantum"),
                    asInt(required(object, "toolUsesPerBatch", path), path + ".toolUsesPerBatch"));
        } catch (DecodeFailure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DecodeFailure(path);
        }
    }

    private static OutputSpec decodeOutput(Json raw, String path) {
        Json.Obj object = exact(raw, path, "item", "fluid", "count", "chanceBp", "role");
        ItemKey item = null;
        FluidKey fluid = null;
        Json itemRaw = required(object, "item", path);
        if (!(itemRaw instanceof Json.Nil)) {
            ResourceKey key = decodeResourceKey(itemRaw, path + ".item");
            if (!(key instanceof ItemKey typed)) {
                throw new DecodeFailure(path + ".item");
            }
            item = typed;
        }
        Json fluidRaw = required(object, "fluid", path);
        if (!(fluidRaw instanceof Json.Nil)) {
            ResourceKey key = decodeResourceKey(fluidRaw, path + ".fluid");
            if (!(key instanceof FluidKey typed)) {
                throw new DecodeFailure(path + ".fluid");
            }
            fluid = typed;
        }
        try {
            return new OutputSpec(item, fluid,
                    asInt(required(object, "count", path), path + ".count"),
                    asInt(required(object, "chanceBp", path), path + ".chanceBp"),
                    asEnum(required(object, "role", path), path + ".role",
                            com.gtnhrts.rts.api.recipe.OutputRole.class));
        } catch (DecodeFailure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DecodeFailure(path);
        }
    }

    private static RecipeConditions decodeConditions(Json raw, String path) {
        Json.Obj object = exact(raw, path, "minTier", "requiredHeatK", "cleanroom", "requiredCircuit",
                "controllerAnyOf", "allowedMachineIds", "requireFormedStructure", "requireMaintenance");
        List<ItemKey> controllers = new ArrayList<>();
        Json.Arr controllerArray = asArray(required(object, "controllerAnyOf", path),
                path + ".controllerAnyOf");
        for (int index = 0; index < controllerArray.items().size(); index++) {
            ResourceKey key = decodeResourceKey(controllerArray.items().get(index),
                    path + ".controllerAnyOf[" + index + "]");
            if (!(key instanceof ItemKey item)) {
                throw new DecodeFailure(path + ".controllerAnyOf[" + index + "]");
            }
            controllers.add(item);
        }
        Set<String> machines = new LinkedHashSet<>();
        Json.Arr machineArray = asArray(required(object, "allowedMachineIds", path),
                path + ".allowedMachineIds");
        for (int index = 0; index < machineArray.items().size(); index++) {
            String machine = asString(machineArray.items().get(index),
                    path + ".allowedMachineIds[" + index + "]");
            if (!machines.add(machine)) {
                throw new DecodeFailure(path + ".allowedMachineIds[" + index + "]");
            }
        }
        try {
            return new RecipeConditions(
                    asInt(required(object, "minTier", path), path + ".minTier"),
                    asInt(required(object, "requiredHeatK", path), path + ".requiredHeatK"),
                    asBool(required(object, "cleanroom", path), path + ".cleanroom"),
                    asInt(required(object, "requiredCircuit", path), path + ".requiredCircuit"),
                    controllers, machines,
                    asBool(required(object, "requireFormedStructure", path),
                            path + ".requireFormedStructure"),
                    asBool(required(object, "requireMaintenance", path), path + ".requireMaintenance"));
        } catch (DecodeFailure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DecodeFailure(path);
        }
    }

    private static FuelSpec decodeFuel(Json raw, String path) {
        Json.Obj object = exact(raw, path, "anyOfItems", "anyOfFluids", "minUnitsPerBatch",
                "burnTicksPerUnit", "residualAllowed");
        List<ItemKey> items = new ArrayList<>();
        Json.Arr itemArray = asArray(required(object, "anyOfItems", path), path + ".anyOfItems");
        for (int index = 0; index < itemArray.items().size(); index++) {
            ResourceKey key = decodeResourceKey(itemArray.items().get(index),
                    path + ".anyOfItems[" + index + "]");
            if (!(key instanceof ItemKey item)) {
                throw new DecodeFailure(path + ".anyOfItems[" + index + "]");
            }
            items.add(item);
        }
        List<FluidKey> fluids = new ArrayList<>();
        Json.Arr fluidArray = asArray(required(object, "anyOfFluids", path), path + ".anyOfFluids");
        for (int index = 0; index < fluidArray.items().size(); index++) {
            ResourceKey key = decodeResourceKey(fluidArray.items().get(index),
                    path + ".anyOfFluids[" + index + "]");
            if (!(key instanceof FluidKey fluid)) {
                throw new DecodeFailure(path + ".anyOfFluids[" + index + "]");
            }
            fluids.add(fluid);
        }
        try {
            return new FuelSpec(items, fluids,
                    asInt(required(object, "minUnitsPerBatch", path), path + ".minUnitsPerBatch"),
                    asInt(required(object, "burnTicksPerUnit", path), path + ".burnTicksPerUnit"),
                    asBool(required(object, "residualAllowed", path), path + ".residualAllowed"));
        } catch (DecodeFailure failure) {
            throw failure;
        } catch (RuntimeException invalid) {
            throw new DecodeFailure(path);
        }
    }

    static String featureKey(Recipe recipe) {
        return sha256Hex(CanonicalJson.bytes(encodeRecipeFeatures(FavoriteRules.canonicalRecipe(recipe))));
    }

    // --------------------------------------------------------------------- snapshot / entry

    static Json.Obj encodeSnapshot(RecipeSelectionSnapshot snapshot) {
        return object("recipe", encodeRecipe(snapshot.recipe()), "branchId", str(snapshot.branchId()));
    }

    static RecipeSelectionSnapshot decodeSnapshot(Json raw, String path) {
        Json.Obj object = exact(raw, path, "recipe", "branchId");
        Recipe recipe = decodeRecipe(required(object, "recipe", path), path + ".recipe");
        String branchId = asString(required(object, "branchId", path), path + ".branchId");
        try {
            return new RecipeSelectionSnapshot(recipe, branchId);
        } catch (RuntimeException invalid) {
            if (invalid instanceof FavoriteException) {
                throw invalid;
            }
            throw new DecodeFailure(path);
        }
    }

    static Json.Obj entryBody(String id, String name, ResourceKey targetKey, RecipeId recipeId,
            RecipeSelectionSnapshot selection, FavoriteSelectionMode selectionMode, List<String> tags,
            int formatVersion, String ownerScope) {
        List<Json> tagArray = new ArrayList<>();
        for (String tag : tags) {
            tagArray.add(str(tag));
        }
        return object(
                "id", str(id),
                "name", str(name),
                "targetKey", encodeResourceKey(targetKey),
                "recipeId", str(recipeId.canonical()),
                "selection", encodeSnapshot(selection),
                "selectionMode", str(selectionMode.name()),
                "tags", array(tagArray),
                "formatVersion", num(formatVersion),
                "ownerScope", str(ownerScope));
    }

    static String entryChecksum(String id, String name, ResourceKey targetKey, RecipeId recipeId,
            RecipeSelectionSnapshot selection, FavoriteSelectionMode selectionMode, List<String> tags,
            int formatVersion, String ownerScope) {
        return sha256Prefixed(CanonicalJson.bytes(entryBody(id, name, targetKey, recipeId,
                selection, selectionMode, tags, formatVersion, ownerScope)));
    }

    static Json.Obj encodeEntry(FavoriteEntry entry) {
        Map<String, Json> fields = new LinkedHashMap<>(
                entryBody(entry.id(), entry.name(), entry.targetKey(), entry.recipeId(),
                        entry.selection(), entry.selectionMode(), entry.tags(),
                        entry.formatVersion(), entry.ownerScope()).fields());
        fields.put("checksum", str(entry.checksum()));
        return new Json.Obj(fields);
    }

    static FavoriteEntry decodeEntry(Json raw, String path) {
        Json.Obj object = asObject(raw, path);
        Json versionRaw = object.fields().get("formatVersion");
        if (versionRaw != null) {
            int version = asInt(versionRaw, path + ".formatVersion");
            if (version > FavoriteRules.CURRENT_FORMAT) {
                throw new TooNewException(path + ".formatVersion");
            }
            if (version != FavoriteRules.CURRENT_FORMAT) {
                throw new DecodeFailure(path + ".formatVersion");
            }
        }
        exact(raw, path, "id", "name", "targetKey", "recipeId", "selection", "selectionMode",
                "tags", "formatVersion", "checksum", "ownerScope");
        String id = asString(required(object, "id", path), path + ".id");
        String name = asString(required(object, "name", path), path + ".name");
        ResourceKey targetKey = decodeTargetKey(required(object, "targetKey", path),
                path + ".targetKey");
        RecipeId recipeId;
        try {
            recipeId = new RecipeId(asString(required(object, "recipeId", path), path + ".recipeId"));
        } catch (RuntimeException invalid) {
            throw new DecodeFailure(path + ".recipeId");
        }
        RecipeSelectionSnapshot selection = decodeSnapshot(required(object, "selection", path),
                path + ".selection");
        FavoriteSelectionMode selectionMode = asEnum(required(object, "selectionMode", path),
                path + ".selectionMode", FavoriteSelectionMode.class);
        List<String> tags = new ArrayList<>();
        Json.Arr tagArray = asArray(required(object, "tags", path), path + ".tags");
        for (int index = 0; index < tagArray.items().size(); index++) {
            tags.add(asString(tagArray.items().get(index), path + ".tags[" + index + "]"));
        }
        int formatVersion = asInt(required(object, "formatVersion", path), path + ".formatVersion");
        String checksum = asString(required(object, "checksum", path), path + ".checksum");
        String ownerScope = asString(required(object, "ownerScope", path), path + ".ownerScope");
        return new FavoriteEntry(id, name, targetKey, recipeId, selection, selectionMode, tags,
                formatVersion, checksum, ownerScope);
    }

    // --------------------------------------------------------------------- list

    static Json.Obj encodeList(FavoriteList list) {
        List<Json> entries = new ArrayList<>();
        for (FavoriteEntry entry : list.entries()) {
            entries.add(encodeEntry(entry));
        }
        return object(
                "formatVersion", num(list.formatVersion()),
                "revision", num(list.revision()),
                "entries", array(entries));
    }

    static FavoriteList decodeList(Json raw, String path) {
        Json.Obj object = asObject(raw, path);
        Integer version = peekInt(object, "formatVersion");
        if (version != null && version > FavoriteRules.CURRENT_FORMAT) {
            throw new TooNewException(path + ".formatVersion");
        }
        exact(raw, path, "formatVersion", "revision", "entries");
        int formatVersion = asInt(required(object, "formatVersion", path), path + ".formatVersion");
        if (formatVersion != FavoriteRules.CURRENT_FORMAT) {
            throw new DecodeFailure(path + ".formatVersion");
        }
        long revision = asLong(required(object, "revision", path), path + ".revision");
        if (revision < 0) {
            throw new DecodeFailure(path + ".revision");
        }
        Json.Arr entryArray = asArray(required(object, "entries", path), path + ".entries");
        List<FavoriteEntry> entries = new ArrayList<>();
        for (int index = 0; index < entryArray.items().size(); index++) {
            entries.add(decodeEntry(entryArray.items().get(index), path + ".entries[" + index + "]"));
        }
        try {
            return new FavoriteList(formatVersion, revision, entries);
        } catch (RuntimeException invalid) {
            if (invalid instanceof DecodeFailure) {
                throw invalid;
            }
            throw new DecodeFailure(path);
        }
    }

    // --------------------------------------------------------------------- export

    static Json.Obj exportBody(int formatVersion, String generator, List<FavoriteEntry> entries) {
        List<Json> entryJson = new ArrayList<>();
        for (FavoriteEntry entry : entries) {
            entryJson.add(encodeEntry(entry));
        }
        return object(
                "formatVersion", num(formatVersion),
                "generator", str(generator),
                "entries", array(entryJson));
    }

    static String exportChecksum(int formatVersion, String generator, List<FavoriteEntry> entries) {
        return sha256Prefixed(CanonicalJson.bytes(exportBody(formatVersion, generator, entries)));
    }

    static Json.Obj encodeExport(FavoriteExport export) {
        Map<String, Json> fields = new LinkedHashMap<>(exportBody(export.formatVersion(),
                export.generator(), export.entries()).fields());
        fields.put("checksum", str(export.checksum()));
        return new Json.Obj(fields);
    }

    // --------------------------------------------------------------------- semantic keys / diffs

    static String semanticSignature(FavoriteEntry entry) {
        Json.Obj body = object(
                "targetKey", encodeResourceKey(entry.targetKey()),
                "selection", encodeSnapshot(entry.selection()),
                "selectionMode", str(entry.selectionMode().name()),
                "tags", encodeTags(entry.tags()));
        return sha256Hex(CanonicalJson.bytes(body));
    }

    private static Json.Arr encodeTags(List<String> tags) {
        List<Json> result = new ArrayList<>();
        for (String tag : tags) {
            result.add(str(tag));
        }
        return array(result);
    }

    static List<FavoriteDiff> diffSnapshots(int sourceIndex, RecipeSelectionSnapshot before,
            RecipeSelectionSnapshot after) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        Map<String, String> left = flattenSnapshot(before);
        Map<String, String> right = flattenSnapshot(after);
        TreeSet<String> keys = new TreeSet<>(left.keySet());
        keys.addAll(right.keySet());
        List<FavoriteDiff> diffs = new ArrayList<>();
        for (String key : keys) {
            String oldValue = left.get(key);
            String newValue = right.get(key);
            if (oldValue == null) {
                oldValue = "<absent>";
            }
            if (newValue == null) {
                newValue = "<absent>";
            }
            if (!oldValue.equals(newValue)) {
                diffs.add(new FavoriteDiff(sourceIndex, key, oldValue, newValue));
            }
        }
        return List.copyOf(diffs);
    }

    static Map<String, String> flattenSnapshot(RecipeSelectionSnapshot snapshot) {
        TreeMap<String, String> values = new TreeMap<>();
        Recipe recipe = snapshot.recipe();
        put(values, "selection.branchId", snapshot.branchId());
        put(values, "recipe.id", recipe.id().canonical());
        put(values, "recipe.kind", recipe.kind().name());
        put(values, "recipe.machineGroup", recipe.machineGroup());
        put(values, "recipe.durationTicks", Integer.toString(recipe.durationTicks()));
        TreeSet<String> flags = new TreeSet<>();
        for (RecipeFlag flag : recipe.flags()) {
            flags.add(flag.name());
        }
        put(values, "recipe.flags", String.join(",", flags));
        put(values, "recipe.inputCount", Integer.toString(recipe.inputs().size()));
        for (int index = 0; index < recipe.inputs().size(); index++) {
            Ingredient ingredient = recipe.inputs().get(index);
            String base = "recipe.inputs[" + index + "].";
            put(values, base + "anyOfItems", joinItems(ingredient.anyOfItems()));
            put(values, base + "anyOfFluids", joinFluids(ingredient.anyOfFluids()));
            put(values, base + "count", Integer.toString(ingredient.count()));
            put(values, base + "use", ingredient.use().name());
            put(values, base + "consumeChanceBp", Integer.toString(ingredient.consumeChanceBp()));
            put(values, base + "batchQuantum", Integer.toString(ingredient.batchQuantum()));
            put(values, base + "toolUsesPerBatch", Integer.toString(ingredient.toolUsesPerBatch()));
        }
        put(values, "recipe.outputCount", Integer.toString(recipe.outputs().size()));
        for (int index = 0; index < recipe.outputs().size(); index++) {
            OutputSpec output = recipe.outputs().get(index);
            String base = "recipe.outputs[" + index + "].";
            put(values, base + "item", output.item() == null ? "" : output.item().canonical());
            put(values, base + "fluid", output.fluid() == null ? "" : output.fluid().canonical());
            put(values, base + "count", Integer.toString(output.count()));
            put(values, base + "chanceBp", Integer.toString(output.chanceBp()));
            put(values, base + "role", output.role().name());
        }
        RecipeConditions conditions = recipe.conditions();
        String cbase = "recipe.conditions.";
        put(values, cbase + "minTier", Integer.toString(conditions.minTier()));
        put(values, cbase + "requiredHeatK", Integer.toString(conditions.requiredHeatK()));
        put(values, cbase + "cleanroom", Boolean.toString(conditions.cleanroom()));
        put(values, cbase + "requiredCircuit", Integer.toString(conditions.requiredCircuit()));
        put(values, cbase + "controllerAnyOf", joinItems(conditions.controllerAnyOf()));
        TreeSet<String> machineIds = new TreeSet<>(conditions.allowedMachineIds());
        put(values, cbase + "allowedMachineIds", String.join(",", machineIds));
        put(values, cbase + "requireFormedStructure",
                Boolean.toString(conditions.requireFormedStructure()));
        put(values, cbase + "requireMaintenance", Boolean.toString(conditions.requireMaintenance()));
        FuelSpec fuel = recipe.fuel();
        put(values, "recipe.fuel.present", Boolean.toString(fuel != null));
        if (fuel != null) {
            String fbase = "recipe.fuel.";
            put(values, fbase + "anyOfItems", joinItems(fuel.anyOfItems()));
            put(values, fbase + "anyOfFluids", joinFluids(fuel.anyOfFluids()));
            put(values, fbase + "minUnitsPerBatch", Integer.toString(fuel.minUnitsPerBatch()));
            put(values, fbase + "burnTicksPerUnit", Integer.toString(fuel.burnTicksPerUnit()));
            put(values, fbase + "residualAllowed", Boolean.toString(fuel.residualAllowed()));
        }
        return java.util.Collections.unmodifiableMap(values);
    }

    private static void put(Map<String, String> values, String key, String raw) {
        values.put(key, safeSummary(raw));
    }

    private static String joinItems(List<ItemKey> keys) {
        List<String> parts = new ArrayList<>();
        for (ItemKey key : keys) {
            parts.add(key.canonical());
        }
        return String.join("|", parts);
    }

    private static String joinFluids(List<FluidKey> keys) {
        List<String> parts = new ArrayList<>();
        for (FluidKey key : keys) {
            parts.add(key.canonical());
        }
        return String.join("|", parts);
    }

    static String safeSummary(String raw) {
        String safe = raw == null ? "" : raw;
        if (safe.length() <= 160) {
            return safe;
        }
        String digest = sha256Hex(safe).substring(0, 12);
        int cut = Math.min(128, safe.length());
        StringBuilder prefix = new StringBuilder();
        for (int offset = 0; offset < cut; ) {
            int cp = safe.codePointAt(offset);
            if (prefix.length() + Character.charCount(cp) > 128) {
                break;
            }
            if (!Character.isISOControl(cp)) {
                prefix.appendCodePoint(cp);
            }
            offset += Character.charCount(cp);
        }
        return prefix + "...#" + digest + "/" + safe.length();
    }
}
