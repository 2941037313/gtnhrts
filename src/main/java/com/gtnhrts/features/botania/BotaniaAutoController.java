package com.gtnhrts.features.botania;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.botania.BotaniaBridge;
import com.gtnhrts.compat.botania.BotaniaBridge.Kind;
import com.gtnhrts.compat.botania.BotaniaBridge.RecipeInfo;
import com.gtnhrts.compat.botania.BotaniaBridge.StationSnapshot;
import com.gtnhrts.features.MagicTaskGuards;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.DirectFetchAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.gui.ClickReceipts;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.features.botania.BotaniaInventory.count;

/** Client-only, one acknowledged player action at a time. No server-side inventory or world writes. */
public final class BotaniaAutoController {
    public enum Phase { IDLE, PREPARE, APPROACH, WAIT_MANA, WAIT_RECEIPT, RECLAIM, COLLECT, PURIFY, PAUSED }
    private enum Action { FILL, INPUT, SEED, ROCK, WAND }
    private record Operation(Action action, ItemKey item) {}

    private static final BotaniaAutoController INSTANCE = new BotaniaAutoController();
    private static final int RECEIPT_TIMEOUT = 160;
    private static final int COLLECT_TIMEOUT = 400;

    private Phase phase = Phase.IDLE, pausedFrom = Phase.IDLE;
    private String status = "", error = "";
    private RecipeInfo recipe;
    private BlockPos3 station;
    private Object world, player, originalTile;
    private int dimension, target, completed, cooldown, ticks;
    private final BotaniaMovement movement = new BotaniaMovement();
    private DirectFetchAction fetch;
    private ItemKey fetching;
    private int expectedCarried;
    private boolean rescanned;
    private PureDaisyCycle daisy;
    private List<ItemKey> ingredients = List.of();
    private final List<Operation> operations = new ArrayList<>();
    private final Map<ItemKey, Integer> returnedRunes = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> plateBefore = new LinkedHashMap<>();
    private final Set<Integer> oldDrops = new HashSet<>();
    private int index, outputBefore, expectedGain, inputBefore, bucketsBefore, retries;
    private boolean debitSeen;
    private BotaniaBridge.Catalyst catalyst;

    private BotaniaAutoController() {}

    public static BotaniaAutoController get() { return INSTANCE; }
    public Phase getPhase() { return phase; }
    public boolean isActive() { return phase != Phase.IDLE && phase != Phase.PAUSED; }
    public boolean isPaused() { return phase == Phase.PAUSED; }
    public RecipeInfo getActiveRecipe() { return recipe; }
    public BlockPos3 getStationPos() { return station; }
    public int getTargetCount() { return target; }
    public int getCompletedCount() { return completed; }
    public String getStatusText() {
        if (recipe == null) return status;
        return recipe.kind.label + " · " + recipe.output.displayName + " " + completed + "/" + target + " · " + status;
    }
    public String getLastActionMessage() { return error.isEmpty() ? getStatusText() : error; }

    public String diagnosticContext() {
        return phase + " @" + station + " " + (recipe == null ? "" : recipe.id)
                + " step=" + index + "/" + operations.size() + " " + getStatusText();
    }

    private boolean reject(String reason) {
        error = reason;
        return false;
    }

    private static boolean ready(Minecraft mc) {
        return mc != null && mc.theWorld != null && mc.thePlayer != null && mc.playerController != null
                && !mc.thePlayer.isDead && mc.thePlayer.getHealth() > 0;
    }

    private static boolean permitted(Minecraft mc, BlockPos3 pos) {
        return StorageAccessConfig.get().isStationPermitted(pos, InputOverrideHandler.getPlayerFeet(mc.thePlayer));
    }

    private boolean sameWorld(Minecraft mc) {
        return ready(mc) && world == mc.theWorld && player == mc.thePlayer && dimension == mc.thePlayer.dimension;
    }

    private StationSnapshot currentStation(Minecraft mc) {
        if (!sameWorld(mc) || station == null || !permitted(mc, station)
                || !mc.theWorld.blockExists(station.x, station.y, station.z)
                || mc.theWorld.getTileEntity(station.x, station.y, station.z) != originalTile) return null;
        return BotaniaBridge.readStation(mc.theWorld, station, recipe.kind);
    }

