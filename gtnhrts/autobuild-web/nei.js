/* GTNH-RTS · NEI 物品浏览器（合成树 tab 的 #neiGrid）
 *
 * 数据：autobuild_items { query, offset, limit }（NEI 的全量 ItemList，约 5.7 万条）
 * 图标：交给 icons.js（共享 Map 缓存 + IntersectionObserver 懒加载 + 并发队列）。
 * 点选物品：把它的 itemKey（形如 minecraft:stick@0）填进 #treeAddQuery，
 *            tree.js 的「加入队列」看到 @meta 结尾的键会直接走 itemKey 分支。
 */
(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const PAGE_SIZE = 24;

  const S = {
    query: '',
    offset: 0,
    matched: 0,
    total: 0,
    items: [],
    loaded: false,
    loading: false,
    selected: null,
    seq: 0,
    timer: null,
    err: '',
  };

  function tool(name, args) {
    const rts = window.__rts;
    if (!rts || typeof rts.tool !== 'function') return Promise.reject(new Error('页面桥未就绪'));
    return rts.tool(name, args);
  }

  function toast(msg, isErr) {
    const rts = window.__rts;
    if (rts && typeof rts.toast === 'function') rts.toast(msg, isErr);
  }

  function pageCount() {
    return Math.max(1, Math.ceil(S.matched / PAGE_SIZE));
  }

  function selectedText() {
    if (!S.selected) return '';
    return '已选：' + (S.selected.name || S.selected.key) + ' · ' + S.selected.key + ' → 左侧树已换成它';
  }

  function updateChrome() {
    const meta = $('neiMeta');
    if (meta) {
      meta.textContent = S.loaded
        ? ('NEI 物品列表 · 匹配 ' + S.matched + ' / 全部 ' + S.total)
        : 'NEI 物品列表';
    }
    const status = $('neiStatus');
    if (status) {
      status.classList.toggle('err-text', !!S.err);
      if (S.loading) status.textContent = '正在搜索 NEI 物品列表…';
      else if (S.err) status.textContent = '加载失败：' + S.err;
      else if (S.loaded) status.textContent = '匹配 ' + S.matched + ' / ' + S.total;
      else status.textContent = '还没加载。';
    }
    const info = $('neiPageInfo');
    if (info) {
      if (!S.loaded) info.textContent = '';
      else if (!S.matched) info.textContent = '0 条';
      else {
        info.textContent = '第 ' + (Math.floor(S.offset / PAGE_SIZE) + 1) + ' / ' + pageCount() + ' 页';
      }
    }
    const prev = $('btnNeiPrev');
    const next = $('btnNeiNext');
    if (prev) prev.disabled = S.loading || S.offset <= 0;
    if (next) next.disabled = S.loading || S.offset + PAGE_SIZE >= S.matched;
    const sel = $('neiSelected');
    if (sel) {
      sel.textContent = selectedText();
      sel.hidden = !S.selected;
    }
  }

  function render() {
    const grid = $('neiGrid');
    if (!grid) return;
    const I = window.GtnhIcons;
    if (I) I.release(grid);
    grid.textContent = '';
    if (!S.items.length) {
      const empty = document.createElement('div');
      empty.className = 'empty-state';
      empty.textContent = S.err
        ? ('加载失败：' + S.err)
        : (S.query ? ('没有匹配「' + S.query + '」的物品，换个关键词试试。') : '没有物品');
      grid.appendChild(empty);
      updateChrome();
      return;
    }
    for (const it of S.items) {
      const cell = document.createElement('button');
      cell.type = 'button';
      cell.className = 'nei-cell' + (S.selected && S.selected.key === it.key ? ' is-selected' : '');
      cell.dataset.neiKey = it.key;
      cell.title = (it.name || it.key) + ' · ' + it.key;
      cell.setAttribute('aria-label', (it.name || it.key) + '（' + it.key + '）');
      if (I) cell.appendChild(I.make(it.key, it.name || it.key, 'nei-ico'));
      const txt = document.createElement('span');
      txt.className = 'nei-text';
      const nm = document.createElement('span');
      nm.className = 'nei-name';
      nm.textContent = it.name || it.key;
      txt.appendChild(nm);
      const keyEl = document.createElement('span');
      keyEl.className = 'nei-key';
      keyEl.textContent = it.key;
      txt.appendChild(keyEl);
      cell.appendChild(txt);
      cell.addEventListener('click', () => selectItem(it));
      grid.appendChild(cell);
    }
    if (I) I.observe(grid);
    updateChrome();
  }

  function selectItem(it) {
    S.selected = it;
    const q = $('treeAddQuery');
    if (q) {
      q.value = it.key;
      // 让可能存在的 input 监听者知道值变了（不依赖：tree.js 在点击「加入队列」时直接读 value）。
      try { q.dispatchEvent(new Event('input', { bubbles: true })); } catch (_) { /* ignore */ }
    }
    const grid = $('neiGrid');
    if (grid) grid.querySelectorAll('.nei-cell').forEach((c) => c.classList.toggle('is-selected', c.dataset.neiKey === it.key));
    updateChrome();
    // 右边点物品 → 左边树换成它（tree.js 的 onItemPicked；需要 tree 的当前数量输入）
    if (window.GtnhTree && typeof window.GtnhTree.onItemPicked === 'function') {
      window.GtnhTree.onItemPicked(it);
    } else {
      toast('已选中：' + (it.name || it.key));
    }
  }

  /** 用户手动改 #treeAddQuery（换了物品）时，取消 NEI 选中态。 */
  function syncFromQuery() {
    if (!S.selected) return;
    const q = $('treeAddQuery');
    if (!q || q.value.trim() !== S.selected.key) {
      S.selected = null;
      const grid = $('neiGrid');
      if (grid) grid.querySelectorAll('.nei-cell.is-selected').forEach((c) => c.classList.remove('is-selected'));
      updateChrome();
    }
  }

  async function fetchPage(reset) {
    if (reset) S.offset = 0;
    const seq = ++S.seq;
    S.loading = true;
    S.err = '';
    updateChrome();
    let r;
    try {
      r = await tool('autobuild_items', {
        query: S.query || undefined,
        offset: S.offset,
        limit: PAGE_SIZE,
      });
    } catch (e) {
      if (seq !== S.seq) return;
      S.loading = false;
      S.err = String(e.message || e);
      S.items = [];
      S.matched = 0;
      render();
      return;
    }
    if (seq !== S.seq) return;
    S.loading = false;
    S.loaded = true;
    S.items = r.items || [];
    S.matched = Number.isFinite(r.matched) ? r.matched : S.items.length;
    if (Number.isFinite(r.total)) S.total = r.total;
    if (Number.isFinite(r.offset)) S.offset = r.offset;
    render();
  }

  function runSearch() {
    clearTimeout(S.timer);
    S.query = (($('neiQuery') || {}).value || '').trim();
    fetchPage(true);
  }

  function onQueryInput() {
    clearTimeout(S.timer);
    S.timer = setTimeout(runSearch, 350);
  }

  function go(delta) {
    if (S.loading) return;
    const next = S.offset + delta * PAGE_SIZE;
    if (next < 0) return;
    if (delta > 0 && next >= S.matched) return;
    S.offset = next;
    fetchPage(false);
  }

  function clearSearch() {
    const q = $('neiQuery');
    if (q) { q.value = ''; q.focus(); }
    clearTimeout(S.timer);
    S.query = '';
    fetchPage(true);
  }

  let bound = false;
  function bind() {
    if (bound) return;
    bound = true;
    const input = $('neiQuery');
    if (input) {
      input.addEventListener('input', onQueryInput);
      input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') { e.preventDefault(); runSearch(); }
      });
    }
    const on = (id, fn) => { const e = $(id); if (e) e.addEventListener('click', fn); };
    on('btnNeiSearch', runSearch);
    on('btnNeiClear', clearSearch);
    on('btnNeiPrev', () => go(-1));
    on('btnNeiNext', () => go(1));
    const addQ = $('treeAddQuery');
    if (addQ) addQ.addEventListener('input', syncFromQuery);
  }

  /** 第一次显示合成树 tab 时加载第一页（之后保留搜索/页码状态）。 */
  function onShow() {
    bind();
    if (!S.loaded && !S.loading) fetchPage(true);
    else updateChrome();
  }

  window.GtnhNei = { onShow: onShow, refresh: () => fetchPage(false) };

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', bind);
  else bind();
})();
