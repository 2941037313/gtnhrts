/* GTNH-RTS · 共享物品图标缓存 + 懒加载（NEI 物品浏览器 / 设备列表 / 合成树共用）
 *
 * 图标来源：autobuild_item_icon { itemKey } → { ok, dataUrl }（64×64 PNG，游戏内有缓存）。
 * - 结果缓存在单个 Map（itemKey → dataUrl），设备列表 / NEI / 合成树共享，不重复请求。
 * - 并发上限 MAX_PARALLEL，其余排队；失败的 key 记住，不反复打扰游戏。
 * - 元素由 make() 创建：先是一个占位小方块（.is-loading 轻微呼吸），
 *   进入视口（IntersectionObserver）后才请求；成功后塞入 <img>，失败显示名字首字。
 *
 * 对外：window.GtnhIcons = { cache, keyOf, make, observe, release, load, fill }
 */
(() => {
  'use strict';

  const cache = new Map();     // itemKey -> dataUrl
  const failed = new Set();    // 请求过但拿不到的 key（不再重试）
  const inflight = new Map();  // itemKey -> Promise
  const queue = [];            // 待请求 { key, resolve }
  const observers = new WeakMap(); // root 元素 -> IntersectionObserver
  let active = 0;
  const MAX_PARALLEL = 3;

  function tool(name, args) {
    const rts = window.__rts;
    if (rts && typeof rts.tool === 'function') return rts.tool(name, args);
    return fetch('/api/tools/call', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name, arguments: args || {} }),
    }).then((r) => r.json()).then((j) => {
      if (!j.ok) throw new Error(j.error || ('工具失败: ' + name));
      return j;
    });
  }

  /** registryId + meta → canonical itemKey，例如 minecraft:furnace + 0 → minecraft:furnace@0 */
  function keyOf(registryId, meta) {
    if (!registryId) return '';
    return registryId + '@' + (meta == null ? 0 : meta);
  }

  function pump() {
    while (active < MAX_PARALLEL && queue.length) {
      const job = queue.shift();
      active++;
      Promise.resolve()
        .then(() => tool('autobuild_item_icon', { itemKey: job.key }))
        .then((r) => {
          if (r && r.ok && r.dataUrl) { cache.set(job.key, r.dataUrl); job.resolve(r.dataUrl); }
          else { failed.add(job.key); job.resolve(null); }
        })
        .catch(() => { failed.add(job.key); job.resolve(null); })
        .then(() => { active--; pump(); });
    }
  }

  /** 取图标（带缓存 / 并发队列）；返回 Promise<string|null>，永远 resolve。 */
  function load(key) {
    if (!key) return Promise.resolve(null);
    if (cache.has(key)) return Promise.resolve(cache.get(key));
    if (failed.has(key)) return Promise.resolve(null);
    if (inflight.has(key)) return inflight.get(key);
    const p = new Promise((resolve) => queue.push({ key, resolve }));
    inflight.set(key, p);
    p.then(() => inflight.delete(key));
    pump();
    return p;
  }

  function apply(el, url) {
    el.classList.remove('is-loading');
    el.classList.add('has-icon');
    el.dataset.iconDone = '1';
    el.textContent = '';
    const img = document.createElement('img');
    img.alt = '';
    img.draggable = false;
    img.loading = 'lazy';
    img.decoding = 'async';
    img.src = url;
    el.appendChild(img);
  }

  function fallback(el) {
    el.classList.remove('is-loading');
    el.classList.add('is-missing');
    el.dataset.iconDone = '1';
    el.textContent = (el.dataset.fallback || '').slice(0, 1);
  }

  function fill(el) {
    if (!el || el.dataset.iconDone) return;
    const key = el.dataset.itemKey;
    if (!key) { fallback(el); return; }
    if (cache.has(key)) { apply(el, cache.get(key)); return; }
    if (failed.has(key)) { fallback(el); return; }
    el.classList.add('is-loading');
    load(key).then((url) => { if (url) apply(el, url); else fallback(el); });
  }

  /**
   * 创建一个图标占位元素（span.item-ico）。
   * @param {string} key itemKey（有 key 才会请求图标）
   * @param {string} fallbackText 加载失败时显示的文字（取首字）；也放在 title 之外不干扰
   * @param {string} [extraClass] 额外 class，例如 'tree-ico' / 'nei-ico' / 'device-ico'
   */
  function make(key, fallbackText, extraClass) {
    const el = document.createElement('span');
    el.className = 'item-ico' + (extraClass ? ' ' + extraClass : '');
    el.setAttribute('aria-hidden', 'true');
    el.dataset.fallback = fallbackText ? String(fallbackText).slice(0, 1) : '';
    if (key) el.dataset.itemKey = key;
    // 命中缓存（或已知失败）时立刻填好，省一次观察/闪烁。
    if (key) {
      if (cache.has(key)) apply(el, cache.get(key));
      else if (failed.has(key)) fallback(el);
    }
    return el;
  }

  /** 观察 root 内所有还没加载的图标：进入视口才真正发请求。 */
  function observe(root) {
    if (!root) return;
    const list = [];
    if (root.matches && root.matches('[data-item-key]')) list.push(root);
    if (root.querySelectorAll) root.querySelectorAll('[data-item-key]').forEach((e) => list.push(e));
    const todo = list.filter((el) => !el.dataset.iconDone);
    if (!todo.length) return;
    if (!('IntersectionObserver' in window)) { todo.forEach(fill); return; }
    let obs = observers.get(root);
    if (!obs) {
      obs = new IntersectionObserver((entries) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          obs.unobserve(entry.target);
          fill(entry.target);
        }
      }, { rootMargin: '160px 0px' });
      observers.set(root, obs);
    }
    for (const el of todo) obs.observe(el);
  }

  /** 列表整体重绘前调用：断开旧观察者（旧元素已丢弃）。 */
  function release(root) {
    const obs = observers.get(root);
    if (obs) { obs.disconnect(); observers.delete(root); }
  }

  window.GtnhIcons = { cache, keyOf, make, observe, release, load, fill };
})();