    private static String unavailable(Minecraft mc, RecipeInfo recipe, StationSnapshot state) {
        if (state == null) return zhEn("设备已失效或不在允许范围内", "Station missing or outside the permitted area");
        if (state.lava) return zhEn("花药台中有岩浆，请先清空", "Remove lava from the apothecary first");
        if (!state.validPlatform) return zhEn("泰拉凝聚板底座不完整", "Incomplete plate base");
        if (!state.catalyst.allows(recipe.catalyst)) return zhEn("缺少池下催化器 ", "Missing catalyst below the pool: ") + recipe.catalyst.label;
        if (state.capacity > 0 && state.capacity < recipe.mana) return zhEn("魔力池容量不足", "Pool capacity is too low");
        if (!state.contents.isEmpty() || state.manaTarget > 0)
            return zhEn("设备已有材料，请先取回或完成当前配方", "The station already contains ingredients");
        if (recipe.kind != Kind.PURE_DAISY && !BotaniaMovement.drops(mc, state.pos, 0, 1.8).isEmpty())
            return zhEn("设备上已有掉落物，请先取走", "Clear the existing items on the station first");
        return "";
    }

    public boolean start(Minecraft mc, RecipeInfo selected, int count, BlockPos3 preferred) {
        if (MagicTaskGuards.checkStart(isActive() || isPaused(), TaskManager.get().isAutoControlActive())
                != MagicTaskGuards.ConcurrencyDecision.ALLOW)
            return reject(zhEn("请先停止当前任务或恢复已暂停的植物魔法任务", "Stop the current task or resume the paused Botania task first"));
        if (!ready(mc)) return reject(zhEn("请先进入世界", "Enter a world first"));
        if (mc.thePlayer.capabilities.isCreativeMode)
            return reject(zhEn("请在生存模式运行，创造模式无法核对实际消耗", "Survival mode is required to verify consumption"));
        if (selected == null || !BotaniaBridge.getRecipes(selected.kind).contains(selected) || count < 1)
            return reject(zhEn("请选择有效配方和数量", "Select a valid recipe and amount"));
        StationSnapshot chosen = null;
        if (preferred != null) {
            if (permitted(mc, preferred)) chosen = BotaniaBridge.readStation(mc.theWorld, preferred, selected.kind);
        } else {
            for (var candidate : BotaniaBridge.scanPermitted(mc, selected.kind)) {
                if (unavailable(mc, selected, candidate).isEmpty()) { chosen = candidate; break; }
            }
        }
        String problem = unavailable(mc, selected, chosen);
        if (!problem.isEmpty()) return reject(problem);
        world = mc.theWorld;
        player = mc.thePlayer;
        dimension = mc.thePlayer.dimension;
        recipe = selected;
        station = chosen.pos;
        originalTile = mc.theWorld.getTileEntity(station.x, station.y, station.z);
        completed = 0;
        target = count;
        error = "";
        nextRound(0);
        return true;
    }

    private void releaseActions(Minecraft mc) {
        if (fetch != null) {
            fetch.cancel(mc);
            fetch = null;
        }
        if (daisy != null) daisy.cancel(mc);
        movement.cancel();
    }

    private void clearRound() {
        operations.clear();
        returnedRunes.clear();
        plateBefore.clear();
        oldDrops.clear();
        ingredients = List.of();
        fetching = null;
        daisy = null;
        index = ticks = retries = 0;
        rescanned = debitSeen = false;
    }

    private void nextRound(int delay) {
        clearRound();
        phase = Phase.PREPARE;
        status = zhEn("准备材料", "Preparing materials");
        cooldown = delay;
    }

    private void end(Minecraft mc, String reason) {
        if (MagicTaskGuards.shouldCancelSharedResourcesOnStop(isActive())) releaseActions(mc);
        clearRound();
        world = player = originalTile = null;
        phase = pausedFrom = Phase.IDLE;
        status = reason;
        error = "";
    }

    public void stop() {
        if (phase == Phase.IDLE) return;
        end(Minecraft.getMinecraft(), zhEn("已停止，已投入的材料保留在设备处", "Stopped. Deposited materials remain at the station"));
    }

