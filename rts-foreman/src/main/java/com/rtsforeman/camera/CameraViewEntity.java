package com.rtsforeman.camera;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;

/**
 * Client-only stand-in for the player as {@code Minecraft.renderViewEntity}.
 *
 * <p>It is never spawned into the world. The camera controller keeps its position and rotation
 * equal to the sticky orbit anchor, and vanilla third-person camera code turns that into the
 * actual camera pose (including its block-collision pull-in). Keeping the player as the gameplay
 * entity and moving only the view entity means the player's body is still rendered and nothing
 * about the player's real position changes.</p>
 */
final class CameraViewEntity extends EntityLivingBase {

    private static final ItemStack[] EMPTY_EQUIPMENT = new ItemStack[5];

    CameraViewEntity(World world) {
        super(world);
        setSize(0.1F, 0.1F);
        noClip = true;
        setHealth(1.0F);
    }

    @Override
    protected void entityInit() {
        super.entityInit();
    }

    @Override
    public void readEntityFromNBT(NBTTagCompound tag) {}

    @Override
    public void writeEntityToNBT(NBTTagCompound tag) {}

    @Override
    public boolean writeToNBTOptional(NBTTagCompound tag) {
        return false;
    }

    @Override
    public boolean canBeCollidedWith() {
        return false;
    }

    @Override
    public boolean canBePushed() {
        return false;
    }

    @Override
    public boolean isPushedByWater() {
        return false;
    }

    @Override
    public ItemStack getHeldItem() {
        return null;
    }

    @Override
    public ItemStack getEquipmentInSlot(int slot) {
        return null;
    }

    @Override
    public void setCurrentItemOrArmor(int slot, ItemStack stack) {}

    @Override
    public ItemStack[] getLastActiveItems() {
        return EMPTY_EQUIPMENT;
    }

    /** Present this view entity to other mods like the player's eye position. */
    @Override
    public float getEyeHeight() {
        return 1.62F;
    }
}
