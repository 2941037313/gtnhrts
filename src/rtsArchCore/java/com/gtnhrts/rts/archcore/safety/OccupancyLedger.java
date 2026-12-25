package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.Occupancy;
import com.gtnhrts.rts.api.build.OccupancyKind;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.archcore.blueprint.diff.OccupancyView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory explicit occupancy ledger (no world inference/persistence). Mutating methods are
 * synchronized; snapshots are immutable. PROJECTION never blocks; PLAYER_CLAIM/PASSIVE_LINE are
 * protection declarations, not permission to build.
 */
public final class OccupancyLedger implements OccupancyView, ProtectionSourceProvider {
    public record Snapshot(long revision, List<OccupancyEntry> entries, boolean stale) implements OccupancyView {
        public Snapshot { entries=List.copyOf(entries); }
        @Override public List<Occupancy> at(GridPos pos) {
            List<Occupancy> out=new ArrayList<>(); for(OccupancyEntry e:entries) if(e.occupancy().pos().equals(pos)&&mutex(e.occupancy().kind())) out.add(e.occupancy()); return List.copyOf(out);
        }
    }
    private final Map<GridPos,List<OccupancyEntry>> entries = new LinkedHashMap<>();
    private long currentRevision = 0L;
    public synchronized long revision() { return currentRevision; }
    private static boolean mutex(OccupancyKind k) { return k == OccupancyKind.BUILD_JOB || k == OccupancyKind.DEMOLITION; }
    public synchronized List<OccupancyConflict> conflicts(GridPos pos, String ownerId, OccupancyKind kind, long revision) {
        Objects.requireNonNull(pos); Objects.requireNonNull(ownerId); Objects.requireNonNull(kind);
        if (!mutex(kind)) return List.of();
        List<OccupancyConflict> out=new ArrayList<>();
        for(OccupancyEntry e:entries.getOrDefault(pos,List.of())) {
            Occupancy o=e.occupancy();
            if (o.revision()!=revision) out.add(new OccupancyConflict(pos,kind,ownerId,List.of(o),SafetyCodes.BUILD_BLOCKED,true,"stale occupancy revision"));
            else if (mutex(o.kind()) && !o.ownerId().equals(ownerId)) out.add(new OccupancyConflict(pos,kind,ownerId,List.of(o),SafetyCodes.BUILD_BLOCKED,false,"occupied by different owner"));
        }
        return List.copyOf(out);
    }
    public synchronized List<OccupancyConflict> declare(Occupancy occupancy) {
        Objects.requireNonNull(occupancy);
        if (occupancy.revision() < currentRevision) return List.of(new OccupancyConflict(occupancy.pos(),occupancy.kind(),occupancy.ownerId(),List.of(),SafetyCodes.BUILD_BLOCKED,true,"stale declaration revision"));
        List<OccupancyEntry> rows=entries.getOrDefault(occupancy.pos(),List.of());
        for(OccupancyEntry e:rows) if(e.occupancy().ownerId().equals(occupancy.ownerId()) && e.occupancy().kind()==occupancy.kind()) return List.of();
        List<OccupancyConflict> conflict=conflicts(occupancy.pos(),occupancy.ownerId(),occupancy.kind(),occupancy.revision());
        if (!conflict.isEmpty()) return conflict;
        currentRevision=Math.max(currentRevision,occupancy.revision());
        entries.computeIfAbsent(occupancy.pos(),k->new ArrayList<>()).add(new OccupancyEntry(occupancy,currentRevision));
        return List.of();
    }
    public synchronized int release(String ownerId, List<GridPos> positions, long revision) {
        Objects.requireNonNull(ownerId); Objects.requireNonNull(positions);
        int removed=0;
        for(GridPos p:positions) {
            List<OccupancyEntry> rows=entries.get(p); if(rows==null) continue;
            int before=rows.size(); rows.removeIf(e->e.occupancy().ownerId().equals(ownerId) && e.occupancy().revision()<=revision);
            removed+=before-rows.size(); if(rows.isEmpty()) entries.remove(p);
        }
        return removed;
    }
    public synchronized Snapshot snapshot(long revision) {
        List<OccupancyEntry> copy=new ArrayList<>(); boolean stale=false;
        for(List<OccupancyEntry> rows:entries.values()) for(OccupancyEntry e:rows) { copy.add(e); if(e.occupancy().revision()!=revision) stale=true; }
        return new Snapshot(revision,copy,stale);
    }
    public synchronized List<Occupancy> activeAt(GridPos pos) {
        List<Occupancy> out=new ArrayList<>(); for(OccupancyEntry e:entries.getOrDefault(pos,List.of())) out.add(e.occupancy()); return List.copyOf(out);
    }
    public synchronized List<Occupancy> recover(List<Occupancy> recovered) {
        Objects.requireNonNull(recovered);
        Map<GridPos,List<OccupancyEntry>> backup=new LinkedHashMap<>();
        for(Map.Entry<GridPos,List<OccupancyEntry>> e:entries.entrySet()) backup.put(e.getKey(),new ArrayList<>(e.getValue()));
        long backupRevision=currentRevision;
        entries.clear(); currentRevision=0L;
        List<Occupancy> sorted=new ArrayList<>(recovered); sorted.sort(Comparator.comparingLong(Occupancy::revision));
        List<OccupancyConflict> conflicts=new ArrayList<>();
        for(Occupancy o:sorted) conflicts.addAll(declare(o));
        if(!conflicts.isEmpty()) { entries.clear(); entries.putAll(backup); currentRevision=backupRevision; throw new IllegalArgumentException("recovery occupancy conflict: " + conflicts.size()); }
        return List.copyOf(sorted);
    }
    /** P081 OccupancyView sees only mutex occupancy kinds; projections and protective declarations are not occupancy blocks. */
    @Override public synchronized List<Occupancy> at(GridPos worldPos) {
        List<Occupancy> out=new ArrayList<>(); for(Occupancy o:activeAt(worldPos)) if(mutex(o.kind())) out.add(o); return List.copyOf(out);
    }
    @Override public ProtectionVerdict check(GridPos pos, SafetyAction action, long revision) {
        List<Occupancy> rows=activeAt(pos);
        boolean unknown=false;
        for(Occupancy o:rows) {
            if(o.revision()!=revision) { unknown=true; continue; }
            if(o.kind()==OccupancyKind.PLAYER_CLAIM) return new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.CLAIM,"player claim occupancy");
            if(o.kind()==OccupancyKind.PASSIVE_LINE) return new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE_LINE,"passive line occupancy");
        }
        if(unknown) return new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.PASSIVE_LINE,"occupancy claim facts stale");
        return new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE_LINE,"no protective occupancy");
    }
}
