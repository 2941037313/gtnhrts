package com.rtsforeman.tools;

import com.gtnewhorizon.gtnhlib.util.ServerThreadUtil;
import com.rtsforeman.legacy.building.construction.AreaBox;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.craftorder.CraftOrderStore;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.StorageCacheStore;
import com.rtsforeman.scan.ForemanStations;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.*;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.*;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Invoked by tools/workspace only. No automatic trigger, network endpoint or tick handler. */
public final class WorkAreaSnapshot {
    private static final String SAVE = "新的世界 (3)";
    private static final String WORLD = "sp_______3__7d13ea15";
    private static final long SEED = -8472178867850629681L;
    private static final AreaBox AREA = new AreaBox(-324,4,439,-265,15,475);
    private static final int N = AREA.columnCount() * AREA.height();
    private final Minecraft mc = Minecraft.getMinecraft();
    private final File root;
    private final String action;
    private final Map<BlockPos3, ItemStack[]> boxes = new LinkedHashMap<>();
    private final Set<BlockPos3> bindings = new LinkedHashSet<>();
    private final Set<BlockPos3> requested = new LinkedHashSet<>();
    private Object session;
    private String result;

    private WorkAreaSnapshot(String action, File root) {
        this.action = action;
        this.root = root;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static void client(Runnable job) throws Exception {
        FutureTask<Void> task = new FutureTask<>(job, null);
        Minecraft.getMinecraft().func_152344_a((Runnable)task);
        try { task.get(15, TimeUnit.SECONDS); }
        catch (TimeoutException timedOut) { task.cancel(false); throw timedOut; }
    }

    public static String run(String command, String folder) throws Exception {
        require(Boolean.getBoolean("rtsforeman.selftest"), "仅限本地自测游戏");
        require(Set.of("save","restore","undo","initial").contains(command), "未知操作");
        WorkAreaSnapshot op = new WorkAreaSnapshot(command, new File(folder).getCanonicalFile());
        client(op::prepare);
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        ServerThreadUtil.callFromMainThread(() -> {
            require(System.nanoTime() < until && ServerThreadUtil.isCallingFromMinecraftThread(), "服务端已暂停或超时");
            op.onServer();
            return null;
        }).get(60,TimeUnit.SECONDS);
        if (!"save".equals(command)) {
            // Let the integrated server deliver chunk updates before refreshing bindings.
            try {
                for (int i=0;i<20;i++) {
                    Thread.sleep(150);
                    client(op::sync);
                    if (op.requested.isEmpty()) break;
                }
                if (!op.requested.isEmpty()) op.result += "\n部分站点未能重新绑定，请核对现场：" + op.requested;
            } catch (Exception e) {
                op.result += "\n物品已写入，但客户端同步未完成，请巡查仓库：" + e;
            }
        }
        return op.result;
    }

    private void prepare() {
        require(mc.theWorld != null && mc.thePlayer != null && mc.thePlayer.dimension == 0
                && mc.getIntegratedServer() != null && SAVE.equals(mc.getIntegratedServer().getFolderName())
                && WORLD.equals(StorageCacheStore.resolveCurrentWorldKey(mc)), "请进入新的世界 (3) 的主世界");
        require(!mc.isGamePaused() && mc.thePlayer.openContainer == mc.thePlayer.inventoryContainer,
                "请关闭箱子和暂停菜单");
        require(StorageAccessConfig.get().getWorkAreas().stream().anyMatch(a ->
                a.enabled() && AREA.equals(AreaBox.of(a.region()))), "工作区边界已变化，操作中止");
        require(!TaskManager.get().terminalBusy() && !BuildOrderManager.get().isBusy(), "请先结束进行中的任务");
        for (var build : BuildOrderManager.get().getOrders())
            require(build.isTerminal(), "请先完成或取消队列中的建设订单");
        for (var order : CraftOrderStore.get().list()) {
            if (WORLD.equals(order.worldKey)) require(!"ACTIVE".equals(order.state), "仍有活动工单");
        }
        session = mc.theWorld;
        for (var e : ForemanStations.get().snapshot()) {
            if (e.dim == 0 && AREA.contains(e.x,e.y,e.z)) bindings.add(new BlockPos3(e.x,e.y,e.z));
        }
    }

    private static int x(int i) { return AREA.minX + i % AREA.width(); }
    private static int z(int i) { return AREA.minZ + (i / AREA.width()) % AREA.depth(); }
    private static int y(int i) { return AREA.minY + i / AREA.columnCount(); }
    private static int index(int x, int y, int z) {
        require(AREA.contains(x,y,z), "坐标越界");
        return (y-AREA.minY)*AREA.columnCount()+(z-AREA.minZ)*AREA.width()+x-AREA.minX;
    }
    private static boolean inside(EntityItem e) {
        return !e.isDead && AREA.contains((int)Math.floor(e.posX),(int)Math.floor(e.posY),(int)Math.floor(e.posZ));
    }

    private static NBTTagCompound capture(WorldServer w, Collection<BlockPos3> stations) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setString("world",SAVE);
        tag.setLong("seed",w.getSeed());
        tag.setString("bounds",AREA.describe());
        tag.setInteger("format",1);
        int[] cells = new int[N];
        NBTTagCompound tiles = new NBTTagCompound();
        Map<String,Integer> ids = new LinkedHashMap<>();
        for (int i=0;i<N;i++) {
            int x=x(i), y=y(i), z=z(i);
            Block b=w.getBlock(x,y,z);
            String name=(String)Block.blockRegistry.getNameForObject(b);
            require(name != null,"未注册方块");
            int id=ids.computeIfAbsent(name, k->ids.size());
            cells[i]=(id<<4) | (w.getBlockMetadata(x,y,z)&15);
            TileEntity te=w.getTileEntity(x,y,z);
            if (te != null) {
                NBTTagCompound data=new NBTTagCompound();
                te.writeToNBT(data);
                tiles.setTag(Integer.toString(i),data);
            }
        }
        NBTTagList palette=new NBTTagList();
        for (String name : ids.keySet()) palette.appendTag(new NBTTagString(name));
        tag.setTag("palette",palette);
        tag.setIntArray("blocks",cells);
        tag.setTag("tiles",tiles);
        tag.setIntArray("stations",stations.stream().mapToInt(p->index(p.x,p.y,p.z)).toArray());
        NBTTagList drops=new NBTTagList();
        for (Object raw : w.loadedEntityList) if (raw instanceof EntityItem drop && inside(drop)) {
            NBTTagCompound data=new NBTTagCompound();
            drop.writeToNBT(data);
            drops.appendTag(data);
        }
        tag.setTag("drops",drops);
        return tag;
    }

