package com.gtnhrts.production.execution;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.RtsConfig;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.MachineToolLoans;
import com.gtnhrts.production.execution.actions.MachineInputLoans;
import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.OpeningInventory;
import com.gtnhrts.production.execution.actions.PutItemAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationRegistry.StorageSelector.DepositCandidate;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** One order, including its in-session replans. An inventory increase by itself never authorizes a return. */
final class OrderStorageReturns {
    private record Kind(ItemKey key, NBTTagCompound tags) {
        static Kind of(ItemStack stack) {
            if (stack == null || stack.stackSize <= 0) return null;
            ItemKey key = ItemKeyAdapter.fromStack(stack);
            if (key == null || key.isFluid() || key.isSmelteryFluid()) return null;
            return new Kind(key, identityTags(key, stack.getTagCompound()));
        }
    }

    static NBTTagCompound identityTags(ItemKey key, NBTTagCompound original) {
        if (original == null) return null;
        var tag = (NBTTagCompound) original.copy();
        // Wear may change while crafting. Preserve material, names, enchantments, upgrades and all other tags.
        if (GtCraftTools.ID.equals(key.registryId)) tag.getCompoundTag("GT.ToolStats").removeTag("Damage");
        if (key.registryId.contains("#tic=")) tag.getCompoundTag("InfiTool").removeTag("Damage");
        return tag.hasNoTags() ? null : tag;
    }

    static final class Counts {
        final int[] slots = new int[36];
        private ItemStack[] originalTools;
        int total;

        void observe(int slot, ItemStack stack) {
            slots[slot] = stack.stackSize;
            total += stack.stackSize;
            // ItemKey groups ordinary tools regardless of wear. Preserve the original metadata
            // and NBT locally, just as we preserve GT and Tinkers' raw tool data before use.
            var item = stack.getItem();
            var tag = stack.getTagCompound();
            boolean metadataWear = item.isDamageable() && !item.getHasSubtypes();
            if (!metadataWear && (tag == null || !tag.hasKey("GT.ToolStats") && !tag.hasKey("InfiTool"))) return;
            if (originalTools == null) originalTools = new ItemStack[slots.length];
            originalTools[slot] = stack.copy();
        }

        // The loan can wear during crafting. A personal tool of the same type must remain identifiable,
        // even after the player swaps slots or a worn tool breaks while the order is paused.
        boolean originalToolsIntact(Counts now, int outstanding) {
            // A second tool picked up since the loan is not interchangeable with the one we borrowed.
            if (now.originalTools != null && now.total - total != outstanding) return false;
            if (originalTools == null) return true;
            if (now.originalTools == null) return false;
            for (int slot = 0; slot < slots.length; slot++) {
                if (originalTools[slot] != null
                        && !ItemStack.areItemStacksEqual(originalTools[slot], now.originalTools[slot])) return false;
            }
            return true;
        }
    }

    private static Map<Kind, Counts> inventory(Minecraft mc) {
        var counts = new LinkedHashMap<Kind, Counts>();
        var bag = mc.thePlayer.inventory.mainInventory;
        for (int slot = 0; slot < ProductionInventory.limit(bag); ++slot) {
            Kind kind = Kind.of(bag[slot]);
            if (kind == null) continue;
            var count = counts.computeIfAbsent(kind, ignored -> new Counts());
            count.observe(slot, bag[slot]);
        }
        return counts;
    }

    /** Replacing a block, changing dimensions or changing the linked terminal must invalidate the loan. */
    private record Source(BlockPos3 pos, BlockPos3 partner, WeakReference<TileEntity> tile,
                          WeakReference<TileEntity> other, Object link, WeakReference<Object> grid, OpeningInventory opening) {
        private static TileEntity tileAt(Minecraft mc, BlockPos3 pos) {
            return pos == null || WorldStation.isZeroWalkVirtualStorage(pos) ? null
                    : mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        }

        static Source observe(Minecraft mc, BlockPos3 pos) {
            var partner = StorageAccessConfig.get().chestPartner(pos);
            Object link = WorldStation.AE2_WIRELESS_POS.equals(pos)
                    ? UnifiedStorageBridge.wirelessLinkIdentity(UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer))
                    : null;
            var tile = tileAt(mc, pos);
            return new Source(pos, partner, new WeakReference<>(tile),
                    new WeakReference<>(tileAt(mc, partner)), link, null, OpeningInventory.capture(tile, pos));
        }

