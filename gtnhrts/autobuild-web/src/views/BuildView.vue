<template>
  <div class="view view-buildview">
    <div class="mes-page build-page">
      <div class="mes-head build-head">
        <div>
          <h1>自动建造</h1>
          <p class="lede">选择工作区后下达设备 / 场地订单，游戏内执行器按队列依次完成。</p>
        </div>
        <div class="build-head-right">
          <a-tag color="success">数据每 2 秒自动刷新</a-tag>
          <!-- 设置收进右上角「⚙ 设置」：默认收起，不再占顶部 -->
          <details class="build-settings" id="buildSettings">
            <summary>⚙ 设置</summary>
            <div class="build-settings-pop">
              <div class="bs-section">
                <div class="bs-title">运行状态</div>
                <div id="telemetry" class="kv build-telemetry">—</div>
              </div>
              <div class="bs-section">
                <div class="workflow-gate-row build-gate">
                  <div class="workflow-gate-head">
                    <span class="field-label">工单执行（全部工单）</span>
                    <div id="workflowModeSwitch" class="wf-seg" role="radiogroup" aria-label="工单执行开关（所有工单）">
                      <button type="button" data-workflow-mode="auto" aria-checked="false">自动</button>
                      <button type="button" data-workflow-mode="on" aria-checked="false">开</button>
                      <button type="button" data-workflow-mode="off" aria-checked="false">关</button>
                    </div>
                  </div>
                  <div id="workflowGateHint" class="hint workflow-gate-hint">加载中…</div>
                </div>
              </div>
              <div class="bs-section bs-last">
                <div class="bs-title">其他</div>
                <div class="creative-panel">
                  <div id="creativeRow" class="creative-row"></div>
                </div>
                <div class="placement-mode-row">
                  <label for="placementMode" class="field-label">放置路径规划</label>
                  <select id="placementMode">
                    <option value="reach">可达最近（真实步行代价）</option>
                    <option value="plan">旧行为：欧氏距离 / 规划顺序</option>
                  </select>
                  <span class="hint">立即生效并持久化</span>
                </div>
              </div>
            </div>
          </details>
        </div>
      </div>

      <!-- 当前工作区：一条工具条 -->
      <div class="build-areabar">
        <span class="field-label build-areabar-label">当前工作区</span>
        <select id="areaSelect" class="build-area-select" aria-label="当前工作区"></select>
        <span id="areaBadge" class="pill">—</span>
        <span id="areaInfo" class="sub area-info"></span>
      </div>

      <div class="build-main">
        <!-- 设备（左） -->
        <a-card class="mes-card device-card" :bordered="false" title="设备">
          <template #extra><span class="card-meta" id="deviceCountLabel"></span></template>

          <div class="device-toolbar">
            <label class="field device-search-field">
              <span class="field-label">搜索设备</span>
              <input id="deviceSearch" type="search" placeholder="名称 / id / machineId / 物品注册名" />
            </label>
            <label class="field">
              <span class="field-label">数量</span>
              <input id="deviceCount" type="number" min="1" max="64" value="1" />
            </label>
            <label class="mes-permission"><input type="checkbox" id="mesBuildMachines" checked /> 允许补建前置机器</label>
            <label class="field">
              <span class="field-label">排列</span>
              <select id="layoutSelect">
                <option value="AUTO">自动</option>
                <option value="ROW">一行</option>
                <option value="GRID">方阵</option>
              </select>
            </label>
            <label class="field field-facing" title="多方块控制器正面朝向。不指定=正面朝玩家。指定后不会偷偷换朝向。">
              <span class="field-label">朝向</span>
              <select id="facingSelect">
                <option value="">不指定（朝玩家）</option>
                <option value="NORTH">北 NORTH</option>
                <option value="EAST">东 EAST</option>
                <option value="SOUTH">南 SOUTH</option>
                <option value="WEST">西 WEST</option>
              </select>
            </label>
          </div>

          <div id="deviceList" class="list device-list"></div>
          <div class="list-foot">
            <a-button id="btnMoreDevices">加载更多</a-button>
          </div>
        </a-card>

        <!-- 右栏：建设订单在上（首屏可见），场地类订单在下 -->
        <div class="build-side">
          <div class="build-orders-head">
            <div class="build-orders-title">
              <h2>建设执行记录</h2>
              <a class="build-orders-sub" href="#/jobs">查看排队与制造进度 →</a>
            </div>
            <div class="build-orders-right">
              <div id="orderFilters" class="order-filters" role="tablist" aria-label="订单筛选">
                <button type="button" class="order-filter active" data-order-filter="all" role="tab" aria-selected="true">全部</button>
                <button type="button" class="order-filter" data-order-filter="running" role="tab" aria-selected="false">进行中</button>
                <button type="button" class="order-filter" data-order-filter="failed" role="tab" aria-selected="false">失败</button>
                <button type="button" class="order-filter" data-order-filter="done" role="tab" aria-selected="false">完成</button>
              </div>
              <span class="card-meta" id="orderCountLabel"></span>
            </div>
          </div>
          <div id="orders" class="list order-list"></div>

          <a-card class="mes-card site-card" :bordered="false">
            <template #title>
              <div class="site-tabs" role="tablist" aria-label="场地类订单">
                <button type="button" class="site-tab active" data-site-tab="flatten" role="tab" aria-selected="true">场地整平</button>
                <button type="button" class="site-tab" data-site-tab="roof" role="tab" aria-selected="false">顶棚</button>
              </div>
            </template>

            <div id="sitePaneFlatten" class="site-pane">
              <p class="card-desc">把工作区地表削平或补平到同一高度；y0 留空时自动取众数高度。</p>
              <div class="site-fields">
                <label class="field">
                  <span class="field-label">高度 y0</span>
                  <input id="y0Input" type="number" placeholder="自动（众数）" />
                </label>
                <label class="field">
                  <span class="field-label">填充材料</span>
                  <select id="fillSelect">
                    <option value="">自动</option>
                    <option value="minecraft:cobblestone">圆石</option>
                    <option value="minecraft:dirt">泥土</option>
                    <option value="minecraft:stone">石头</option>
                  </select>
                </label>
              </div>
              <div class="site-actions">
                <a-button id="btnPreviewFlatten">预览整平</a-button>
                <a-button id="btnSubmitFlatten" type="primary">提交整平订单</a-button>
              </div>
              <div id="flattenPreview" class="preview"></div>
            </div>

            <div id="sitePaneRoof" class="site-pane" hidden>
              <p class="card-desc">在工作区上方铺一层顶棚；roofY 填绝对高度值（不是表达式），必填。</p>
              <div class="site-fields">
                <label class="field">
                  <span class="field-label">顶棚高度 roofY</span>
                  <input id="roofYInput" type="number" placeholder="例如 30" />
                </label>
                <label class="field">
                  <span class="field-label">材料</span>
                  <select id="roofItemSelect">
                    <option value="">自动</option>
                    <option value="minecraft:cobblestone">圆石</option>
                    <option value="minecraft:dirt">泥土</option>
                    <option value="minecraft:stone">石头</option>
                  </select>
                </label>
              </div>
              <div class="site-actions">
                <a-button id="btnPreviewRoof">预览顶棚</a-button>
                <a-button id="btnSubmitRoof" type="primary">提交顶棚订单</a-button>
              </div>
              <div id="roofPreview" class="preview"></div>
            </div>
          </a-card>
        </div>
      </div>
    </div>
  </div>
</template>

<script>
export default { name: "BuildView" };
</script>
