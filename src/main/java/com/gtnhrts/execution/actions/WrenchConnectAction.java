package com.gtnhrts.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.api.Rotation;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.execution.HeadlessContainerHelper;
import gregtech.api.interfaces.metatileentity.IConnectable;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.util.GTUtility;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.Vec3;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.List;

/**
 * 100% legit Survival GT6 pipe &amp; cable connection action.
 *
 * <p>Walks within vanilla reach of a GT Fluid/Item Pipe or Cable, equips the player's real GT Wrench
 * (for pipes) or Wire Cutter (for cables), computes an exact 3x3 sub-face click coordinate via
 * {@link GTUtility#determineWrenchingSide}, and sends a genuine {@code playerController.onPlayerRightClick}
 * to connect each requested side.</p>
 */
public final class WrenchConnectAction implements IExecutionStep {
    private enum Phase {
        WALKING,
        CONNECTING,
        VERIFYING
    }

    private static final float[] GRID_SAMPLES = {0.50F, 0.15F, 0.85F};

    private final BlockPos3 pos;
    private final List<ForgeDirection> targetSides;
    private int sideIdx;
    private Phase phase = Phase.WALKING;
    private boolean pathStarted;
    private int swapWaitTicks;
    private int waitTicks;
    private int retries;
    private String failureReason = "";

    public WrenchConnectAction(BlockPos3 pos, List<ForgeDirection> targetSides) {
        this.pos = pos;
        this.targetSides = new ArrayList<>();
        if (targetSides != null) {
            for (ForgeDirection d : targetSides) {
                if (d != null && d != ForgeDirection.UNKNOWN) {
                    this.targetSides.add(d);
                }
            }
        }
    }

    @Override
    public Status tick(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            failureReason = "Not in world";
            return Status.FAILED;
        }
        if (sideIdx >= targetSides.size()) {
            return Status.DONE;
        }

        TileEntity te = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        IConnectable conn = extractConnectable(te);
        if (conn == null) {
            failureReason = "No GT connectable pipe/cable at " + pos;
            return Status.FAILED;
        }

        // Advance past any sides already connected
        while (sideIdx < targetSides.size() && conn.isConnectedAtSide(targetSides.get(sideIdx))) {
            GtnhRtsMod.LOG.info("[WrenchConnect] Pipe@{} already connected on {}", pos, targetSides.get(sideIdx));
            sideIdx++;
            retries = 0;
        }
        if (sideIdx >= targetSides.size()) {
            return Status.DONE;
        }

        switch (phase) {
            case WALKING: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (isWithinReach(mc)) {
                    BaritoneEngine.get().cancel();
                    phase = Phase.CONNECTING;
                    return Status.RUNNING;
                }
                if (!pathStarted) {
                    pathStarted = true;
                    BaritoneEngine.get().setGoalAndPath(Goals.near(pos.x, pos.y, pos.z, 3));
                    return Status.RUNNING;
                }
                BaritoneEngine.State st = BaritoneEngine.get().getState();
                if (st == BaritoneEngine.State.ARRIVED || st == BaritoneEngine.State.IDLE) {
                    if (isWithinReach(mc)) {
                        phase = Phase.CONNECTING;
                        return Status.RUNNING;
                    }
                    failureReason = "Arrived near " + pos + " but out of wrench reach";
                    return Status.FAILED;
                }
                if (st == BaritoneEngine.State.FAILED) {
                    failureReason = "Cannot walk to pipe @" + pos;
                    return Status.FAILED;
                }
                return Status.RUNNING;
            }

