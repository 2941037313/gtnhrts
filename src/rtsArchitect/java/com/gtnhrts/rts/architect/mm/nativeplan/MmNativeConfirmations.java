package com.gtnhrts.rts.architect.mm.nativeplan;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Explicit user confirmations scoped to one world revision and consumed by one operation. */
public record MmNativeConfirmations(Map<Kind,Entry> entries) {
    public enum Kind { MODIFY_SOURCE, BULK_DEMOLISH, CANCEL_EXISTING, REPLACE_OWNER }
    public record Entry(Kind kind,long tick,long worldRevision,String source) {
        public Entry { Objects.requireNonNull(kind); Objects.requireNonNull(source); if(tick<0||worldRevision<0)throw new IllegalArgumentException("negative confirmation tick/revision"); if(source.isBlank())throw new IllegalArgumentException("confirmation source required"); }
    }
    public MmNativeConfirmations {
        Objects.requireNonNull(entries); entries=Map.copyOf(entries);
        for(var e:entries.entrySet()) if(e.getKey()!=e.getValue().kind()) throw new IllegalArgumentException("confirmation key/kind mismatch");
    }
    public static MmNativeConfirmations none(){return new MmNativeConfirmations(Map.of());}
    /** Records a user/UI confirmation; P102 never synthesizes one. */
    public MmNativeConfirmations confirm(Kind kind,long tick,long worldRevision,String source){
        Entry e=new Entry(Objects.requireNonNull(kind),tick,worldRevision,source);
        java.util.EnumMap<Kind,Entry> next=new java.util.EnumMap<>(Kind.class);next.putAll(entries);next.put(kind,e);return new MmNativeConfirmations(next);
    }
    public Optional<Entry> entry(Kind kind){return Optional.ofNullable(entries.get(kind));}
    /** A confirmation for an older world revision is inert, never reused. */
    public boolean isConfirmed(Kind kind,long currentWorldRevision){Entry e=entries.get(kind);return e!=null&&e.worldRevision()==currentWorldRevision;}
    public MmNativeConfirmations consume(Kind kind,long currentWorldRevision){
        if(!isConfirmed(kind,currentWorldRevision))return this; java.util.EnumMap<Kind,Entry> next=new java.util.EnumMap<>(Kind.class);next.putAll(entries);next.remove(kind);return new MmNativeConfirmations(next);
    }
}
