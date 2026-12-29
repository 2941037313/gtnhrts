<template>
  <div class="view view-treeview" id="tabTree">
    <dialog id="mesTreeDialog" class="mes-tree-dialog"></dialog>
    <div class="mes-page tree-page">
      <div class="mes-head tree-head">
        <div>
          <h1>合成树</h1>
          <p class="lede">按库存和可采资源推导生产路线，打开材料清单查看替代原料、实际缺口和设备需求。</p>
        </div>
        <div id="treeTargetChips" class="tree-target-chips"></div>
      </div>

      <div class="tree-layout">
        <div class="tree-main-col">
          <a-card class="mes-card tree-card" :bordered="false">
            <div class="tree-toolbar">
              <div class="tree-actions">
                <a-button id="btnTreeReplan" class="tree-action-btn">自动规划</a-button>
                <select id="mesToolLevel" aria-label="本单工具等级" title="限定工具等级，单项可在工具节点中调整">
                  <option value="">工具 · 自动</option>
                  <option v-for="grade in 8" :key="grade" :value="grade">工具 · {{ grade }} 级</option>
                  <option value="custom">其他等级…</option>
                </select>
                <a-button id="btnTreeSimulate" class="tree-action-btn">仿真求解</a-button>
                <button id="btnTreeStop" class="tree-ghost-btn" type="button" hidden>停止求解</button>
                <select id="mesMode" aria-label="数量模式">
                  <option value="PRODUCE">新增生产</option>
                  <option value="TOP_UP">库存补足</option>
                </select>
                <label class="mes-permission"><input type="checkbox" id="mesAllowMachines" checked /> 允许补机器</label>
                <label class="mes-permission"><input type="checkbox" id="mesToolMake" checked /> 允许制造工具</label>
                <a-button id="btnTreeStart" type="primary" class="tree-action-btn tree-action-go">确认下单</a-button>
              </div>
              <div class="segmented tree-view-switch" role="group" aria-label="配方树显示方式">
                <button id="btnTreeViewGraph" class="seg-btn on" type="button">树形</button>
                <button id="btnTreeViewList" class="seg-btn" type="button">列表</button>
              </div>
            </div>

            <div class="tree-toolbar tree-toolbar-sub">
              <div class="tree-sub-actions">
                <button id="btnTreeExpand" class="tree-ghost-btn" type="button">收起次级</button>
                <button id="btnTreeMore" class="tree-ghost-btn" type="button" hidden>展开更多节点</button>
                <button id="btnTreeMissing" class="tree-ghost-btn" type="button">只看缺口</button>
                <button id="btnToolPolicy" class="tree-ghost-btn" type="button">工具策略</button>
                <button id="btnWeights" class="tree-ghost-btn" type="button">成本权重</button>
                <button id="btnMaterials" class="tree-ghost-btn" type="button" disabled>材料清单</button>
                <button id="btnExportTree" class="tree-ghost-btn" type="button" title="下载完整合成树，包含折叠和筛选隐藏的分支">导出 SVG</button>
                <button id="btnTreePattern" class="tree-ghost-btn" type="button">生成样板</button>
              </div>
              <div id="treeZoom" class="tree-zoom">
                <button id="btnTreeZoomOut" class="tree-zoom-btn" type="button" title="缩小">−</button>
                <span id="treeZoomLabel" class="tree-zoom-label">100%</span>
                <button id="btnTreeZoomIn" class="tree-zoom-btn" type="button" title="放大">+</button>
                <button id="btnTreeZoomFit" class="tree-zoom-btn tree-zoom-fit" type="button" title="适应宽度">适应</button>
              </div>
            </div>

            <div id="treeDraftLegend" class="tree-legend" hidden>
              <span class="tree-legend-item live-only"><i class="tree-legend-dot tone-muted"></i>未求解</span>
              <span class="tree-legend-item live-only"><i class="tree-legend-dot tone-searching"></i>求解中</span>
              <span class="tree-legend-item live-only"><i class="tree-legend-dot tone-warn"></i>部分完成</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-ok"></i>来源已通</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-gather"></i>材料不齐</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-err"></i>无可用来源</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-muted"></i>循环已排除</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-warn"></i>待核实</span>
              <span class="muted">点击节点查看候选来源 · 不可达节点仅供诊断</span>
            </div>
            <div id="treePlanLegend" class="tree-legend" aria-hidden="true">
              <span class="tree-legend-item"><i class="tree-legend-dot tone-err"></i>生产阻塞</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-warn"></i>待采集 / 缺前置</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-ok"></i>库存</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-accent"></i>可合成</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-ghost"></i>待建机器</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-place"></i>放置</span>
              <span class="tree-legend-item"><i class="tree-legend-dot tone-muted"></i>其它</span>
            </div>

            <div class="tree-canvas">
              <div id="treeView" class="tree-graph">
                <TreeFlowChart ref="treeFlow" />
              </div>
              <div id="treeListView" class="tree-list-view" style="display:none"></div>
              <div id="treeEmpty" class="tree-empty" hidden>
                <div class="tree-empty-ico">❖</div>
                <div id="treeEmptyTitle" class="tree-empty-title">选一个物品开始</div>
                <div id="treeEmptySub" class="tree-empty-sub">在右侧搜索并点一个物品，左侧就会显示它的配方树</div>
              </div>
            </div>

            <div class="tree-status-bar">
              <div id="treeStatus" class="tree-chip-line"></div>
              <div id="treePlanInfo" class="tree-chip-line tree-plan-chips"></div>
              <div id="treeSimInfo" class="tree-sim-info"></div>
            </div>
          </a-card>
        </div>

        <aside class="tree-side-col">
          <a-card class="mes-card tree-search-card" :bordered="false">
            <template #title>物品搜索</template>
            <template #extra><span class="card-meta" id="neiMeta">NEI 物品列表</span></template>

            <div class="tree-search-box">
              <span class="tree-search-ico" aria-hidden="true">⌕</span>
              <input id="neiQuery" type="search" autocomplete="off" placeholder="搜索物品… 例如 stick / 木棍" />
              <button id="btnNeiClear" class="tree-search-clear" type="button" title="清空搜索">×</button>
            </div>

            <div class="tree-dock-meta">
              <label class="tree-count" for="treePickCount">数量
                <input id="treePickCount" type="number" min="1" value="1" />
              </label>
              <span id="neiStatus" class="sub tree-dock-count">…</span>
            </div>

            <div id="neiSelected" class="nei-selected" hidden></div>
            <div id="neiGrid" class="nei-grid" aria-live="polite"></div>

            <div class="nei-pager">
              <button id="btnNeiPrev" class="tree-zoom-btn" type="button" disabled>‹</button>
              <span id="neiPageInfo" class="nei-page-info"></span>
              <button id="btnNeiNext" class="tree-zoom-btn" type="button" disabled>›</button>
            </div>
          </a-card>
        </aside>
      </div>
    </div>

    <div id="treeModal" class="modal-wrap" style="display:none">
      <div class="modal">
        <div class="modal-head">
          <div>
            <div id="modalTitle" class="modal-title">配方</div>
            <div id="modalSub" class="sub"></div>
          </div>
          <button id="btnModalClose" class="ghost sm">关闭</button>
        </div>
        <div id="modalBody" class="modal-body"></div>
      </div>
    </div>

    <div id="patternModal" class="modal-wrap" style="display:none">
      <div class="modal">
        <div class="modal-head">
          <div>
            <div class="modal-title">生成样板 / 收藏</div>
            <div id="patternModalSub" class="sub"></div>
          </div>
          <button id="btnPatternClose" class="ghost sm">关闭</button>
        </div>
        <div id="patternModalBody" class="modal-body"></div>
        <div class="modal-foot">
          <div class="row wrap">
            <button id="btnPatSubFav" class="ghost sm">子配方全收藏</button>
            <button id="btnPatSubPat" class="ghost sm">子配方全样板</button>
            <button id="btnPatToggleAuto" class="ghost sm">显示自动规划行</button>
          </div>
          <button id="btnPatternSave" class="primary">确认保存</button>
        </div>
      </div>
    </div>

    <div id="machineModal" class="modal-wrap" style="display:none">
      <div class="modal machine-modal">
        <div class="modal-head">
          <div>
            <div id="machineModalTitle" class="modal-title">机器状态</div>
            <div id="machineModalSub" class="sub"></div>
          </div>
          <button id="btnMachineClose" class="ghost sm" type="button">关闭</button>
        </div>
        <div id="machineModalBody" class="modal-body"></div>
      </div>
    </div>
  </div>
</template>

<script>
import TreeFlowChart from "../components/TreeFlowChart.vue";

export default {
  name: "TreeView",
  components: { TreeFlowChart },
  mounted() {
    window.__treeFlow = this.$refs.treeFlow;
  },
  beforeUnmount() {
    if (window.__treeFlow === this.$refs.treeFlow) window.__treeFlow = null;
  },
};
</script>

<style>
.mes-tree-dialog:has(.mes-pom-tabs) { width:min(780px,94vw); }
.mes-pom-tabs { display:flex; flex-wrap:wrap; gap:6px; }
.mes-pom-panel,.mes-pom-row { display:grid; min-width:0; gap:10px; }
.mes-pom-panel { grid-template-columns:minmax(0,1fr); }
.mes-pom-panel input { flex:1; min-width:130px; padding:7px 10px; background:var(--surface); color:var(--ink); border:1px solid var(--border); border-radius:7px; }
.mes-pom-row { padding:12px; gap:5px; border:1px solid var(--border); border-radius:8px; }
.mes-pom-row summary { cursor:pointer; font-size:13px; }
.mes-pom-table { overflow-x:auto; }
</style>