            case CONNECTING: {
                HeadlessContainerHelper.closeServerContainerSafely(mc);
                if (swapWaitTicks > 0) {
                    swapWaitTicks--;
                    return Status.RUNNING;
                }
                if (!isWithinReach(mc)) {
                    pathStarted = false;
                    phase = Phase.WALKING;
                    return Status.RUNNING;
                }
                boolean isCable = isCableTile(te);
                int foundSlot = findMatchingToolSlot(mc.thePlayer, isCable);
                if (foundSlot < 0) {
                    failureReason = isCable
                            ? "Missing usable GT Wire Cutter in inventory to connect cable @" + pos
                            : "Missing usable GT Wrench in inventory to connect pipe @" + pos;
                    return Status.FAILED;
                }
                if (foundSlot >= 9) {
                    equipTool(mc, isCable);
                    swapWaitTicks = 2;
                    return Status.RUNNING;
                }
                if (!equipTool(mc, isCable)) {
                    failureReason = isCable
                            ? "Missing usable GT Wire Cutter in inventory to connect cable @" + pos
                            : "Missing usable GT Wrench in inventory to connect pipe @" + pos;
                    return Status.FAILED;
                }
                ItemStack held = mc.thePlayer.getCurrentEquippedItem();
                if (!matchesTool(held, isCable)) {
                    swapWaitTicks = 1;
                    return Status.RUNNING;
                }
                ForgeDirection desired = targetSides.get(sideIdx);
                ClickTarget click = findWrenchClickTarget(mc, pos, desired);
                if (click == null) {
                    failureReason = "No clickable face on pipe @" + pos + " to connect side " + desired;
                    return Status.FAILED;
                }
                EntityPlayerSP player = mc.thePlayer;
                Vec3 eye = InputOverrideHandler.getEyePosition(player);
                Rotation rot = Rotation.lookAt(eye.xCoord, eye.yCoord, eye.zCoord,
                        click.hitVec.xCoord, click.hitVec.yCoord, click.hitVec.zCoord);
                player.rotationYaw = rot.yaw;
                player.rotationPitch = rot.pitch;
                if (mc.getNetHandler() != null) {
                    mc.getNetHandler().addToSendQueue(new C03PacketPlayer.C05PacketPlayerLook(
                            rot.yaw, rot.pitch, player.onGround));
                }
                boolean ok = mc.playerController.onPlayerRightClick(
                        player, mc.theWorld, held,
                        pos.x, pos.y, pos.z,
                        click.clickedFace.ordinal(), click.hitVec);
                if (ok) {
                    player.swingItem();
                }
                GtnhRtsMod.LOG.info("[WrenchConnect] Clicked {} face={} sub=({},{},{}) for side={} ok={}",
                        pos, click.clickedFace,
                        String.format("%.2f", click.fx), String.format("%.2f", click.fy), String.format("%.2f", click.fz),
                        desired, ok);
                waitTicks = 0;
                phase = Phase.VERIFYING;
                return Status.RUNNING;
            }

