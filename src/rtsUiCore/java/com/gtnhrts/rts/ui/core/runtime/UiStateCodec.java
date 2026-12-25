package com.gtnhrts.rts.ui.core.runtime;

import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataCodecException;
import com.gtnhrts.rts.api.data.DecodeContext;
import com.gtnhrts.rts.api.data.EncodeContext;
import com.gtnhrts.rts.api.data.Json;
import com.gtnhrts.rts.api.ui.PageId;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Strict version-1, whitelist-only codec for one ui-state slice; unknown/newer shapes fail closed. */
public final class UiStateCodec implements Codec<UiStateSnapshot> {
    public static final int DATA_VERSION = 1;
    private static final Set<String> TOP = Set.of("name", "current", "back", "hasPage", "pageState", "scrolls", "drafts");
    private static final Set<String> PAGE = Set.of("activeTab", "filters", "collapsed", "focusedTargetId");
    private static final Set<String> SCROLL = Set.of("regionId", "offset", "maxOffset", "viewport", "content");
    private static final Set<String> DRAFT = Set.of("page", "fieldId", "content", "state", "requestId", "failureCode", "failureMessageKey", "updatedAtTick");

    @Override public int dataVersion() { return DATA_VERSION; }
    @Override public Json encode(EncodeContext ctx, UiStateSnapshot v) {
        Map<String, Json> o = new LinkedHashMap<>();
        o.put("name", new Json.Str(v.name()));
        o.put("current", new Json.Str(v.currentPage() == null ? "" : v.currentPage().value()));
        List<Json> back = new ArrayList<>(); for (PageId p : v.backStack()) back.add(new Json.Str(p.value()));
        o.put("back", new Json.Arr(back));
        o.put("hasPage", new Json.Bool(v.pageState() != null));
        if (v.pageState() == null) o.put("pageState", new Json.Nil()); else {
            PageState p = v.pageState(); Map<String, Json> m = new LinkedHashMap<>();
            m.put("activeTab", new Json.Str(p.activeTab()));
            Map<String, Json> f = new LinkedHashMap<>(); for (var e : p.filters().entrySet()) f.put(e.getKey(), new Json.Str(e.getValue())); m.put("filters", new Json.Obj(f));
            List<Json> c = new ArrayList<>(); for (String s : p.collapsed()) c.add(new Json.Str(s)); m.put("collapsed", new Json.Arr(c));
            m.put("focusedTargetId", new Json.Str(p.focusedTargetId())); o.put("pageState", new Json.Obj(m));
        }
        List<Json> ss = new ArrayList<>();
        for (ScrollState s : v.scrolls()) { Map<String, Json> m = new LinkedHashMap<>(); m.put("regionId", new Json.Str(s.regionId())); m.put("offset", num(s.offset())); m.put("maxOffset", num(s.maxOffset())); m.put("viewport", num(s.viewport())); m.put("content", num(s.content())); ss.add(new Json.Obj(m)); }
        o.put("scrolls", new Json.Arr(ss));
        List<Json> ds = new ArrayList<>();
        for (DraftStore.DraftRecord d : v.drafts()) { Map<String, Json> m = new LinkedHashMap<>(); m.put("page", new Json.Str(d.page().value())); m.put("fieldId", new Json.Str(d.fieldId())); m.put("content", new Json.Str(d.content())); m.put("state", new Json.Str(d.state().name())); m.put("requestId", new Json.Str(d.requestId() == null ? "" : d.requestId())); m.put("failureCode", new Json.Str(d.failureCode() == null ? "" : d.failureCode())); m.put("failureMessageKey", new Json.Str(d.failureMessageKey() == null ? "" : d.failureMessageKey())); m.put("updatedAtTick", num(d.updatedAtTick())); ds.add(new Json.Obj(m)); }
        o.put("drafts", new Json.Arr(ds));
        return new Json.Obj(o);
    }
    @Override public UiStateSnapshot decode(DecodeContext ctx, Json json) {
        try {
            Json.Obj top = obj(json, "root"); exact(top.fields().keySet(), TOP, "root");
            String name = str(top, "name", "name"); if (!"navigation".equals(name) && !name.matches("[a-z0-9][a-z0-9._-]{0,63}")) bad("name", "invalid page name");
            String cur = str(top, "current", "current"); PageId current = cur.isEmpty() ? null : new PageId(cur);
            List<PageId> back = new ArrayList<>(); for (Json e : arr(top, "back", "back")) back.add(new PageId(asStr(e, "back[]")));
            boolean hasPage = bool(top, "hasPage", "hasPage");
            PageState pageState = null;
            if (hasPage) { Json.Obj po = obj(top.fields().get("pageState"), "pageState"); exact(po.fields().keySet(), PAGE, "pageState");
                String tab = str(po, "activeTab", "pageState.activeTab"); Map<String, String> filters = new LinkedHashMap<>();
                Json.Obj fo = obj(po.fields().get("filters"), "pageState.filters"); for (var e : fo.fields().entrySet()) filters.put(e.getKey(), asStr(e.getValue(), "pageState.filters." + e.getKey()));
                Set<String> collapsed = new LinkedHashSet<>(); for (Json e : arr(po, "collapsed", "pageState.collapsed")) collapsed.add(asStr(e, "pageState.collapsed[]"));
                pageState = new PageState(new PageId(name), tab, filters, collapsed, str(po, "focusedTargetId", "pageState.focusedTargetId"));
            } else if (!(top.fields().get("pageState") instanceof Json.Nil)) bad("pageState", "expected null");
            List<ScrollState> scrolls = new ArrayList<>();
            for (Json e : arr(top, "scrolls", "scrolls")) { Json.Obj so = obj(e, "scrolls[]"); exact(so.fields().keySet(), SCROLL, "scrolls[]");
                scrolls.add(new ScrollState(new PageId(name), str(so, "regionId", "scrolls[].regionId"), integer(so, "offset", "scrolls[].offset"), integer(so, "maxOffset", "scrolls[].maxOffset"), integer(so, "viewport", "scrolls[].viewport"), integer(so, "content", "scrolls[].content"))); }
            List<DraftStore.DraftRecord> drafts = new ArrayList<>();
            for (Json e : arr(top, "drafts", "drafts")) { Json.Obj d = obj(e, "drafts[]"); exact(d.fields().keySet(), DRAFT, "drafts[]");
                String rid = str(d, "requestId", "drafts[].requestId"), fc = str(d, "failureCode", "drafts[].failureCode"), fm = str(d, "failureMessageKey", "drafts[].failureMessageKey");
                drafts.add(new DraftStore.DraftRecord(new PageId(str(d, "page", "drafts[].page")), str(d, "fieldId", "drafts[].fieldId"), str(d, "content", "drafts[].content"), DraftState.valueOf(str(d, "state", "drafts[].state")), rid.isEmpty() ? null : rid, fc.isEmpty() ? null : fc, fm.isEmpty() ? null : fm, integer(d, "updatedAtTick", "drafts[].updatedAtTick"))); }
            return new UiStateSnapshot(name, current, back, pageState, scrolls, drafts);
        } catch (DataCodecException e) { throw e; }
        catch (RuntimeException e) { throw new DataCodecException("payload", "invalid ui-state: " + e.getClass().getSimpleName()); }
    }
    public static UiStateSnapshot defaultFor(String name) { return "navigation".equals(name) ? UiStateSnapshot.navigation(null, List.of()) : UiStateSnapshot.page(PageState.defaults(new PageId(name)), List.of(), List.of()); }
    private static Json.Num num(long v) { return new Json.Num(BigDecimal.valueOf(v)); }
    private static void bad(String path, String msg) { throw new DataCodecException(path, msg); }
    private static Json.Obj obj(Json v, String path) { if (v instanceof Json.Obj o) return o; bad(path, "expected object"); return null; }
    private static List<Json> arr(Json.Obj o, String key, String path) { Json v = o.fields().get(key); if (v instanceof Json.Arr a) return a.items(); bad(path, "expected array"); return null; }
    private static String asStr(Json v, String path) { if (v instanceof Json.Str s) return s.value(); bad(path, "expected string"); return null; }
    private static String str(Json.Obj o, String key, String path) { return asStr(o.fields().get(key), path); }
    private static boolean bool(Json.Obj o, String key, String path) { Json v = o.fields().get(key); if (v instanceof Json.Bool b) return b.value(); bad(path, "expected boolean"); return false; }
    private static int integer(Json.Obj o, String key, String path) { Json v = o.fields().get(key); if (v instanceof Json.Num n) { try { return n.value().intValueExact(); } catch (ArithmeticException e) { bad(path, "expected int"); } } bad(path, "expected number"); return 0; }
    private static void exact(Set<String> got, Set<String> want, String path) { if (!got.equals(want)) bad(path, "field whitelist mismatch"); }
}