        Source onReceipt(Minecraft mc) {
            var open = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (!UnifiedStorageBridge.isAe2MonitorableContainer(open)
                    || !pos.equals(UnifiedStorageBridge.openedTerminal(mc, open, null))) return this;
            Object id = UnifiedStorageBridge.clientGrid(open);
            return id == null ? this : new Source(pos, partner, tile, other, link, new WeakReference<>(id), null);
        }

        boolean valid(Minecraft mc, boolean returningLoan) {
            if (!permitted(mc, pos, returningLoan)) return false;
            // Compare the live grid when the original window exposed one, never a cached alias.
            if (grid != null) {
                var open = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (UnifiedStorageBridge.isAe2MonitorableContainer(open)
                        && pos.equals(UnifiedStorageBridge.openedTerminal(mc, open, null))
                        && (grid.get() == null || grid.get() != UnifiedStorageBridge.clientGrid(open))) return false;
            }
            if (WorldStation.AE2_WIRELESS_POS.equals(pos))
                return link != null && link.equals(UnifiedStorageBridge.wirelessLinkIdentity(
                        UnifiedStorageBridge.findLinkedWirelessTerminalStack(mc.thePlayer)));
            if (opening != null) return opening.matches(tileAt(mc, pos));
            return tile.get() != null && tile.get() == tileAt(mc, pos) && !tile.get().isInvalid()
                    && Objects.equals(partner, StorageAccessConfig.get().chestPartner(pos))
                    && (partner == null || other.get() != null && other.get() == tileAt(mc, partner)
                    && !other.get().isInvalid());
        }
    }

    private static boolean permitted(Minecraft mc, BlockPos3 pos, boolean returningLoan) {
        var registry = StationRegistry.get();
        if (pos == null || WorldStation.isVirtualBackpackPos(pos)
                || !registry.acceptsTerminalDeposit(pos, InputOverrideHandler.getPlayerFeet(mc.thePlayer))) return false;
        if (WorldStation.AE2_WIRELESS_POS.equals(pos)) return true;
        var tile = Source.tileAt(mc, pos);
        if (tile == null || tile.isInvalid()) return false;
        // 贴在挤压机旁的木桶也可能是玩家存放模头的地方。只允许有实取回执的借件原路归还。
        return StorageReturnPolicy.allowedDestination(returningLoan,
                FunctionalDrawer.isDrawer(tile) || !UnifiedStorageBridge.isRestrictedNonDepositTile(tile),
                registry.isAutomationBufferStorage(mc.theWorld, pos));
    }

    private static final class Receipt {
        Kind kind;
        Counts before;
        boolean carrier, metered, byproduct;
        final Source borrowedFrom;
        int sourceSlot = -1;
        final boolean reusable;
        final Set<BlockPos3> refused = new HashSet<>();
        int remaining;

        Receipt(Kind kind, Counts before, Source borrowedFrom, boolean reusable, int remaining) {
            this.kind = kind;
            this.before = before;
            this.borrowedFrom = borrowedFrom;
            this.reusable = reusable;
            this.remaining = remaining;
        }

        boolean enabled() {
            if (carrier) return true;
            return borrowedFrom == null ? RtsConfig.storeByproducts : RtsConfig.returnBorrowedTools
                    && StorageReturnPolicy.applies(RtsConfig.toolReturnList, kind.key, reusable);
        }
    }

    private final ArrayList<Receipt> receipts = new ArrayList<>();
    private final Set<ItemKey> craftedTools = new HashSet<>();
    private String world;
    private Map<Kind, Counts> before;
    private Map<Kind, Counts> personal;
    private WeakReference<EntityPlayer> player;
    private ItemKey intermediate;
    private int priorOutput;
    private Map<ItemKey, Integer> priorExtras;
    private ActiveMachineRun collecting;
    private Receipt pending;
    private int requested, beforePut, returningSlot;
    private String lastSkipped;
    private BlockPos3 destination;
    private int skipped;

    final MachineInputLoans inputs = new MachineInputLoans();
    final MachineToolLoans mounted = new MachineToolLoans();

    boolean hasReceipts() { return !receipts.isEmpty() || mounted.pending() || inputs.pending(); }

    private boolean currentWorld() {
        return Objects.equals(world, StorageAccessConfig.get().worldId());
    }

    void start(Minecraft mc) {
        if (personal != null) return;
        observeInventory(mc);
        player = new WeakReference<>(mc.thePlayer);
        world = StorageAccessConfig.get().worldId();
        personal = inventory(mc);
    }

    // A new order takes a new personal snapshot, but salt left by an earlier order is still
    // surplus. Only confirmed side outputs create a balance. A later pickup never restores it.
    private static WeakReference<EntityPlayer> owner = new WeakReference<>(null);
    private static final Map<Kind, Surplus> extras = new LinkedHashMap<>();

    private static final class Surplus {
        final ItemStack sample;
        int last, available;

        Surplus(ItemStack stack) { sample = stack.copy(); }

        void observe(int current) {
            available = Math.max(0, available - Math.max(0, last - current));
            last = current;
        }
    }

    private static int matching(ItemStack[] bag, ItemStack sample) {
        int count = 0;
        for (int i = 0; i < ProductionInventory.limit(bag); i++) {
            ItemStack stack = bag[i];
            if (stack != null && stack.stackSize > 0 && stack.isItemEqual(sample)
                    && ItemStack.areItemStackTagsEqual(stack, sample)) count += stack.stackSize;
        }
        return count;
    }

    static void observeInventory(Minecraft mc) {
        if (owner.get() != mc.thePlayer || mc.thePlayer == null && !extras.isEmpty()) {
            extras.clear();
            owner = new WeakReference<>(mc.thePlayer);
        }
        if (extras.isEmpty()) return;
        var inventory = mc.thePlayer.inventory;
        // A stack on the cursor may just be moving to another slot.
        if (inventory.getItemStack() != null) return;
        extras.values().removeIf(item -> {
            item.observe(matching(inventory.mainInventory, item.sample));
            return item.available == 0;
        });
    }

    private static void rememberExtra(Minecraft mc, Receipt receipt, Counts counts) {
        for (int i = 0; i < counts.slots.length; i++) {
            if (counts.slots[i] <= receipt.before.slots[i]) continue;
            var stack = mc.thePlayer.inventory.mainInventory[i];
            if (stack.getMaxStackSize() <= 1 || stack.isItemStackDamageable()) return;
            var item = extras.computeIfAbsent(receipt.kind, k -> new Surplus(stack));
            item.observe(counts.total);
            item.available = Math.min(counts.total, item.available + receipt.remaining);
            receipt.byproduct = true;
            return;
        }
    }

    private static int surplus(Kind kind) {
        var extra = RtsConfig.storeByproducts ? extras.get(kind) : null;
        return extra == null ? 0 : extra.available;
    }

    static boolean isSurplus(ItemStack stack) {
        return !extras.isEmpty() && surplus(Kind.of(stack)) >= stack.stackSize;
    }

    /** Rank eligible stacks only. Recount after each deposit so the last required stack stays with us. */
    int offloadRank(ItemStack stack, Map<ItemKey, Integer> upcoming, Set<ItemKey> soon) {
        long needed = 0;
        for (var entry : upcoming.entrySet()) {
            if (ItemKeyAdapter.stackMatches(stack, entry.getKey())) needed += entry.getValue();
        }
        if (needed > 0) {
            var current = player == null ? null : player.get();
            if (current == null || matching(current.inventory.mainInventory, stack) - stack.stackSize < needed)
                return soon.stream().anyMatch(key -> ItemKeyAdapter.stackMatches(stack, key)) ? 2 : 1;
        }
        if (isSurplus(stack)) return -2;
        if (needed > 0) return -1;
        var kind = Kind.of(stack);
        for (var receipt : receipts) {
            if (receipt.remaining > 0 && receipt.borrowedFrom == null && receipt.kind.equals(kind)) return -1;
        }
        return 0;
    }

    int personalCount(ItemKey key) {
        if (personal == null) return 0;
        int count = 0;
        for (var entry : personal.entrySet())
            if (entry.getKey().key.matches(key)) count += entry.getValue().total;
        return count;
    }

    boolean personalTool(net.minecraft.inventory.Slot slot) {
        int index = slot.getSlotIndex();
        if (personal == null || index < 0 || index >= 36) return true;
        Counts own = personal.get(Kind.of(slot.getStack()));
        return own != null && own.slots[index] > 0;
    }

    static boolean reusable(ProductionPlan plan, ItemKey key) {
        return plan.stages.stream().anyMatch(stage -> stage.requiredTools.stream().anyMatch(key::matches)
                || stage.recipe.inputs.stream().anyMatch(spec -> spec.nonConsumed && !spec.isProgrammedCircuit && spec.accepts(key)));
    }

    boolean trackOutput(ProductionPlan plan, ItemKey output) {
        if (output == null || output.isFluid() || output.isSmelteryFluid() || plan.isProduct(output)) return false;
        if (craftedTools.contains(output)) return false;
        if (!StorageReturnPolicy.toolForStorage(output) && !reusable(plan, output)) return true;
        craftedTools.add(output);
        return false;
    }

    void begin(IExecutionStep step, ProductionPlan plan, int stageIndex) {
        if (step instanceof MachineProcessAction machine) {
            machine.withToolLoans(mounted);
            machine.onCarrierChange(this::convertedCarrier);
        }
        if (step instanceof CraftStationAction craft) craft.withPersonalTools(this::personalTool);
        before = null;
        collecting = null;
        priorExtras = null;
        intermediate = null;
        if (step instanceof MachineProcessAction machine && machine.restoring())
            return;
        if (step instanceof StorageFetchAction fetch && (fetch.borrowingCarrier() || fetch.hasFluidRequest() || RtsConfig.returnBorrowedTools || RtsConfig.storeByproducts)
                && !WorldStation.isVirtualBackpackPos(fetch.getChestPos())) {
            var mc = Minecraft.getMinecraft();
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
            start(mc);
            before = inventory(mc);
            var source = Source.observe(mc, fetch.getChestPos());
            fetch.onCarrierReceipt(stack -> {
                if (before == null || !currentWorld() || !ItemKeyAdapter.isPartialFluidContainer(stack)) return;
                var kind = Kind.of(stack);
                if (kind == null || before.containsKey(kind)) return;
                var now = inventory(mc);
                if (now.getOrDefault(kind, new Counts()).total != 1) return;
                var receipt = new Receipt(kind, new Counts(), source.onReceipt(mc), false, 1);
                receipt.carrier = receipt.metered = true;
                receipts.add(receipt);
                before = now;
            });
            fetch.onSolidReceipt((key, count) -> {
                if (before == null || !currentWorld()) return;
                if (fetch.borrowingCarrier()) {
                    var now = inventory(mc);
                    var receipt = credit(key, count, now, source.onReceipt(mc), false);
                    if (receipt == null || count != 1) throw new ClickReceipts.Hold("借用容器回执与背包不符");
                    receipt.carrier = true;
                    for (var stack : ProductionInventory.slots(mc.thePlayer.inventory.mainInventory)) {
                        if (!receipt.kind.equals(Kind.of(stack))) continue;
                        if (!fetch.acceptsCarrier(stack)) throw new ClickReceipts.Hold("借回的实物与选定容器不符");
                        inputs.borrow(stack, result -> {
                            // 仅由该笔借罐的双端转换回执更新。暂存液未回倒前不得交出容器。
                            receipt.remaining = 0;
                            if (result == null) return;
                            receipt.kind = Kind.of(result);
                            var counts = inventory(mc).get(receipt.kind);
                            if (counts == null || counts.total < 1) throw new ClickReceipts.Hold("未核实借罐归位");
                            receipt.before = new Counts();
                            receipt.before.total = counts.total - 1;
                            // 同款空罐可能逆序回倒，按实际转换顺序结算新的背包基线。
                            receipts.remove(receipt);
                            receipts.add(receipt);
                            receipt.remaining = 1;
                        });
                        break;
                    }
                    before = now;
                    return;
                }
                if (plan.isProduct(key)) return;
                boolean reusable = reusable(plan, key);
                boolean loan = StorageReturnPolicy.applies(RtsConfig.toolReturnList, key, reusable);
                var now = inventory(mc);
                if (loan && RtsConfig.returnBorrowedTools) {
                    var receipt = credit(key, count, now, source.onReceipt(mc), reusable);
                    if (receipt != null) {
                        receipt.sourceSlot = fetch.sourceSlotIndex();
                        var after = now.get(receipt.kind);
                        int slot = -1;
                        for (int i = 0; i < after.slots.length; i++)
                            if (after.slots[i] - receipt.before.slots[i] == count) { slot = i; break; }
                        ItemMovements.loan(receipt.kind.key, count, source.pos, receipt.sourceSlot, slot);
                    } else {
                        ItemMovements.record(ItemMovements.Status.UNKNOWN, ItemMovements.Action.BORROW, key, 0,
                                ItemMovements.at(source.pos, fetch.sourceSlotIndex()), ItemMovements.bag(-1),
                                zhEn("借件与自带物品无法区分，保留在背包", "Could not distinguish loan from personal items"));
                    }
                } else if (loan || reusable || StorageReturnPolicy.applies("tools", key, false)) {
                    ItemMovements.record(ItemMovements.Status.SKIPPED, ItemMovements.Action.RESTORE, key, 0,
                            ItemMovements.bag(-1), ItemMovements.at(source.pos, fetch.sourceSlotIndex()),
                            !RtsConfig.returnBorrowedTools ? zhEn("已关闭借件归还", "Loan returns disabled")
                                    : zhEn("不在借件归还名单内", "Outside the tool return list"));
                } else if (RtsConfig.storeByproducts) {
                    credit(key, count, now, null, false);
                }
                before = now;
            });
        } else if ((step instanceof IExecutionStep.FluidCollector || step instanceof CraftStationAction)
                && stageIndex >= 0 && stageIndex < plan.stages.size()) {
            var recipe = plan.stages.get(stageIndex).recipe;
            ItemKey output = recipe.primaryOutput;
            // 新做的透镜、模头等留在玩家身上，后续腾槽时也保留。普通中间件只归还已收货而未消耗的部分。
            boolean returnable = trackOutput(plan, output);
            for (var extra : recipe.extraOutputs) trackOutput(plan, extra.item);
            if (!RtsConfig.storeByproducts) return;
            var mc = Minecraft.getMinecraft();
            if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
            start(mc);
            if (returnable) intermediate = output;
            if (intermediate == null && recipe.extraOutputs.isEmpty()) return;
            if (step instanceof IExecutionStep.FluidCollector collector) {
                collecting = collector.getRun();
                priorExtras = Map.copyOf(collecting.receivedByproducts);
                priorOutput = collecting.collectedOutput;
            } else priorOutput = ((CraftStationAction) step).confirmedOutput();
            before = inventory(mc);
        }
    }

    void finish(Minecraft mc, IExecutionStep step, ItemKey target) {
        if (step instanceof StorageFetchAction fetch) {
            fetch.onSolidReceipt(null);
            fetch.onCarrierReceipt(null);
        }
        if (before != null && currentWorld() && (collecting != null || intermediate != null)) {
            var now = inventory(mc);
            int delivered = collecting != null ? collecting.collectedOutput : ((CraftStationAction) step).confirmedOutput();
            if (intermediate != null && delivered > priorOutput)
                credit(intermediate, delivered - priorOutput, now, null, false);
            if (collecting != null) for (var extra : collecting.receivedByproducts.entrySet()) {
                int delta = extra.getValue() - priorExtras.getOrDefault(extra.getKey(), 0);
                if (delta > 0 && !extra.getKey().matches(target) && !craftedTools.contains(extra.getKey())) {
                    var receipt = credit(extra.getKey(), delta, now, null, false);
                    if (receipt != null) rememberExtra(mc, receipt, now.get(receipt.kind));
                }
            }
        }
        collecting = null;
        intermediate = null;
        before = null;
        priorExtras = null;
    }

    // Only a verified pour or drain may update a borrowed carrier. Never substitute a
    // personal cell when multiple identical candidates remain after the conversion.
    private void convertedCarrier(ItemStack from, ItemStack to) {
        if (receipts.isEmpty() || !currentWorld()) return;
        var old = Kind.of(from);
        for (var receipt : receipts) {
            if (!receipt.metered || !receipt.kind.equals(old) || receipt.remaining != 1) continue;
            var now = inventory(Minecraft.getMinecraft());
            var updated = Kind.of(to);
            if (updated == null || now.containsKey(old) || now.getOrDefault(updated, new Counts()).total != 1) {
                receipt.remaining = 0;
                return;
            }
            receipt.kind = updated;
            return;
        }
    }

    private Receipt credit(ItemKey key, int count, Map<Kind, Counts> now, Source source, boolean reusable) {
        // An unrelated pickup, an ambiguous NBT variant or an unsettled receipt must not create credit.
        Kind received = null;
        Counts baseline = null;
        for (var entry : now.entrySet()) {
            Kind kind = entry.getKey();
            if (!kind.key.matches(key)) continue;
            Counts old = before.getOrDefault(kind, new Counts());
            int increase = entry.getValue().total - old.total;
            if (increase <= 0) continue;
            if (received != null || increase != count) return null;
            received = kind;
            baseline = old;
        }
        if (received == null) return null;
        var receipt = new Receipt(received, baseline, source, reusable, count);
        receipts.add(receipt);
        return receipt;
    }

    void protectLoans(Set<ItemKey> protectedItems) {
        mounted.protect(protectedItems);
        inputs.protect(protectedItems);
        protectedItems.addAll(craftedTools);
        for (var item : receipts) if (item.borrowedFrom != null) protectedItems.add(item.kind.key);
    }

    boolean protects(ItemStack stack) {
        return protects(stack, null);
    }

    /** Count a removable stack only once, even when many identical stacks share one allowance. */
    java.util.function.Predicate<ItemStack> previewProtection() {
        var remaining = new LinkedHashMap<Kind, Integer>();
        return stack -> protects(stack, remaining);
    }

    private boolean protects(ItemStack stack, Map<Kind, Integer> preview) {
        if (protectsLoan(stack)) return true;
        Kind kind = Kind.of(stack);
        Counts own = personal == null ? null : personal.get(kind);
        if (own == null) return false;
        if (stack.getMaxStackSize() <= 1 || stack.isItemStackDamageable()) return true;
        var current = player.get();
        if (current == null) return true;
        // New receipts already appear in the inventory increase, so never add the two quantities.
        int available = preview != null && preview.containsKey(kind) ? preview.get(kind)
                : Math.max(surplus(kind), matching(current.inventory.mainInventory, stack) - own.total);
        if (available < stack.stackSize) return true;
        if (preview != null) preview.put(kind, available - stack.stackSize);
        return false;
    }

    /** 自带的普通材料可在随身合成背包内周转。借件、工具和装液容器仍留在原处。 */
    boolean canStowInCraftBag(ItemStack stack) {
        return stack != null && stack.stackSize > 0 && stack.getMaxStackSize() > 1
                && !stack.isItemStackDamageable() && !protectsLoan(stack)
                && !com.gtnhrts.compat.BackpackStorageBridge.isAnyBackpackItem(stack)
                && !ItemKeyAdapter.isEmptyFluidContainer(stack) && ItemKeyAdapter.getContainedFluid(stack) == null;
    }

    private boolean protectsLoan(ItemStack stack) {
        if (inputs.protects(stack) || mounted.protects(stack)) return true;
        for (var tool : craftedTools) if (ItemKeyAdapter.stackMatches(stack, tool)) return true;
        for (var item : receipts) {
            if (item.borrowedFrom != null && ItemKeyAdapter.stackMatches(stack, item.kind.key)) return true;
        }
        return false;
    }

    private static BlockPos3 selectDestination(Minecraft mc, Receipt item, ItemStack stack, int amount) {
        if (item.borrowedFrom != null)
            return item.borrowedFrom.valid(mc, true) ? item.borrowedFrom.pos : null;
        var registry = StationRegistry.get();
        var feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        var known = registry.getStorageContentsSnapshot();
        var choices = new ArrayList<DepositCandidate>();
        for (var device : registry.getStationsOfType(StationType.STORAGE)) {
            BlockPos3 pos = device.pos;
            if (item.refused.contains(pos) || device.naturalWater || !permitted(mc, pos, false)) continue;
            var tile = Source.tileAt(mc, pos);
            if (FunctionalDrawer.isDrawer(tile)) {
                var batch = stack.copy();
                batch.stackSize = amount;
                var drawer = FunctionalDrawer.destination(tile, batch);
                if (drawer != null) choices.add(new DepositCandidate(pos, 1, drawer.empty() ? 0 : 1));
                continue;
            }
            if (amount != stack.stackSize && (WorldStation.AE2_WIRELESS_POS.equals(pos)
                    || UnifiedStorageBridge.isAe2TerminalOrChest(tile))
                    && ProductionInventory.freeBackpackSlots(mc.thePlayer.inventory.mainInventory) == 0) continue;
            int matching = known.getOrDefault(pos, Map.of()).getOrDefault(item.kind.key, 0);
            choices.add(byproductCandidate(pos, registry.getKnownFreeSlots(pos), matching, stack.getMaxStackSize(), amount));
        }
        return StationRegistry.StorageSelector.selectByproductDeposit(choices, feet, StorageAccessConfig.get());
    }

    /** Once a click is sent we cannot retry a partial return in another chest. Require room for the whole receipt. */
    static DepositCandidate byproductCandidate(BlockPos3 pos, int free, int matching, int limit, int amount) {
        int slots = ProductionJob.StorageFullGuardPolicy.terminalDepositSlots(free, matching, limit, amount);
        return new DepositCandidate(pos, slots, matching > 0 ? 1 : 0);
    }

    private static ItemMovements.Action returnAction(Receipt item) {
        return item.borrowedFrom == null ? ItemMovements.Action.STORE : ItemMovements.Action.RESTORE;
    }

    private void skipped(Receipt item, String reason) {
        skipped++;
        lastSkipped = item.kind.key.displayName + " · " + reason;
        ItemMovements.record(ItemMovements.Status.SKIPPED, returnAction(item), item.kind.key, 0,
                ItemMovements.bag(-1), item.borrowedFrom == null ? "" : ItemMovements.at(item.borrowedFrom.pos, item.sourceSlot),
                reason);
    }

    PutItemAction next(Minecraft mc, ProductionPlan plan, Map<ItemKey,Integer> otherDemand) {
        pending = null;
        if (receipts.isEmpty()) return null;
        var bag = inventory(mc);
        while (!receipts.isEmpty()) {
            // Newest first: each receipt protects the stock already in the bag at the time it arrived.
            Receipt item = receipts.get(receipts.size() - 1);
            if (item.byproduct) {
                var extra = extras.get(item.kind);
                item.remaining = extra == null ? 0 : Math.min(item.remaining, extra.available);
            }
            Counts counts = bag.get(item.kind);
            Counts own = personal.getOrDefault(item.kind, item.before);
            int keep = Math.max(item.before.total, own.total);
            if (item.borrowedFrom == null && !otherDemand.isEmpty())
                keep = Math.max(keep, StorageCapacity.countMatching(otherDemand,item.kind.key));
            if (item.remaining <= 0 || !currentWorld() || counts == null || counts.total <= keep
                    || !item.carrier && plan.isProduct(item.kind.key) || !item.enabled()) {
                if (item.carrier && item.remaining > 0)
                    skipped(item, zhEn("未能核实借用容器", "Could not verify the borrowed container"));
                else if (item.remaining > 0 && currentWorld()) {
                    String reason = !item.enabled()
                            ? zhEn("已关闭归还或不在归还名单内", "Returns disabled or outside the return list")
                            : plan.isProduct(item.kind.key)
                            ? zhEn("订单成品留在背包", "Keeping the order product")
                            : counts == null || counts.total <= item.before.total
                            ? zhEn("背包中已无可核实的本单余量", "No verified surplus left in the inventory")
                            : counts.total <= own.total
                            ? zhEn("保留自带物品", "Keeping personal items")
                            : zhEn("为其他订单保留", "Reserved for another order");
                    ItemMovements.record(ItemMovements.Status.SKIPPED, returnAction(item), item.kind.key, 0,
                            ItemMovements.bag(-1), item.borrowedFrom == null ? ""
                                    : ItemMovements.at(item.borrowedFrom.pos, item.sourceSlot), reason);
                }
                receipts.remove(receipts.size() - 1);
                continue;
            }
            if (!item.before.originalToolsIntact(counts, item.remaining)) {
                skipped(item, zhEn("同款自带工具有变化，无法确认借件", "Personal tools changed, cannot identify the loan"));
                receipts.remove(receipts.size() - 1);
                continue;
            }
            for (int slot = 0; slot < counts.slots.length; ++slot) {
                // A credited surplus may have merged with a personal stack. Only split the increase.
                if (TaskManager.isReservedProductionHotbarSlot(slot) && own.slots[slot] == 0) continue;
                int amount = StorageReturnPolicy.available(item.remaining, counts.total, keep,
                        counts.slots[slot], Math.max(item.before.slots[slot], own.slots[slot]));
                if (amount <= 0) continue;
                var stack = mc.thePlayer.inventory.mainInventory[slot];
                if (!item.carrier && inputs.protects(stack)) continue;
                BlockPos3 selected = selectDestination(mc, item, stack, amount);
                if (selected == null) continue;
                var source = item.borrowedFrom != null ? item.borrowedFrom : Source.observe(mc, selected);
                pending = item;
                destination = selected;
                requested = amount;
                returningSlot = slot;
                beforePut = counts.total;
                // Reserve before dispatch. An interrupted click is never dispatched a second time by a replan.
                item.remaining -= amount;
                return PutItemAction.orderReturn(selected, item.kind.key, stack, slot, amount,
                        () -> currentWorld() && item.enabled() && source.valid(mc, item.borrowedFrom != null))
                        .preferOriginalSlot(item.sourceSlot);
            }
            skipped(item, item.borrowedFrom != null
                    ? zhEn("无法核实原容器、不可写或物品受保护", "Source not verified, read-only, or item protected")
                    : zhEn("无合适的可写仓位或物品受保护", "No writable space or item protected"));
            receipts.remove(receipts.size() - 1);
        }
        return null;
    }

    BlockPos3 destination() { return destination; }

    void settled(Minecraft mc, PutItemAction action, boolean success) {
        var item = pending;
        pending = null;
        if (item == null) return;
        var count = inventory(mc).get(item.kind);
        int decrease = beforePut - (count == null ? 0 : count.total);
        int stored = success ? requested : action.confirmedReturnCount();
        if (stored > 0) {
            if (stored > requested || decrease != stored)
                throw new ClickReceipts.Hold("归仓回执与背包不符，请核对原容器");
            StationRegistry.get().rememberMove(destination, item.kind.key, stored, false);
            ItemMovements.confirmedAt(returnAction(item), destination, item.kind.key, stored);
            ItemMovements.move(returnAction(item),
                    item.kind.key, stored, ItemMovements.bag(returningSlot), ItemMovements.at(destination, action.returnedSlot()));
            com.gtnhrts.FailureLog.event("订单归仓 " + item.kind.key.displayName + " ×" + stored + " @" + destination);
            if (stored < requested) {
                item.remaining += requested - stored;
                if (item.borrowedFrom == null) item.refused.add(destination);
            }
        } else if (!action.attemptedReturn() && item.borrowedFrom == null && decrease == 0) {
            item.refused.add(destination);
            item.remaining += requested;
        } else {
            if (action.attemptedReturn()) {
                skipped++;
                lastSkipped = item.kind.key.displayName + " · " + zhEn("未确认存入", "Return not confirmed");
                ItemMovements.record(ItemMovements.Status.UNKNOWN, returnAction(item), item.kind.key, 0,
                        ItemMovements.bag(returningSlot), ItemMovements.at(destination, action.returnedSlot()),
                        action.getFailureReason());
            } else skipped(item, zhEn("原容器不可用或没有可用格", "Source unavailable or full"));
            item.remaining = 0;
        }
    }

    void reportSkipped() {
        if (skipped > 0) TaskManager.sendChat(zhEn("部分工具或余料未确认归仓，请检查背包和原容器。涉及 ",
                "Some returns were not confirmed. Check your inventory and containers. Entries: ") + skipped
                + (lastSkipped == null ? "" : " · " + lastSkipped));
        lastSkipped = null;
        skipped = 0;
    }
}