    public void pause() {
        if (isActive()) hold(Minecraft.getMinecraft(), zhEn("已暂停", "Paused"));
    }

    private void hold(Minecraft mc, String reason) {
        if (!isActive()) return;
        releaseActions(mc);
        pausedFrom = phase;
        phase = Phase.PAUSED;
        status = reason;
        error = "";
    }

    public boolean resume(Minecraft mc) {
        if (MagicTaskGuards.checkResume(isPaused(), TaskManager.get().isAutoControlActive())
                != MagicTaskGuards.ConcurrencyDecision.ALLOW)
            return reject(zhEn("没有可恢复的任务或已有其他任务运行", "Not paused or another task is active"));
        if (currentStation(mc) == null || mc.thePlayer.capabilities.isCreativeMode)
            return reject(zhEn("世界、设备或权限已变化，无法恢复", "World, station or permission changed"));
        if (mc.thePlayer.inventory.getItemStack() != null)
            return reject(zhEn("请先清空光标", "Clear the cursor first"));
        phase = pausedFrom;
        ticks = 0;
        rescanned = false;
        error = "";
        status = zhEn("继续核对当前步骤", "Checking the current step");
        if (daisy != null) daisy.resume();
        return true;
    }

    public void tick(Minecraft mc) {
        if (!isActive()) return;
        StationSnapshot state = currentStation(mc);
        if (state == null || mc.thePlayer.capabilities.isCreativeMode) {
            end(mc, zhEn("世界、设备或权限变化，已停止", "World, station or permission changed, stopped"));
            return;
        }
        try {
            if (cooldown > 0) { cooldown--; return; }
            if (fetch == null && mc.thePlayer.inventory.getItemStack() != null) {
                hold(mc, zhEn("请先清空光标", "Clear the cursor first"));
                return;
            }
            if (fetch == null && mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer) {
                status = zhEn("请先关闭容器", "Close the open container first");
                return;
            }
            if (state.lava || !state.validPlatform || !state.catalyst.allows(recipe.catalyst)
                    || phase != Phase.PREPARE && state.catalyst != catalyst) {
                hold(mc, zhEn("设备、催化器或底座已变化，请核对", "Station, catalyst or platform changed"));
                return;
            }
            switch (phase) {
                case PREPARE -> prepare(mc, state);
                case APPROACH, WAIT_MANA -> operate(mc, state);
                case WAIT_RECEIPT -> receipt(mc, state);
                case RECLAIM -> reclaim(mc);
                case COLLECT -> collect(mc, state);
                case PURIFY -> purify(mc, state);
                default -> { }
            }
            if (!movement.failure().isEmpty()) hold(mc, movement.failure());
        } catch (ClickReceipts.Hold pending) {
            hold(mc, pending.getMessage());
            throw pending;
        } catch (RuntimeException | LinkageError ex) {
            GtnhRtsMod.LOG.warn("[Botania] {}", diagnosticContext(), ex);
            end(mc, zhEn("无法核对植物魔法交互，已停止", "Could not verify Botania interaction, stopped"));
        }
    }

