window.GTNH_UI = window.GTNH_UI || {};

/**
 * Interactive Multi-Stage ProductionPlan Recipe Tree Canvas
 * Visualizes RtsUiApi.crafting().planCraft(target, count) stages, parallel machines, and missing materials.
 */
window.GTNH_UI.NodeGraph = (function () {
  const NODES = [
    { id: "n1", x: 30,  y: 44,  title: "环氧树脂基板",   sub: "库存 12 · 缺 4",       tier: "HV", status: "missing", machine: "HV 化学反应釜 #1", progress: 40 },
    { id: "n2", x: 30,  y: 162, title: "熔融聚乙烯 4.6B", sub: "被动产线实时供给",    tier: "MV", status: "done",    machine: "被动石化线 #1",   progress: 100 },
    { id: "n3", x: 30,  y: 280, title: "硅晶圆 (钉选)",   sub: "库存 48 · 充足",       tier: "HV", status: "done",    machine: "电动高炉 (3600K)", progress: 100 },
    { id: "n4", x: 310, y: 100, title: "SMD 晶体管 ×64",  sub: "并行 2 台加工中",     tier: "HV", status: "running", machine: "HV 装配机 #1/#2", progress: 78 },
    { id: "n5", x: 310, y: 232, title: "纳米 CPU 芯片",   sub: "超净间 100% 就绪",     tier: "HV", status: "running", machine: "HV 切割机 #1",    progress: 64 },
    { id: "n6", x: 590, y: 166, title: "纳米处理器 ×16",  sub: "目标成品 · ETA 01:42", tier: "HV", status: "running", machine: "HV 电路组装机 #1", progress: 64 }
  ];

  const EDGES = [
    ["n1", "n4"], ["n2", "n4"], ["n3", "n5"], ["n2", "n5"], ["n4", "n6"], ["n5", "n6"]
  ];

  function create(container, onSelect) {
    if (!container) return null;
    const tiers = window.GTNH_UI.GT_TIERS || [];
    const tierOf = id => tiers.find(t => t.id === id) || tiers[3] || { id, bg: "#38BDF8", fg: "#000" };

    let panX = 18, panY = 16, scale = 0.94;
    let dragging = false, sx = 0, sy = 0, bx = 0, by = 0;

    container.innerHTML = `
      <div class="ng-wrap">
        <div class="ng-toolbar">
          <span class="mp-chip accent">planCraft() 多阶段拓扑 · 6 节点</span>
          <span class="mp-chip err">缺料: 环氧树脂基板 ×4</span>
          <div style="margin-left:auto;display:flex;gap:6px;">
            <button class="mp-btn sm" data-ng="zin">+</button>
            <button class="mp-btn sm" data-ng="zout">−</button>
            <button class="mp-btn sm" data-ng="reset">居中</button>
          </div>
        </div>
        <div class="ng-viewport">
          <div class="ng-stage">
            <svg class="ng-edges" width="900" height="420"></svg>
            <div class="ng-nodes"></div>
          </div>
        </div>
      </div>
    `;

    const vp = container.querySelector(".ng-viewport");
    const stage = container.querySelector(".ng-stage");
    const svg = container.querySelector(".ng-edges");
    const nodesLayer = container.querySelector(".ng-nodes");

    function updateTransform() {
      stage.style.transform = `translate(${panX}px, ${panY}px) scale(${scale})`;
    }

    function draw() {
      const paths = EDGES.map(([aId, bId]) => {
        const a = NODES.find(n => n.id === aId);
        const b = NODES.find(n => n.id === bId);
        const x1 = a.x + 216, y1 = a.y + 42;
        const x2 = b.x, y2 = b.y + 42;
        const mx = (x1 + x2) * 0.5;
        const col = a.status === "missing" ? "#FB7185" : a.status === "done" ? "#34D399" : "var(--mp-accent)";
        return `<path d="M ${x1} ${y1} C ${mx} ${y1}, ${mx} ${y2}, ${x2} ${y2}" fill="none" stroke="${col}" stroke-width="2.2" stroke-opacity="0.72" />`;
      }).join("");
      svg.innerHTML = paths;

      nodesLayer.innerHTML = NODES.map(n => {
        const t = tierOf(n.tier);
        const stColor = n.status === "done" ? "#34D399" : n.status === "missing" ? "#FB7185" : "var(--mp-accent)";
        return `
          <div class="ng-node" data-nid="${n.id}" style="left:${n.x}px;top:${n.y}px;">
            <div style="display:flex;justify-content:space-between;align-items:center;gap:6px;">
              <span style="font-size:12.5px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">${n.title}</span>
              <span class="mp-tier" style="--tier-bg:${t.bg};--tier-fg:${t.fg};">${t.id}</span>
            </div>
            <div style="font-size:11px;color:var(--mp-muted);margin-top:3px;">${n.machine}</div>
            <div style="display:flex;justify-content:space-between;align-items:center;margin-top:6px;font-size:10.5px;">
              <span style="color:${stColor};font-weight:600;">${n.sub}</span>
              <span class="mono" style="color:var(--mp-muted);">${n.progress}%</span>
            </div>
            <div class="mp-progress" style="margin-top:5px;height:4px;"><div class="mp-progress-fill" style="width:${n.progress}%;background:${stColor};"></div></div>
          </div>
        `;
      }).join("");

      nodesLayer.querySelectorAll(".ng-node").forEach(el => {
        el.addEventListener("click", e => {
          e.stopPropagation();
          const node = NODES.find(x => x.id === el.dataset.nid);
          if (onSelect && node) onSelect(node);
        });
      });
      updateTransform();
    }

    vp.addEventListener("pointerdown", e => {
      if (e.target.closest(".ng-node")) return;
      dragging = true; sx = e.clientX; sy = e.clientY; bx = panX; by = panY;
      vp.setPointerCapture(e.pointerId);
    });
    vp.addEventListener("pointermove", e => {
      if (!dragging) return;
      panX = bx + (e.clientX - sx);
      panY = by + (e.clientY - sy);
      updateTransform();
    });
    vp.addEventListener("pointerup", () => { dragging = false; });
    vp.addEventListener("wheel", e => {
      e.preventDefault();
      scale = Math.max(0.55, Math.min(1.5, scale + (e.deltaY < 0 ? 0.08 : -0.08)));
      updateTransform();
    }, { passive: false });

    container.querySelectorAll("[data-ng]").forEach(b => b.addEventListener("click", () => {
      if (b.dataset.ng === "zin") scale = Math.min(1.5, scale + 0.12);
      else if (b.dataset.ng === "zout") scale = Math.max(0.55, scale - 0.12);
      else { panX = 18; panY = 16; scale = 0.94; }
      updateTransform();
    }));

    draw();
    return { centerView: () => { panX = 18; panY = 16; scale = 0.94; updateTransform(); } };
  }

  return { create };
})();
