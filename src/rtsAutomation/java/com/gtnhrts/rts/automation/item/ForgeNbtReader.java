package com.gtnhrts.rts.automation.item;

import com.gtnhrts.rts.autocore.item.ItemIdentityException;
import com.gtnhrts.rts.autocore.item.NbtKind;
import com.gtnhrts.rts.autocore.item.NbtNode;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByte;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagDouble;
import net.minecraft.nbt.NBTTagFloat;
import net.minecraft.nbt.NBTTagInt;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.nbt.NBTTagShort;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.nbt.NBTBase.NBTPrimitive;

/** Reads real Forge NBT into an immutable raw value tree; never mutates or retains tags. */
public final class ForgeNbtReader {

    private final Field listElements;

    public ForgeNbtReader() {
        try {
            Field field = NBTTagList.class.getDeclaredField("tagList");
            field.setAccessible(true);
            this.listElements = field;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw new IllegalStateException("Unable to access MC 1.7.10 NBTTagList elements");
        }
    }

    public NbtNode read(NBTTagCompound tag) {
        if (tag == null) {
            return new NbtNode(NbtKind.COMPOUND, Map.of());
        }
        return convert(tag);
    }

    private NbtNode convert(NBTBase tag) {
        if (tag == null) {
            throw invalid();
        }
        if (tag instanceof NBTTagCompound compound) {
            Map<String, NbtNode> values = new LinkedHashMap<>();
            for (String key : compound.func_150296_c()) {
                values.put(key, convert(compound.getTag(key)));
            }
            return new NbtNode(NbtKind.COMPOUND, values);
        }
        if (tag instanceof NBTTagList list) {
            try {
                @SuppressWarnings("unchecked")
                List<NBTBase> elements = (List<NBTBase>) listElements.get(list);
                List<NbtNode> values = new ArrayList<>(elements.size());
                for (NBTBase element : elements) {
                    values.add(convert(element));
                }
                return new NbtNode(NbtKind.LIST, values);
            } catch (IllegalAccessException | RuntimeException failure) {
                throw invalid();
            }
        }
        if (tag instanceof NBTTagByte value) {
            return new NbtNode(NbtKind.BYTE, value.func_150290_f());
        }
        if (tag instanceof NBTTagShort value) {
            return new NbtNode(NbtKind.SHORT, value.func_150289_e());
        }
        if (tag instanceof NBTTagInt value) {
            return new NbtNode(NbtKind.INT, value.func_150287_d());
        }
        if (tag instanceof NBTTagLong value) {
            return new NbtNode(NbtKind.LONG, value.func_150291_c());
        }
        if (tag instanceof NBTTagFloat value) {
            return new NbtNode(NbtKind.FLOAT, value.func_150288_h());
        }
        if (tag instanceof NBTTagDouble value) {
            return new NbtNode(NbtKind.DOUBLE, value.func_150286_g());
        }
        if (tag instanceof NBTTagByteArray value) {
            return new NbtNode(NbtKind.BYTE_ARRAY, value.func_150292_c());
        }
        if (tag instanceof NBTTagIntArray value) {
            return new NbtNode(NbtKind.INT_ARRAY, value.func_150302_c());
        }
        if (tag instanceof NBTTagString value) {
            return new NbtNode(NbtKind.STRING, value.func_150285_a_());
        }
        // MC 1.7.10 has no LONG_ARRAY tag id; END and unknown ids are never silently dropped.
        throw invalid();
    }

    private static ItemIdentityException invalid() {
        return new ItemIdentityException(ItemIdentityException.INVALID_NBT, "unsupported-nbt-tag");
    }
}