    private void prepare(Minecraft mc, StationSnapshot state) {
        if (fetch != null) {
            var result = fetch.tick(mc);
            if (result == IExecutionStep.Status.RUNNING) { status = fetch.getStatusText(); return; }
            String failure = fetch.getFailureReason();
            fetch = null;
            if (result != IExecutionStep.Status.DONE
                    || BotaniaInventory.carried(mc, recipe).getOrDefault(fetching, 0) < expectedCarried) {
                hold(mc, zhEn("取料未确认 ", "Unconfirmed withdrawal: ") + fetching.displayName + " " + failure);
                return;
            }
            HeadlessContainerHelper.closeServerContainerSafely(mc);
            cooldown = MagicTaskGuards.AFTER_CONTAINER_TICKS;
            return;
        }
        String problem = unavailable(mc, recipe, state);
        if (!problem.isEmpty()) { hold(mc, problem); return; }
        boolean purify = recipe.kind == Kind.PURE_DAISY;
        if (recipe.silkTouch && SilkHarvest.findTool(mc, recipe) < 0) {
            hold(mc, zhEn("请携带能收取目标方块的单格精准采集工具，尚未投料",
                    "Bring a single-block Silk Touch tool for this output. No inputs placed"));
            return;
        }
        List<BlockPos3> sites = purify ? PureDaisyCycle.sites(mc, station, recipe) : List.of();
        int batch = purify ? Math.min(target - completed, sites.size()) : 1;
        if (batch < 1) {
            hold(mc, recipe.waterInput
                    ? zhEn("水源净化需在白雏菊斜角留空，四周和底部封闭、远离热源",
                            "Leave an enclosed, cool cell on a diagonal of the Pure Daisy")
                    : zhEn("白雏菊周围没有合适的空位和支撑方块", "No free, supported position around the Pure Daisy"));
            return;
        }
        var carried = BotaniaInventory.carried(mc, recipe);
        var needs = BotaniaPlan.needs(recipe, state.water, batch);
        var plan = BotaniaPlan.select(needs, carried, carried);
        if (!plan.complete()) {
            var stock = BotaniaInventory.withStorage(carried);
            plan = BotaniaPlan.select(needs, stock, carried);
            while (!plan.complete() && batch > 1) {
                needs = BotaniaPlan.needs(recipe, state.water, --batch);
                plan = BotaniaPlan.select(needs, stock, carried);
            }
        }
        if (!plan.complete()) {
            if (!rescanned) {
                rescanned = true;
                StationRegistry.get().scanAroundPlayer();
                cooldown = 4;
                return;
            }
            hold(mc, zhEn("背包和允许读取的仓储缺少 ", "Missing from inventory and permitted storage: ")
                    + plan.missing().displayName);
            return;
        }
        var deficits = plan.deficits(carried);
        if (!deficits.isEmpty()) {
            var first = deficits.entrySet().iterator().next();
            fetching = first.getKey();
            expectedCarried = carried.getOrDefault(fetching, 0) + first.getValue();
            fetch = new DirectFetchAction(fetching, first.getValue());
            if (!fetch.start(mc)) {
                hold(mc, zhEn("无法取料 ", "Unable to fetch ") + fetching.displayName + " " + fetch.getFailureReason());
                return;
            }
            status = zhEn("取料 ", "Fetching ") + fetching.displayName + " ×" + first.getValue();
            return;
        }
        if (!BotaniaInventory.roomForResult(mc, recipe, plan.items())) {
            hold(mc, zhEn("请为产物、空桶或返还符文留出背包空间", "Make room for the result, bucket or returned runes"));
            return;
        }
        catalyst = state.catalyst;
        if (purify) {
            daisy = new PureDaisyCycle(recipe, sites.subList(0, batch), plan.items());
            phase = Phase.PURIFY;
            return;
        }
        ingredients = List.copyOf(plan.items().subList(0, recipe.choices.size()));
        if (!BotaniaBridge.matches(recipe, state, ingredients, mc.theWorld, null)) {
            hold(mc, zhEn("所选材料或催化器会匹配其他配方，未投料", "These inputs or catalyst select another recipe"));
            return;
        }
        outputBefore = BotaniaInventory.outputCount(mc, recipe);
        expectedGain = BotaniaPlan.netOutput(recipe.output, recipe.outputCount,
                ingredients.stream().filter(k -> !recipe.returnsRune(k)).toList());
        if (expectedGain <= 0) {
            hold(mc, zhEn("该配方不会净增目标物品", "The selected recipe yields no net output"));
            return;
        }
        if (recipe.kind == Kind.APOTHECARY && !state.water)
            operations.add(new Operation(Action.FILL, recipe.waterBucket));
        for (ItemKey input : ingredients) {
            operations.add(new Operation(Action.INPUT, input));
            if (recipe.returnsRune(input)) returnedRunes.put(input, count(mc, input));
            if (recipe.kind == Kind.TERRA_PLATE) plateBefore.put(input, count(mc, input));
        }
        if (recipe.kind == Kind.APOTHECARY) operations.add(new Operation(Action.SEED, recipe.seed));
        if (recipe.kind == Kind.RUNIC_ALTAR) {
            operations.add(new Operation(Action.ROCK, recipe.livingrock));
            operations.add(new Operation(Action.WAND, recipe.wand));
        }
        phase = Phase.APPROACH;
        status = zhEn("前往设备 ", "Approaching ") + station;
    }

