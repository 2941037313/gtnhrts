package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.world.BlockPos3;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.common.tileentities.machines.basic.MTERockBreaker;
import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Read the machine's actual recipes, never the NEI display map. */
public final class RockBreakerRecipes {
    public static final String MACHINE = "gt.recipe.rockbreaker";
    private RockBreakerRecipes() {}

    private static Object field(Class<?> type, Object owner, String name) throws ReflectiveOperationException {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static Map<?, ?> recipes() throws ReflectiveOperationException {
        return (Map<?, ?>) field(MTERockBreaker.class, null, "ROCK_BREAKER_RECIPES");
    }

    static RecipeStep step(int circuit, int ticks, ItemKey input, boolean consumes, ItemKey output, int quantity) {
        // The machine decrements exactly one item. Without a consumed input it would run indefinitely.
        if (!consumes || input == null || output == null || quantity <= 0 || ticks <= 0 || circuit <= 0) return null;
        return new RecipeStep("rock_breaker:" + circuit + ":" + input.canonicalKey() + ":" + output.canonicalKey(),
                RecipeStep.Kind.GT_MACHINE, MACHINE, 1, circuit, ticks,
                List.of(IngredientSpec.consumed(input, 1), IngredientSpec.circuit(circuit)),
                List.of(), false, output, quantity, List.of());
    }

    private static RecipeStep read(MTERockBreaker.RockBreakerRecipe recipe) throws ReflectiveOperationException {
        Class<?> type = recipe.getClass();
        ItemStack input = (ItemStack) field(type, recipe, "inputItem");
        ItemStack output = (ItemStack) field(type, recipe, "outputItem");
        if (input == null || input.hasTagCompound() || output == null) return null;
        return step((int) field(type, recipe, "circuit"), (int) field(type, recipe, "duration"),
                ItemKeyAdapter.fromStack(input), (boolean) field(type, recipe, "inputConsumed"),
                ItemKeyAdapter.fromStack(output), output.stackSize);
    }

    static List<RecipeStep> index() {
        List<RecipeStep> steps = new ArrayList<>();
        try {
            for (Object group : recipes().values()) {
                for (Object entry : (Iterable<?>) group) {
                    RecipeStep step = read((MTERockBreaker.RockBreakerRecipe) entry);
                    if (step != null) steps.add(step);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            GtnhRtsMod.LOG.warn("Cannot read the GT single-block rock breaker recipes", unavailable);
        }
        return List.copyOf(steps);
    }

    public static boolean matchesWorld(World world, BlockPos3 p, RecipeStep wanted) {
        try {
            if (!(world.getTileEntity(p.x, p.y, p.z) instanceof IGregTechTileEntity gt)
                    || !(gt.getMetaTileEntity() instanceof MTERockBreaker)) return false;
            if (!(recipes().get(wanted.requiredCircuit) instanceof Iterable<?> group)) return false;
            Block[] sides = {world.getBlock(p.x, p.y, p.z + 1), world.getBlock(p.x, p.y, p.z - 1),
                    world.getBlock(p.x - 1, p.y, p.z), world.getBlock(p.x + 1, p.y, p.z)};
            Block above = world.getBlock(p.x, p.y + 1, p.z), below = world.getBlock(p.x, p.y - 1, p.z);
            ItemStack input = ItemKeyAdapter.toStack(wanted.inputs.get(0).alternatives.get(0));
            if (input == null) return false;
            boolean matches = false;
            for (Object entry : group) {
                var recipe = (MTERockBreaker.RockBreakerRecipe) entry;
                if (!recipe.testInWorld(sides, above, below) || !recipe.testInputs(input)) continue;
                RecipeStep candidate = read(recipe);
                if (candidate == null || !candidate.recipeId.equals(wanted.recipeId)) return false;
                matches = true;
            }
            return matches;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }
}