    private static void write(Path path, NBTTagCompound tag) throws IOException {
        Path tmp=Files.createTempFile(path.getParent(),"area-",".tmp");
        try {
            try (var out=Files.newOutputStream(tmp)) { CompressedStreamTools.writeCompressed(tag,out); }
            Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static NBTTagCompound read(Path path) throws IOException {
        try (var in=Files.newInputStream(path)) { return CompressedStreamTools.readCompressed(in); }
    }

    private static final class Image {
        final Block[] blocks = new Block[N];
        final int[] cells;
        final Map<Integer,NBTTagCompound> tiles=new TreeMap<>();
        final Set<BlockPos3> stations=new LinkedHashSet<>();
        final Map<UUID,NBTTagCompound> drops=new LinkedHashMap<>();
        Image(NBTTagCompound n) {
            require(n.getInteger("format")==1 && SAVE.equals(n.getString("world")) && n.getLong("seed")==SEED
                    && AREA.describe().equals(n.getString("bounds")) && n.hasKey("tiles",10)
                    && n.hasKey("stations",11) && n.hasKey("drops",9),"快照与当前工作区不符或文件不完整");
            NBTTagList names=n.getTagList("palette",8);
            Block[] palette=new Block[names.tagCount()];
            for(int j=0;j<palette.length;j++) {
                String name=names.getStringTagAt(j);
                Block b=(Block)Block.blockRegistry.getObject(name);
                require(b!=null && name.equals(Block.blockRegistry.getNameForObject(b)), "缺少方块 "+name);
                palette[j]=b;
            }
            cells=n.getIntArray("blocks");
            require(cells.length==N,"快照大小不匹配");
            for(int i=0;i<N;i++) blocks[i]=palette[cells[i]>>>4];
            NBTTagCompound all=n.getCompoundTag("tiles");
            for (Object key: all.func_150296_c()) {
                NBTTagCompound data=all.getCompoundTag((String)key);
                int i=index(data.getInteger("x"),data.getInteger("y"),data.getInteger("z"));
                require(Integer.toString(i).equals(key) && !data.getString("id").isEmpty(),"方块实体位置不匹配");
                tiles.put(i,data);
            }
            for(int i:n.getIntArray("stations")) {
                require(i>=0 && i<N,"站点越界");
                stations.add(new BlockPos3(x(i),y(i),z(i)));
            }
            NBTTagList list=n.getTagList("drops",10);
            for(int j=0;j<list.tagCount();j++) {
                var tag=list.getCompoundTagAt(j);
                drops.put(new UUID(tag.getLong("UUIDMost"),tag.getLong("UUIDLeast")),tag);
            }
        }
    }

    private static void apply(WorldServer w, Image image, boolean recoverDrops) {
        // Clear changed cells top down. Flag 2 sends client updates without requesting
        // neighbour edits. Unchanged blocks such as chests only need their NBT restored.
        for (int i=N-1;i>=0;i--) {
            int x=x(i),y=y(i),z=z(i);
            Block old=w.getBlock(x,y,z);
            if (old==image.blocks[i] && w.getBlockMetadata(x,y,z)==(image.cells[i]&15)) continue;
            if (old==Blocks.air) continue;
            if (w.getTileEntity(x,y,z)!=null) w.removeTileEntity(x,y,z);
            require(w.setBlock(x,y,z,Blocks.air,0,2),"无法清空 "+i);
        }
        for(int i=0;i<N;i++) {
            int x=x(i),y=y(i),z=z(i);
            Block target=image.blocks[i];
            if (w.getBlock(x,y,z)!=target || w.getBlockMetadata(x,y,z)!=(image.cells[i]&15))
                require(w.setBlock(x,y,z,target,image.cells[i]&15,2),"无法恢复方块 "+i);
        }
        for (var entry:image.tiles.entrySet()) {
            int i=entry.getKey();
            NBTTagCompound data=(NBTTagCompound)entry.getValue().copy();
            TileEntity te=w.getTileEntity(x(i),y(i),z(i));
            if (te==null) {
                te=TileEntity.createAndLoadEntity(data);
                require(te!=null,"缺少方块实体 "+data.getString("id"));
                w.setTileEntity(x(i),y(i),z(i),te);
            } else {
                NBTTagCompound original=new NBTTagCompound();
                te.writeToNBT(original);
                require(original.getString("id").equals(data.getString("id")), "方块实体类型不匹配 "+i);
                if (original.equals(data)) continue;
                te.readFromNBT(data);
            }
            te.markDirty();
            w.markBlockForUpdate(x(i),y(i),z(i));
        }
        Set<UUID> alive=new HashSet<>();
        for (Object raw : w.loadedEntityList) if (raw instanceof EntityItem drop && !drop.isDead) {
            if (inside(drop) && !image.drops.containsKey(drop.getUniqueID())) drop.setDead();
            else alive.add(drop.getUniqueID());
        }
        // Only undo may recreate deleted drops. A normal reset must not duplicate items
        // that were previously picked up and are now outside the area or in the player's bag.
        if (recoverDrops) for (var entry:image.drops.entrySet()) if (!alive.contains(entry.getKey())) {
            EntityItem item=new EntityItem(w);
            item.readFromNBT(entry.getValue());
            require(inside(item) && w.spawnEntityInWorld(item),"无法恢复掉落物");
        }
    }

    private static void checkStack(ItemStack s, Item item, int count) {
        require(s!=null && s.getItem()==item && s.getItemDamage()==0 && s.stackSize==count,
                "物品槽位已变化，未执行首次初始化");
    }

    private void initial(WorldServer w,EntityPlayer player,Path base,Path backup,NBTTagCompound before) throws IOException {
        require(!Files.exists(base),"基准已经存在");
        IInventory a=(IInventory)w.getTileEntity(-292,4,457);
        IInventory b=(IInventory)w.getTileEntity(-292,4,458);
        ItemStack flint=a.getStackInSlot(0), wood=b.getStackInSlot(0), table=player.inventory.getStackInSlot(9);
        checkStack(flint,Items.flint,62);
        checkStack(wood,Item.getItemFromBlock(Blocks.log),62);
        checkStack(table,Item.getItemFromBlock(Blocks.crafting_table),1);
        before.setTag("originalPlayerSlot9",table.writeToNBT(new NBTTagCompound()));
        before.setString("player",player.getUniqueID().toString());
        write(backup,before);
        ItemStack f=flint.copy(), l=wood.copy();
        f.stackSize=l.stackSize=64;
        try {
            a.setInventorySlotContents(0,f);
            b.setInventorySlotContents(0,l);
            player.inventory.setInventorySlotContents(9,null);
            player.inventory.markDirty();
            player.inventoryContainer.detectAndSendChanges();
            write(base,capture(w,bindings));
        } catch (Throwable ex) {
            a.setInventorySlotContents(0,flint);
            b.setInventorySlotContents(0,wood);
            player.inventory.setInventorySlotContents(9,table);
            player.inventory.markDirty();
            player.inventoryContainer.detectAndSendChanges();
            throw ex;
        }
    }

    private void onServer() throws Exception {
        var server=mc.getIntegratedServer();
        require(session==mc.theWorld && server!=null && SAVE.equals(server.getFolderName()),"存档已切换");
        WorldServer w=server.worldServerForDimension(0);
        require(w!=null && w.getSeed()==SEED && w.playerEntities.size()==1,"世界不匹配或多人在线");
        EntityPlayer player=(EntityPlayer)w.playerEntities.get(0);
        require(!player.isDead && player.getUniqueID().equals(mc.thePlayer.getUniqueID())
                && player.openContainer==player.inventoryContainer,"请关闭容器并留在主世界");
        for(int i=0;i<AREA.columnCount();i++)
            require(w.blockExists(x(i),AREA.minY,z(i)),"工作区尚未完整加载，请靠近中心");
        Path dir=Files.createDirectories(root.toPath());
        Path base=dir.resolve("baseline.nbt"), undo=dir.resolve("before-reset.nbt");
        Path backup=dir.resolve("before-"+action+"-"+System.currentTimeMillis()+".nbt");
        NBTTagCompound current=capture(w,bindings);
        result=SAVE+" "+AREA.describe()+" ("+N+" 格)";
        if (action.equals("save")) {
            if (Files.exists(base)) Files.copy(base,backup);
            write(base,current);
            result+="\n已保存新基准 "+base;
            return;
        }
        if (action.equals("initial")) {
            initial(w,player,base,backup,current);
            requested.addAll(bindings);
            result+="\n已补回燧石和原木各 2，收回工作台 1，保存基准 "+base;
        } else {
            boolean rollback=action.equals("undo");
            Image target=new Image(read(rollback ? undo : base));
            Image previous=new Image(current);
            for(int i=0;i<N;i++) {
                if (target.blocks[i]==Blocks.air || target.blocks[i]==previous.blocks[i]) continue;
                require(!player.boundingBox.intersectsWith(net.minecraft.util.AxisAlignedBB.getBoundingBox(
                        x(i),y(i),z(i),x(i)+1,y(i)+1,z(i)+1)), "目标方块与玩家重叠，请先移开");
            }
            write(backup,current);
            write(undo,current);
            try { apply(w,target,rollback); }
            catch (Throwable failure) {
                try { apply(w,previous,true); }
                catch (Throwable undoFailure) { failure.addSuppressed(undoFailure); }
                throw failure;
            }
            requested.addAll(target.stations);
            result+=rollback ? "\n已撤销上次整区恢复" : "\n已恢复工作区";
        }
        result+="\n操作前备份 "+backup;
        for (BlockPos3 p:requested) {
            TileEntity t=w.getTileEntity(p.x,p.y,p.z);
            if (t instanceof IInventory inv && (t instanceof net.minecraft.tileentity.TileEntityChest
                    || t.getClass().getName().startsWith("cpw.mods.ironchest."))) {
                ItemStack[] copy=new ItemStack[inv.getSizeInventory()];
                for(int j=0;j<copy.length;j++) {
                    ItemStack s=inv.getStackInSlot(j);
                    if (s!=null) copy[j]=s.copy();
                }
                boxes.put(p,copy);
            }
        }
    }

    /** Count the copied server slots through the normal inventory path, without opening a GUI. */
    private static final class SnapshotSlots extends Container {
        SnapshotSlots(ItemStack[] items) {
            InventoryBasic inventory=new InventoryBasic("snapshot",false,items.length);
            for(int i=0;i<items.length;i++) {
                inventory.setInventorySlotContents(i,items[i]);
                addSlotToContainer(new Slot(inventory,i,0,0));
            }
        }
        @Override public boolean canInteractWith(EntityPlayer player) { return false; }
    }

    private void sync() {
        require(session==mc.theWorld,"客户端已经切换存档");
        ForemanStations stations=ForemanStations.get();
        StationRegistry registry=StationRegistry.get();
        for (var it=bindings.iterator();it.hasNext();) {
            BlockPos3 p=it.next();
            if (!requested.contains(p)) {
                var removed=stations.unbindAt(0,p.x,p.y,p.z);
                if (!removed.ok && stations.isBoundStationPos(new com.rtsforeman.world.BlockPos3(p.x,p.y,p.z)))
                    throw new IllegalStateException(removed.message);
            }
            it.remove();
        }
        for (var it=requested.iterator();it.hasNext();) {
            BlockPos3 p=it.next();
            if (!stations.bindAt(0,p.x,p.y,p.z).ok) continue;
            ItemStack[] slots=boxes.get(p);
            if (slots!=null) registry.recordOpenStorageContainer(p,new SnapshotSlots(slots));
            else registry.refreshClientSyncedStorageAt(mc.theWorld,p);
            it.remove();
        }
        stations.requestVerify();
        registry.flushStorageCacheIfNeeded(true);
    }
}