    private boolean throwAction(Operation step) {
        return step.action == Action.SEED || step.action == Action.INPUT
                && (recipe.kind == Kind.MANA_POOL || recipe.kind == Kind.APOTHECARY);
    }

    private boolean finalAction() { return index == operations.size() - 1; }

    private int deposited() {
        int n = 0;
        for (int i = 0; i < index; i++) if (operations.get(i).action == Action.INPUT) n++;
        return n;
    }

    private boolean matchesDeposit(Minecraft mc, StationSnapshot state, int n) {
        if (recipe.kind == Kind.MANA_POOL) return true;
        List<ItemKey> expected = ingredients.subList(0, n);
        if (recipe.kind != Kind.TERRA_PLATE) return state.contents.equals(expected);
        var remaining = new ArrayList<>(expected);
        for (var drop : BotaniaMovement.drops(mc, station, 0, 1.0)) {
            var item = drop.getEntityItem();
            if (oldDrops.contains(drop.getEntityId()) || item.stackSize != 1
                    || !remaining.remove(ItemKeyAdapter.fromStack(item))) return false;
        }
        return remaining.isEmpty();
    }

    private boolean readyForMana(StationSnapshot state, Action action) {
        if (recipe.kind == Kind.MANA_POOL) return state.mana >= recipe.mana;
        if (action == Action.ROCK || action == Action.WAND)
            return state.manaTarget == recipe.mana && state.mana >= state.manaTarget;
        return true;
    }

    private void operate(Minecraft mc, StationSnapshot state) {
        Operation step = operations.get(index);
        if (step.action == Action.FILL && state.water) { advance(); return; }
        if (!matchesDeposit(mc, state, deposited())
                || recipe.kind == Kind.APOTHECARY && step.action != Action.FILL && !state.water) {
            hold(mc, zhEn("投料前发现设备内容已变，请核对", "Station contents changed before input"));
            return;
        }
        if (!readyForMana(state, step.action)) {
            phase = Phase.WAIT_MANA;
            status = zhEn("等待魔力 ", "Waiting for mana ") + state.mana + "/" + recipe.mana;
            if (recipe.kind == Kind.RUNIC_ALTAR && state.manaTarget != recipe.mana && ++ticks > RECEIPT_TIMEOUT)
                hold(mc, zhEn("祭坛未识别所选配方，请核对材料", "Altar did not recognize the selected recipe"));
            return;
        }
        phase = Phase.APPROACH;
        var approach = switch (recipe.kind) {
            case APOTHECARY, MANA_POOL -> BotaniaMovement.Approach.THROW;
            case TERRA_PLATE -> BotaniaMovement.Approach.PLATE;
            default -> BotaniaMovement.Approach.CLICK;
        };
        var hit = movement.reach(mc, station, approach);
        if (hit == null) return;
        if (mc.thePlayer.isSneaking()) {
            status = zhEn("请松开潜行键", "Release sneak");
            return;
        }
        if (recipe.kind != Kind.TERRA_PLATE) {
            var drops = BotaniaMovement.drops(mc, station, 0, 1.5);
            if (step.action == Action.WAND) {
                if (drops.size() != 1 || !ItemKeyAdapter.stackMatches(drops.get(0).getEntityItem(), recipe.livingrock)
                        || drops.get(0).getEntityItem().stackSize != 1) {
                    hold(mc, zhEn("无法确认祭坛上的活石，未触发法杖", "Cannot verify the livingrock on the altar"));
                    return;
                }
            } else if (!drops.isEmpty()) {
                hold(mc, zhEn("设备上已有其他掉落物，请先取走", "Remove the other items on the station"));
                return;
            }
        }
        int slot = BotaniaInventory.find(mc, recipe, step.item);
        if (slot < 0) { hold(mc, zhEn("请补充 ", "Replenish ") + step.item.displayName); return; }
        if (!BotaniaInventory.equip(mc, slot)) {
            if (++ticks > 10) hold(mc, zhEn("无法确认快捷栏物品", "Could not verify the held item"));
            cooldown = 3;
            return;
        }
        var stack = mc.thePlayer.getCurrentEquippedItem();
        if (!BotaniaInventory.usable(stack, step.item, recipe)
                || !mc.thePlayer.canPlayerEdit(station.x, station.y, station.z, hit.hit.sideHit, stack)) {
            hold(mc, zhEn("手持物品或操作权限已变化", "Hand or edit permission changed"));
            return;
        }
        inputBefore = count(mc, step.item);
        bucketsBefore = step.action == Action.FILL ? emptyBuckets(mc) : 0;
        if (index == 0 || recipe.kind != Kind.TERRA_PLATE && finalAction()) {
            // A plate reuses one input entity for its product. Snapshot it before the *first* click only.
            for (var old : BotaniaMovement.drops(mc, station, 2, 3)) oldDrops.add(old.getEntityId());
        }
        debitSeen = false;
        // Arm the acknowledgement before any side effect. Never resend on a delayed container update.
        phase = Phase.WAIT_RECEIPT;
        ticks = 0;
        cooldown = 3;
        status = zhEn("核对 ", "Checking ") + step.item.displayName + " (" + (index + 1) + "/" + operations.size() + ")";
        if (throwAction(step)) BotaniaMovement.throwOne(mc, station, recipe.kind == Kind.APOTHECARY);
        else InputOverrideHandler.rightClickBlockWithSneak(mc, stack, hit, false);
    }