            case VERIFYING: {
                ForgeDirection desired = targetSides.get(sideIdx);
                if (conn.isConnectedAtSide(desired)) {
                    GtnhRtsMod.LOG.info("[WrenchConnect] Verified connection @{} side={}", pos, desired);
                    sideIdx++;
                    retries = 0;
                    phase = Phase.CONNECTING;
                    return sideIdx >= targetSides.size() ? Status.DONE : Status.RUNNING;
                }
                waitTicks++;
                if (waitTicks >= 8) {
                    retries++;
                    if (retries >= 3) {
                        failureReason = "Pipe @" + pos + " did not connect on side " + desired
                                + " (check neighbor accepts fluid/power/items)";
                        return Status.FAILED;
                    }
                    phase = Phase.CONNECTING;
                }
                return Status.RUNNING;
            }
        }
        return Status.RUNNING;
    }

    private boolean isWithinReach(Minecraft mc) {
        Vec3 eye = InputOverrideHandler.getEyePosition(mc.thePlayer);
        double dx = (pos.x + 0.5) - eye.xCoord;
        double dy = (pos.y + 0.5) - eye.yCoord;
        double dz = (pos.z + 0.5) - eye.zCoord;
        double reach = Math.max(3.5, (mc.playerController != null ? mc.playerController.getBlockReachDistance() : 4.5) - 0.25);
        return dx * dx + dy * dy + dz * dz <= reach * reach;
    }

    private static IConnectable extractConnectable(TileEntity te) {
        if (te == null) return null;
        if (te instanceof IConnectable) return (IConnectable) te;
        if (te instanceof IGregTechTileEntity) {
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (mte instanceof IConnectable) return (IConnectable) mte;
        }
        return null;
    }

    private static boolean isCableTile(TileEntity te) {
        if (te instanceof IGregTechTileEntity) {
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (mte != null) {
                String cls = mte.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
                return cls.contains("cable") || cls.contains("wire");
            }
        }
        return false;
    }

    private static int findMatchingToolSlot(EntityPlayerSP player, boolean needWireCutter) {
        if (player == null || player.inventory == null) return -1;
        int scanLen = com.gtnhrts.execution.GtnhToolMatchLogic.sanitizeMainInventoryScanLength(
                player.inventory.mainInventory.length);
        for (int i = 0; i < scanLen; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (matchesTool(st, needWireCutter)) {
                return i;
            }
        }
        return -1;
    }

    static boolean equipTool(Minecraft mc, boolean needWireCutter) {
        EntityPlayerSP player = mc.thePlayer;
        int found = findMatchingToolSlot(player, needWireCutter);
        if (found < 0) return false;
        if (found < 9) {
            player.inventory.currentItem = found;
            mc.playerController.updateController();
            return true;
        }
        int hotbarSlot = 8;
        for (int i = 8; i >= 0; i--) {
            if (player.inventory.mainInventory[i] == null) {
                hotbarSlot = i;
                break;
            }
        }
        HeadlessContainerHelper.swapMainInventoryToHotbar(mc, found, hotbarSlot);
        return true;
    }

    private static boolean matchesTool(ItemStack stack, boolean needWireCutter) {
        if (!com.gtnhrts.execution.GtnhToolMatcher.isToolStackUsable(stack)) return false;
        java.util.Set<String> classes = com.gtnhrts.execution.GtnhToolMatcher.collectToolClasses(stack);
        if (classes.contains(needWireCutter ? "cutter" : "wrench")) {
            return true;
        }
        String targetOre = needWireCutter ? "craftingToolWireCutter" : "craftingToolWrench";
        try {
            int[] ids = OreDictionary.getOreIDs(stack);
            if (ids != null) {
                for (int id : ids) {
                    if (targetOre.equals(OreDictionary.getOreName(id))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        String reg = cpw.mods.fml.common.registry.GameData.getItemRegistry().getNameForObject(stack.getItem());
        if ("gregtech:gt.metatool.01".equals(reg)) {
            int dmg = stack.getItemDamage();
            return needWireCutter
                    ? (dmg == 26 || dmg == 192 || dmg == 196 || dmg == 198 || dmg == 200)
                    : (dmg == 16 || dmg == 120 || dmg == 122 || dmg == 124);
        }
        return false;
    }

    static final class ClickTarget {
        final ForgeDirection clickedFace;
        final float fx, fy, fz;
        final Vec3 hitVec;

        ClickTarget(ForgeDirection clickedFace, float fx, float fy, float fz, Vec3 hitVec) {
            this.clickedFace = clickedFace;
            this.fx = fx;
            this.fy = fy;
            this.fz = fz;
            this.hitVec = hitVec;
        }
    }

    static ClickTarget findWrenchClickTarget(Minecraft mc, BlockPos3 pos, ForgeDirection desiredSide) {
        // Order candidate faces: prefer exposed (air/non-opaque) faces first, then any face
        List<ForgeDirection> faces = new ArrayList<>(6);
        List<ForgeDirection> blocked = new ArrayList<>(6);
        ForgeDirection[] prefOrder = {
                ForgeDirection.UP, ForgeDirection.NORTH, ForgeDirection.SOUTH,
                ForgeDirection.EAST, ForgeDirection.WEST, ForgeDirection.DOWN
        };
        for (ForgeDirection f : prefOrder) {
            Block nb = mc.theWorld.getBlock(pos.x + f.offsetX, pos.y + f.offsetY, pos.z + f.offsetZ);
            if (nb == null || !nb.isOpaqueCube()) {
                faces.add(f);
            } else {
                blocked.add(f);
            }
        }
        faces.addAll(blocked);

        for (ForgeDirection face : faces) {
            for (float a : GRID_SAMPLES) {
                for (float b : GRID_SAMPLES) {
                    float fx, fy, fz;
                    switch (face) {
                        case DOWN:  fx = a; fy = 0.0F; fz = b; break;
                        case UP:    fx = a; fy = 1.0F; fz = b; break;
                        case NORTH: fx = a; fy = b; fz = 0.0F; break;
                        case SOUTH: fx = a; fy = b; fz = 1.0F; break;
                        case WEST:  fx = 0.0F; fy = a; fz = b; break;
                        case EAST:  fx = 1.0F; fy = a; fz = b; break;
                        default:    continue;
                    }
                    if (GTUtility.determineWrenchingSide(face, fx, fy, fz) == desiredSide) {
                        Vec3 hv = Vec3.createVectorHelper(pos.x + fx, pos.y + fy, pos.z + fz);
                        return new ClickTarget(face, fx, fy, fz, hv);
                    }
                }
            }
        }
        return null;
    }

    @Override
    public String getStatusText() {
        ForgeDirection cur = sideIdx < targetSides.size() ? targetSides.get(sideIdx) : ForgeDirection.UNKNOWN;
        return RtsI18n.zhEn("正在连接管道 @", "Connecting pipe @") + pos + " -> " + cur;
    }

    @Override
    public String getFailureReason() {
        return failureReason;
    }

    @Override
    public void cancel(Minecraft mc) {
        BaritoneEngine.get().cancel();
    }
}
