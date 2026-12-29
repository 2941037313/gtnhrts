/* 本地开发热部署：轮询 server.py 的 /__hot（静态文件 mtime），变了就自动刷新页面。
 * 只在用 autobuild-web/server.py 启动时生效（server.py --no-hot 可关掉）。
 * 页面没有构建步骤：改 html / js / css 保存后刷新即可，不需要重启 server。
 */
(() => {
  'use strict';
  let since = '';
  let stopped = false;

  async function poll() {
    if (stopped) return;
    try {
      const r = await fetch('/__hot?since=' + encodeURIComponent(since), { cache: 'no-store' });
      if (r.ok) {
        const j = await r.json();
        if (!j.enabled) { stopped = true; return; }
        if (since && j.stamp !== since) { location.reload(); return; }
        since = j.stamp || '';
      }
    } catch (e) {
      /* server 不在 / 断线：下次再试 */
    }
    setTimeout(poll, 1200);
  }

  poll();
})();