    static int emptyBuckets(Minecraft mc) {
        int n = 0;
        for (ItemStack stack : mc.thePlayer.inventory.mainInventory)
            if (stack != null && stack.getItem() == Items.bucket) n += stack.stackSize;
        return n;
    }

    private void advance() {
        movement.cancel();
        index++;
        retries = ticks = 0;
        phase = Phase.APPROACH;
        cooldown = 2;
    }


    private void receipt(Minecraft mc, StationSnapshot state) {
        ticks++;
        Operation step = operations.get(index);
        int now = count(mc, step.item);
        debitSeen |= now < inputBefore;
        if (finalAction()) {
            boolean output = BotaniaInventory.outputCount(mc, recipe) - outputBefore >= expectedGain;
            boolean appeared = output || outputDrop(mc) != null;
            boolean complete = switch (recipe.kind) {
                case APOTHECARY -> state.contents.isEmpty() && debitSeen;
                case RUNIC_ALTAR -> state.contents.isEmpty() && state.manaTarget == 0;
                case MANA_POOL -> appeared && (debitSeen || step.item.equals(recipe.output));
                case TERRA_PLATE -> appeared && debitSeen;
                default -> false;
            };
            if (complete) {
                phase = Phase.COLLECT;
                status = zhEn("等待收取成品", "Collecting output");
                movement.cancel();
                ticks = 0;
                return;
            }
            if (recipe.kind == Kind.TERRA_PLATE && matchesDeposit(mc, state, ingredients.size())) {
                status = zhEn("等待凝聚，需持续供魔 ", "Waiting for mana supply ") + state.mana + "/" + recipe.mana;
                // Plate inputs are real entities. Recover them before vanilla's five-minute despawn.
                if (ticks > 4800 || BotaniaMovement.drops(mc, station, 0, 1).stream()
                        .anyMatch(drop -> drop.lifespan > 0 && drop.age >= drop.lifespan - 300)) {
                    phase = Phase.RECLAIM;
                    status = zhEn("供魔过慢，收回凝聚板材料", "Mana too slow, retrieving plate inputs");
                    ticks = 0;
                }
                return;
            }
        } else {
            boolean accepted = switch (step.action) {
                case FILL -> state.water && emptyBuckets(mc) > bucketsBefore;
                case INPUT -> matchesDeposit(mc, state, deposited() + 1);
                case ROCK -> BotaniaMovement.drops(mc, station, 0, 1.0).stream()
                        .anyMatch(d -> ItemKeyAdapter.stackMatches(d.getEntityItem(), recipe.livingrock));
                default -> false;
            };
            if (accepted && debitSeen) { advance(); return; }
        }
        if (throwAction(step) && ticks >= 45 && debitSeen && now == inputBefore
                && matchesDeposit(mc, state, deposited()) && BotaniaMovement.drops(mc, station, 0.5, 2.0).isEmpty()
                && retries < 2) {
            // The server first debited this one item, then the player picked it back up unchanged.
            retries++;
            ticks = 0;
            phase = Phase.APPROACH;
            return;
        }
        if (ticks >= RECEIPT_TIMEOUT)
            hold(mc, zhEn("未确认上次投料或触发结果，请核对设备 ", "Unconfirmed action. Check the station: ") + station);
    }

    private void reclaim(Minecraft mc) {
        if (outputDrop(mc) != null || BotaniaInventory.outputCount(mc, recipe) > outputBefore) {
            movement.cancel();
            phase = Phase.COLLECT;
            ticks = 0;
            return;
        }
        var drops = BotaniaMovement.drops(mc, station, 0, 1);
        if (drops.isEmpty() && plateBefore.entrySet().stream().allMatch(e -> count(mc, e.getKey()) >= e.getValue())) {
            movement.cancel();
            nextRound(0);
            hold(mc, zhEn("已收回材料，补足魔力后可继续", "Inputs retrieved. Resume once the mana supply is ready"));
            return;
        }
        if (++ticks > COLLECT_TIMEOUT) {
            hold(mc, zhEn("请核对凝聚板和收回的材料", "Check the plate and the retrieved materials"));
            return;
        }
        if (drops.isEmpty()) return;
        var remaining = new ArrayList<>(ingredients);
        for (var drop : drops) {
            if (oldDrops.contains(drop.getEntityId()) || drop.getEntityItem().stackSize != 1
                    || !remaining.remove(ItemKeyAdapter.fromStack(drop.getEntityItem()))) {
                hold(mc, zhEn("凝聚板材料发生变化，未自动捡取", "Plate items changed. Pickup stopped"));
                return;
            }
        }
        movement.collect(mc, drops.get(0));
    }

    private EntityItem outputDrop(Minecraft mc) {
        for (var drop : BotaniaMovement.drops(mc, station, 2, 3)) {
            if (oldDrops.contains(drop.getEntityId())) continue;
            var stack = drop.getEntityItem();
            if (recipe.isOutput(stack) && (!ingredients.contains(recipe.output) || stack.stackSize >= recipe.outputCount))
                return drop;
        }
        return null;
    }

    private void collect(Minecraft mc, StationSnapshot state) {
        boolean returned = true;
        EntityItem drop = outputDrop(mc);
        for (var rune : returnedRunes.entrySet()) {
            if (count(mc, rune.getKey()) >= rune.getValue()) continue;
            returned = false;
            if (drop == null) for (var item : BotaniaMovement.drops(mc, station, 2, 3)) {
                if (!oldDrops.contains(item.getEntityId()) && ItemKeyAdapter.stackMatches(item.getEntityItem(), rune.getKey())) {
                    drop = item;
                    break;
                }
            }
        }
        int gain = BotaniaPlan.confirmedGain(outputBefore, BotaniaInventory.outputCount(mc, recipe),
                expectedGain, state.contents.isEmpty() && state.manaTarget == 0, returned);
        if (gain > 0) {
            completed += gain;
            movement.cancel();
            if (completed >= target) end(mc, zhEn("已完成", "Completed"));
            else nextRound(recipe.kind == Kind.RUNIC_ALTAR ? 65 : 5);
            return;
        }
        if (++ticks > COLLECT_TIMEOUT) {
            hold(mc, returned ? zhEn("未确认成品入包，未重复投料", "Output not collected. No duplicate inputs sent")
                    : zhEn("请收回祭坛返还的符文", "Collect the runes returned by the altar"));
            return;
        }
        if (drop != null && ticks > 6) movement.collect(mc, drop);
    }

    private void purify(Minecraft mc, StationSnapshot state) {
        daisy.tick(mc, state, movement);
        completed += daisy.takeConfirmed();
        status = daisy.status();
        if (daisy.failed()) {
            hold(mc, status);
        } else if (daisy.done()) {
            movement.cancel();
            if (completed >= target) end(mc, zhEn("已完成", "Completed"));
            else nextRound(4);
        }
    }
}
