<template>
  <div class="wf-editor" id="wfEditor">
    <!-- ============================================================ 顶部 -->
    <div class="wf-ed-head">
      <div class="wf-ed-head-left">
        <button type="button" class="ghost sm wf-back" @click="goBack">← 返回列表</button>
        <div class="wf-ed-title">
          <h1>{{ spec.name || (isNew ? '新建工作流' : '工作流') }}</h1>
          <span class="wf-ed-id mono" v-if="spec.id">{{ spec.id }}</span>
        </div>
      </div>
      <div class="wf-ed-actions" v-if="ready">
        <span class="pill warn" v-if="isNew" title="新建的工作流还没有保存到后端">新建 · 未保存</span>
        <span class="pill warn" v-else-if="dirty" title="当前修改尚未保存">有未保存修改</span>
        <span class="pill ok" v-else-if="savedAt" title="当前定义已与后端一致">已保存</span>
        <span class="pill" :class="spec.enabled ? 'ok' : 'muted'">{{ spec.enabled ? '已启用' : '未启用' }}</span>
        <button type="button" class="ghost" :disabled="!!busyKind" @click="onValidate">{{ busyKind === 'validate' ? '校验中…' : '校验' }}</button>
        <button type="button" class="primary" :disabled="!!busyKind" @click="onSave">{{ busyKind === 'save' ? '保存中…' : '保存' }}</button>
        <button type="button" class="ghost" :disabled="!canToggleEnable || !!busyKind" :title="enableHint" @click="onToggleEnable">{{ spec.enabled ? '停用' : '启用' }}</button>
        <button type="button" class="danger" :disabled="!canDelete || !!busyKind" :title="deleteHint" @click="onDelete">删除</button>
      </div>
    </div>

    <!-- ============================================================ 加载中 / 加载失败 -->
    <div class="wf-ed-loading" v-if="!ready && !loadError">
      <span class="wf-spin" aria-hidden="true"></span> 正在加载工作流定义…
    </div>
    <div class="wf-ed-loaderr" v-else-if="loadError">
      <div class="wf-ed-loaderr-ico" aria-hidden="true">!</div>
      <div class="wf-ed-loaderr-body">
        <div class="wf-ed-loaderr-title">工作流加载失败</div>
        <div class="wf-ed-loaderr-msg">{{ loadError }}</div>
        <div class="wf-ed-loaderr-actions">
          <button type="button" class="primary" @click="loadFromRoute">重试</button>
          <button type="button" class="ghost" @click="goBack">返回列表</button>
        </div>
      </div>
    </div>

    <template v-else>
      <!-- ============================================================ 校验错误（顶部列表） -->
      <div class="wf-errors" v-if="errors.length" ref="errorsBox">
        <div class="wf-errors-head">
          <span class="pill err">校验未通过</span>
          <b class="wf-errors-title">{{ errors.length }} 个问题</b>
          <button type="button" class="ghost sm wf-errors-clear" @click="clearErrors">清除</button>
        </div>
        <ul class="wf-error-list">
          <li class="wf-error-item" v-for="(e, i) in errors" :key="i">
            <code class="wf-error-path" v-if="e.path">{{ e.path }}</code>
            <span class="wf-error-msg">{{ e.message || '校验失败' }}</span>
          </li>
        </ul>
      </div>
      <div class="wf-valid" v-else-if="validNotice">
        <span class="pill ok">校验通过</span>
      </div>

      <!-- ============================================================ 名称 / 间隔 / 入参配置 -->
      <div class="wf-config">
        <div class="wf-config-row">
          <label class="wf-cfg-field wf-cfg-name" :class="{ 'has-error': !!fieldErr('name') }" :title="fieldErrMsg('name') || undefined">
            <span class="field-label">名称</span>
            <input v-model="spec.name" type="text" placeholder="工作流名称" maxlength="80" autocomplete="off" />
          </label>
          <label class="wf-cfg-field wf-cfg-interval" :class="{ 'has-error': !!fieldErr('intervalTicks') }" :title="fieldErrMsg('intervalTicks') || undefined">
            <span class="field-label">间隔 intervalTicks</span>
            <span class="wf-cfg-inline">
              <input v-model.number="spec.intervalTicks" type="number" min="1" max="2000" step="1" />
              <span class="wf-cfg-unit">tick</span>
              <span class="wf-cfg-hint" v-if="Number(spec.intervalTicks) > 0">{{ intervalSeconds(spec.intervalTicks) }}</span>
            </span>
          </label>
          <div class="wf-cfg-field wf-cfg-id">
            <span class="field-label">工作流 id</span>
            <span class="wf-cfg-idval mono" :title="spec.id">{{ spec.id || '—' }}</span>
          </div>
        </div>

        <div
          class="wf-input-box"
          :class="{ 'has-error': !!fieldErr('input') || !!fieldErr('input.deviceIds') || !!fieldErr('input.nameRegex') || !!fieldErr('input.dim') || !!fieldErr('input.x') || !!fieldErr('input.y') || !!fieldErr('input.z') }"
        >
          <div class="wf-input-head">
            <span class="wf-input-title"><span class="wf-input-dot"></span>入参 / 触发</span>
            <div class="wf-seg wf-type-seg" role="tablist" aria-label="入参类型">
              <button type="button" role="tab" :aria-selected="inputType === 'devices' ? 'true' : 'false'" :class="{ active: inputType === 'devices' }" @click="setInputType('devices')">设备列表 + 正则</button>
              <button type="button" role="tab" :aria-selected="inputType === 'single' ? 'true' : 'false'" :class="{ active: inputType === 'single' }" @click="setInputType('single')">单机坐标</button>
            </div>
          </div>

          <div class="wf-input-fields" v-if="inputType === 'devices'">
            <label class="wf-cfg-field wf-input-ids" :class="{ 'has-error': !!fieldErr('input.deviceIds') || !!fieldErr('input') }" :title="fieldErrMsg('input.deviceIds') || fieldErrMsg('input') || undefined">
              <span class="field-label">设备列表</span>
              <textarea
                v-model="deviceIdsText"
                rows="2"
                spellcheck="false"
                placeholder="gregtech:gt.blockmachines@100&#10;gregtech:gt.blockmachines@101"
                @input="onDeviceIdsInput"
              ></textarea>
            </label>
            <label class="wf-cfg-field wf-input-regex" :class="{ 'has-error': !!fieldErr('input.nameRegex') }" :title="fieldErrMsg('input.nameRegex') || undefined">
              <span class="field-label">名称正则 nameRegex</span>
              <input v-model="spec.input.nameRegex" type="text" spellcheck="false" placeholder="如 燃煤锅炉" autocomplete="off" />
            </label>
          </div>

          <div class="wf-input-fields wf-input-single" v-else>
            <label class="wf-cfg-field" :class="{ 'has-error': !!fieldErr('input.dim') }" :title="fieldErrMsg('input.dim') || undefined">
              <span class="field-label">维度 dim</span>
              <input v-model.number="spec.input.dim" type="number" step="1" />
            </label>
            <label class="wf-cfg-field" :class="{ 'has-error': !!fieldErr('input.x') }" :title="fieldErrMsg('input.x') || undefined">
              <span class="field-label">x</span>
              <input v-model.number="spec.input.x" type="number" step="1" />
            </label>
            <label class="wf-cfg-field" :class="{ 'has-error': !!fieldErr('input.y') }" :title="fieldErrMsg('input.y') || undefined">
              <span class="field-label">y</span>
              <input v-model.number="spec.input.y" type="number" step="1" />
            </label>
            <label class="wf-cfg-field" :class="{ 'has-error': !!fieldErr('input.z') }" :title="fieldErrMsg('input.z') || undefined">
              <span class="field-label">z</span>
              <input v-model.number="spec.input.z" type="number" step="1" />
            </label>
          </div>

        </div>
      </div>

      <!-- ============================================================ 画布 + 左 palette + 右 inspector -->
      <div class="wf-ed-body">
        <aside class="wf-palette">
          <div class="wf-palette-h">节点</div>
          <button type="button" class="wf-add-btn wf-add-cond" @click="addCondition">
            <span class="wf-add-plus" aria-hidden="true">＋</span>
            <span class="wf-add-text"><b>条件节点</b></span>
          </button>
          <button type="button" class="wf-add-btn wf-add-task" @click="addTask">
            <span class="wf-add-plus" aria-hidden="true">＋</span>
            <span class="wf-add-text"><b>任务节点</b></span>
          </button>
          <div class="wf-meta-warn" v-if="metaErr" :title="metaErr">元数据加载失败</div>

          <div class="wf-palette-h wf-order-h">任务执行顺序</div>
          <div class="wf-order-list" v-if="orderTasks.length">
            <div
              class="wf-order-item"
              v-for="(t, idx) in orderTasks"
              :key="t.id"
              :class="{ 'is-selected': selectedNodeId === t.id }"
              @click="selectNode(t.id)"
            >
              <span class="wf-order-seq">{{ idx + 1 }}</span>
              <span class="wf-order-name" :title="(taskViewOf(t.id).label || t.kind) + ' · ' + t.id">{{ taskViewOf(t.id).label || t.kind || '任务' }}</span>
              <span class="wf-order-btns">
                <button type="button" class="wf-mini nodrag" :disabled="idx === 0" title="上移" @click.stop="moveOrder(idx, -1)">↑</button>
                <button type="button" class="wf-mini nodrag" :disabled="idx === orderTasks.length - 1" title="下移" @click.stop="moveOrder(idx, 1)">↓</button>
              </span>
            </div>
          </div>
          <div class="wf-order-empty" v-else>还没有任务节点。</div>
        </aside>

        <div class="wf-canvas">
          <VueFlow
            ref="vf"
            class="wf-flow"
            v-model:nodes="flowNodes"
            v-model:edges="flowEdges"
            :min-zoom="0.3"
            :max-zoom="1.8"
            :nodes-draggable="true"
            :nodes-connectable="true"
            :elements-selectable="true"
            :zoom-on-scroll="true"
            :zoom-on-double-click="false"
            :pan-on-drag="true"
            :prevent-scrolling="true"
            :fit-view-on-init="false"
            :delete-key-code="null"
            :is-valid-connection="isValidConnection"
            :connection-radius="28"
            default-marker-color="#94a3b8"
            @connect="onConnect"
            @node-click="onNodeClick"
            @node-drag-start="onNodeDragStart"
            @edge-click="onEdgeClick"
            @pane-click="onPaneClick"
            @nodes-initialized="onNodesInitialized"
          >
            <Background pattern-color="#dbe3ee" :gap="18" :size="1" />
            <Controls :show-interactive="false" position="bottom-left" />

            <!-- 根节点：入参 / 触发（不可删） -->
            <template #node-wf-root>
              <div class="wf-node wf-root-node">
                <span class="wf-node-strip"></span>
                <div class="wf-root-top">
                  <span class="wf-node-kind root">入参</span>
                  <span class="wf-root-title">入参 / 触发</span>
                  <span class="wf-root-lock" title="根节点由顶部入参配置生成，不可删除">根 · 不可删</span>
                </div>
                <div class="wf-root-main">{{ rootSummary.main }}</div>
                <div class="wf-root-detail" :title="rootSummary.detail">{{ rootSummary.detail }}</div>
                <div class="wf-root-foot">
                  <span class="wf-root-tag">{{ rootSummary.tag }}</span>
                  <span>每 <b>{{ spec.intervalTicks || '?' }}</b> tick 评估</span>
                </div>
              </div>
            </template>

            <!-- 条件节点 -->
            <template #node-wf-condition="{ id }">
              <div
                class="wf-node wf-cond-node"
                :class="{ 'is-selected': selectedNodeId === id, 'has-error': nodeErrorIds.has(id) }"
                :title="nodeErrorIds.has(id) ? nodeErrorTitle(id) : undefined"
              >
                <span class="wf-node-strip"></span>
                <Handle type="source" :position="Position.Right" id="out" class="wf-handle wf-handle-out" />
                <div class="wf-node-top">
                  <span class="wf-node-kind cond">条件</span>
                  <span class="wf-node-id mono">{{ id }}</span>
                  <span class="wf-node-err-badge" v-if="nodeErrorIds.has(id)" title="有校验错误">!</span>
                  <button type="button" class="wf-node-x nodrag" title="删除条件节点" @mousedown.stop @click.stop="removeNode(id)">×</button>
                </div>
                <div class="wf-node-expr">
                  <b>{{ condViewOf(id).label }}</b>
                  <span class="wf-op">{{ condViewOf(id).op }}</span>
                  <b>{{ condViewOf(id).value }}</b>
                  <span class="wf-unit" v-if="condViewOf(id).unit">{{ condViewOf(id).unit }}</span>
                </div>
                <div class="wf-node-foot mono">{{ condViewOf(id).field || '（未选字段）' }}</div>
              </div>
            </template>

            <!-- 任务节点 -->
            <template #node-wf-task="{ id }">
              <div
                class="wf-node wf-task-node"
                :class="{ 'is-selected': selectedNodeId === id, 'has-error': nodeErrorIds.has(id) }"
                :title="nodeErrorIds.has(id) ? nodeErrorTitle(id) : undefined"
              >
                <span class="wf-node-strip"></span>
                <Handle type="target" :position="Position.Left" id="in" class="wf-handle wf-handle-in" />
                <div class="wf-node-top">
                  <span class="wf-node-kind task">任务</span>
                  <span class="wf-node-id mono">{{ id }}</span>
                  <span class="wf-node-err-badge" v-if="nodeErrorIds.has(id)" title="有校验错误">!</span>
                  <button type="button" class="wf-node-x nodrag" title="删除任务节点" @mousedown.stop @click.stop="removeNode(id)">×</button>
                </div>
                <div class="wf-node-expr">
                  <b>{{ taskViewOf(id).label }}</b>
                  <span class="wf-kind-code mono">{{ taskViewOf(id).kind }}</span>
                </div>
                <div class="wf-node-foot wf-node-params" :title="taskViewOf(id).summary">{{ taskViewOf(id).summary }}</div>
              </div>
            </template>

            <!-- 自定义边：中间 × 可删边 -->
            <template #edge-wf="ep">
              <BaseEdge :id="ep.id" :path="edgeGeom(ep).path" :marker-end="ep.markerEnd" :style="edgeStyle(ep)" :interaction-width="22" />
              <EdgeLabelRenderer>
                <button
                  type="button"
                  class="wf-edge-del nodrag nopan"
                  :style="edgeLabelStyle(ep)"
                  :title="'删除连线：' + edgeTitle(ep)"
                  @mousedown.stop
                  @click.stop="removeEdge(ep.id)"
                >×</button>
              </EdgeLabelRenderer>
            </template>
          </VueFlow>

          <div class="wf-canvas-empty" v-if="!specNodes.length">
            <b>空图</b>
            <span>从左侧添加节点</span>
          </div>
        </div>

        <aside class="wf-inspector">
          <!-- 选中条件 -->
          <template v-if="selectedCondition">
            <div class="wf-insp-head">
              <span class="wf-insp-kind cond">条件节点</span>
              <code class="wf-insp-id">{{ selectedCondition.id }}</code>
              <button type="button" class="danger sm wf-insp-del" @click="removeNode(selectedCondition.id)">删除节点</button>
            </div>

            <div class="wf-insp-field">
              <span class="field-label">字段 field</span>
              <select v-model="selectedCondition.field">
                <option v-for="f in meta.fields" :key="f.key" :value="f.key">{{ fieldOptionLabel(f) }}</option>
                <option v-if="selectedCondition.field && !fieldExists(selectedCondition.field)" :value="selectedCondition.field">{{ selectedCondition.field }}（未知字段）</option>
              </select>
            </div>

            <div class="wf-insp-row2">
              <div class="wf-insp-field">
                <span class="field-label">比较 op</span>
                <select v-model="selectedCondition.op">
                  <option v-for="o in meta.ops" :key="o.op" :value="o.op">{{ o.label || o.op }}</option>
                  <option v-if="selectedCondition.op && !opExists(selectedCondition.op)" :value="selectedCondition.op">{{ selectedCondition.op }}（未知算子）</option>
                </select>
              </div>
              <div class="wf-insp-field">
                <span class="field-label">值 value</span>
                <span class="wf-insp-value">
                  <input v-model.number="selectedCondition.value" type="number" step="any" placeholder="数字" />
                  <span class="wf-insp-unit" v-if="condViewOf(selectedCondition.id).unit">{{ condViewOf(selectedCondition.id).unit }}</span>
                </span>
              </div>
            </div>

            <div class="wf-insp-preview" v-if="selectedCondition.field">
              <span class="wf-insp-preview-label">表达式</span>
              <b>{{ condViewOf(selectedCondition.id).label }} {{ selectedCondition.op }} {{ fmtScalar(selectedCondition.value) }} {{ condViewOf(selectedCondition.id).unit }}</b>
            </div>

            <div class="wf-insp-errs" v-if="selectedNodeErrors.length">
              <div class="wf-insp-err" v-for="(e, i) in selectedNodeErrors" :key="i">
                <span class="wf-insp-err-badge">!</span>
                <span><code v-if="e.path" class="mono">{{ e.path }}</code> {{ e.message }}</span>
              </div>
            </div>

          </template>

          <!-- 选中任务 -->
          <template v-else-if="selectedTask">
            <div class="wf-insp-head">
              <span class="wf-insp-kind task">任务节点</span>
              <code class="wf-insp-id">{{ selectedTask.id }}</code>
              <button type="button" class="danger sm wf-insp-del" @click="removeNode(selectedTask.id)">删除节点</button>
            </div>

            <div class="wf-insp-field">
              <span class="field-label">任务类型 kind</span>
              <select :value="selectedTask.kind" @change="changeTaskKind($event.target.value)">
                <option v-for="t in meta.tasks" :key="t.kind" :value="t.kind">{{ t.label || t.kind }} · {{ t.kind }}</option>
                <option v-if="selectedTask.kind && !taskDef(selectedTask.kind)" :value="selectedTask.kind">{{ selectedTask.kind }}（未知任务）</option>
              </select>
            </div>

            <template v-for="p in taskParams(selectedTask.kind)" :key="p.key">
              <div class="wf-insp-field">
                <span class="field-label">{{ p.label || p.key }} <span class="wf-param-key mono">{{ p.key }}</span></span>
                <select v-if="paramValueType(p) === 'boolean'" v-model="selectedTask.params[p.key]">
                  <option :value="true">是（true）</option>
                  <option :value="false">否（false）</option>
                </select>
                <input
                  v-else-if="paramValueType(p) === 'number'"
                  v-model.number="selectedTask.params[p.key]"
                  type="number"
                  :step="paramStep(p)"
                  placeholder="数字"
                />
                <input v-else v-model="selectedTask.params[p.key]" type="text" spellcheck="false" autocomplete="off" />
                <div class="wf-insp-hint">
                  <template v-if="p.default !== undefined && p.default !== null">默认 {{ fmtScalar(p.default) }}</template>
                  <template v-if="p.unit"> · 单位 {{ p.unit }}</template>
                </div>
              </div>
            </template>
            <div class="wf-insp-empty-params" v-if="!taskParams(selectedTask.kind).length">该任务类型没有可配置参数。</div>

            <div class="wf-insp-errs" v-if="selectedNodeErrors.length">
              <div class="wf-insp-err" v-for="(e, i) in selectedNodeErrors" :key="i">
                <span class="wf-insp-err-badge">!</span>
                <span><code v-if="e.path" class="mono">{{ e.path }}</code> {{ e.message }}</span>
              </div>
            </div>

          </template>

          <!-- 选中连线 -->
          <template v-else-if="selectedEdge">
            <div class="wf-insp-head">
              <span class="wf-insp-kind edge">连线</span>
              <button type="button" class="danger sm wf-insp-del" @click="removeEdge(selectedEdge.id)">删除连线</button>
            </div>
            <div class="wf-edge-desc">
              <div class="wf-edge-side"><span class="wf-edge-tag cond">条件</span><b>{{ nodeTitle(selectedEdge.source) }}</b></div>
              <div class="wf-edge-arrow">↓ 成立</div>
              <div class="wf-edge-side"><span class="wf-edge-tag task">任务</span><b>{{ nodeTitle(selectedEdge.target) }}</b></div>
            </div>
          </template>

          <!-- 未选中 -->
          <template v-else>
            <div class="wf-insp-empty">
              <div class="wf-insp-empty-title">未选中节点</div>
              <div class="wf-insp-graphstat">
                <span>条件 <b>{{ conditionCount }}</b></span>
                <span>任务 <b>{{ taskCount }}</b></span>
                <span>连线 <b>{{ flowEdges.length }}</b></span>
              </div>
            </div>
          </template>
        </aside>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { VueFlow, Handle, Position, MarkerType, BaseEdge, EdgeLabelRenderer, getBezierPath } from '@vue-flow/core';
import { Background } from '@vue-flow/background';
import { Controls } from '@vue-flow/controls';
import '@vue-flow/core/dist/style.css';
import '@vue-flow/core/dist/theme-default.css';
import '@vue-flow/controls/dist/style.css';

/* ============================================================================
 * 常量 / 兜底 meta
 * ========================================================================== */
const ROOT_ID = '__wf_input_root__';
const LAYOUT = { rootX: 170, rootY: 8, condX: 8, taskX: 410, startY: 190, gapY: 112 };

const FALLBACK_META = {
  fields: [
    { key: 'water.mb', label: '水量', unit: 'mB', type: 'number' },
    { key: 'water.capacityMb', label: '水量上限', unit: 'mB', type: 'number' },
    { key: 'fuel.count', label: '燃料数量', unit: '个', type: 'number' },
    { key: 'fuel.gap', label: '燃料缺口', unit: '个', type: 'number' },
    { key: 'ash.count', label: '灰烬数量', unit: '个', type: 'number' },
    { key: 'temperature', label: '温度', unit: 'K', type: 'number' },
    { key: 'dryBoil', label: '是否干烧过', unit: '', type: 'number' },
  ],
  ops: [
    { op: '==', label: '等于 ==' },
    { op: '!=', label: '不等于 !=' },
    { op: '<', label: '小于 <' },
    { op: '<=', label: '小于等于 <=' },
    { op: '>', label: '大于 >' },
    { op: '>=', label: '大于等于 >=' },
  ],
  tasks: [
    {
      kind: 'FILL_WATER',
      label: '补水',
      params: [
        { key: 'container', label: '水容器', type: 'string', default: 'minecraft:water_bucket' },
        { key: 'toMb', label: '补到水量', type: 'number', default: 8000 },
      ],
    },
    {
      kind: 'CLEAR_ASH',
      label: '清灰',
      params: [{ key: 'slot', label: '灰烬槽位', type: 'number', default: 3 }],
    },
    {
      kind: 'REFUEL',
      label: '补煤',
      params: [
        { key: 'item', label: '燃料物品', type: 'string', default: 'minecraft:coal' },
        { key: 'meta', label: '物品 meta', type: 'number', default: 0 },
        { key: 'fillTo', label: '补到数量', type: 'number', default: 64 },
      ],
    },
  ],
};

const TASK_KIND_RANK = { FILL_WATER: 10, CLEAR_ASH: 20, REFUEL: 30 };

/* ============================================================================
 * 状态
 * ========================================================================== */
const route = useRoute();
const router = useRouter();
const vf = ref(null);
const errorsBox = ref(null);

const ready = ref(false);
const loading = ref(false);
const loadError = ref('');
const busyKind = ref('');

const spec = ref({
  schema: 1,
  id: '',
  name: '',
  enabled: false,
  intervalTicks: 20,
  input: { type: 'devices', deviceIds: [], nameRegex: '', dim: 0, x: 0, y: 0, z: 0 },
});
const specNodes = ref([]);
const order = ref([]);
const flowNodes = ref([]);
const flowEdges = ref([]);
const deviceIdsText = ref('');
const selectedNodeId = ref('');
const selectedEdgeId = ref('');

const errors = ref([]);
const validNotice = ref(false);
const savedAt = ref(0);
const baseline = ref('');

const meta = ref({ fields: [], ops: [], tasks: [] });
const metaErr = ref('');
const metaLoaded = ref(false);
let metaPromise = null;

let justSavedId = '';
let bypassGuard = false;
let guardRemove = null;
let loadSeq = 0;

/* ============================================================================
 * 基础小工具
 * ========================================================================== */
function rts() {
  const r = typeof window !== 'undefined' ? window.__rts : null;
  return r && typeof r.tool === 'function' ? r : null;
}
function notify(msg, isErr) {
  const r = typeof window !== 'undefined' ? window.__rts : null;
  try {
    if (r && typeof r.toast === 'function') r.toast(msg, !!isErr);
  } catch (e) { /* ignore */ }
}
function errText(e) {
  return String((e && e.message) || e || '未知错误');
}
// main.js 先 mount 再 import app.js：深链打开编辑器时 window.__rts 可能稍后才出现。
function waitForRts(timeoutMs) {
  return new Promise((resolve) => {
    if (rts()) { resolve(rts()); return; }
    const start = Date.now();
    const timer = setInterval(() => {
      if (rts()) { clearInterval(timer); resolve(rts()); return; }
      if (Date.now() - start >= timeoutMs) { clearInterval(timer); resolve(null); }
    }, 100);
  });
}
async function callTool(name, args) {
  let r = rts();
  if (!r) r = await waitForRts(6000);
  if (!r) throw new Error('RTS 桥未就绪（window.__rts.tool 不可用）');
  return await r.tool(name, args);
}
async function askConfirm(title, message, opts) {
  if (typeof window !== 'undefined' && typeof window.__rtsConfirm === 'function') {
    try { return await window.__rtsConfirm(title, message, opts); } catch (e) { /* fallthrough */ }
  }
  try { return typeof window !== 'undefined' ? window.confirm(message) : false; } catch (e) { return false; }
}
function numOrNull(v) {
  if (v === '' || v == null) return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}
function numOr(v, fb) {
  if (v === '' || v == null) return fb;
  const n = Number(v);
  return Number.isFinite(n) ? n : fb;
}
function fmtScalar(v) {
  if (v === '' || v == null) return '—';
  if (typeof v === 'boolean') return v ? 'true' : 'false';
  if (typeof v === 'object') { try { return JSON.stringify(v); } catch (e) { return String(v); } }
  return String(v);
}
function intervalSeconds(ticks) {
  const n = Number(ticks) || 0;
  if (n <= 0) return '';
  const s = n / 20;
  return '≈ ' + (Number.isInteger(s) ? String(s) : s.toFixed(1)) + ' 秒';
}
function boundaryIncludes(hay, id) {
  if (!hay || !id) return false;
  const word = /[A-Za-z0-9_]/;
  let from = 0;
  while (true) {
    const idx = hay.indexOf(id, from);
    if (idx < 0) return false;
    const before = idx === 0 ? '' : hay[idx - 1];
    const after = idx + id.length >= hay.length ? '' : hay[idx + id.length];
    if (!word.test(before) && !word.test(after)) return true;
    from = idx + 1;
  }
}

/* ============================================================================
 * meta 归一化
 * ========================================================================== */
function normalizeParam(p) {
  const o = p && typeof p === 'object' ? p : {};
  const dv = o.default !== undefined ? o.default : o.defaultValue;
  return {
    key: String(o.key || ''),
    label: o.label != null ? String(o.label) : String(o.key || ''),
    type: o.type != null ? String(o.type) : '',
    default: dv,
    unit: o.unit != null ? String(o.unit) : '',
  };
}
function normalizeMeta(r) {
  const fields = Array.isArray(r && r.fields)
    ? r.fields.map((f) => ({
        key: String((f && f.key) || ''),
        label: f && f.label != null ? String(f.label) : String((f && f.key) || ''),
        unit: f && f.unit != null ? String(f.unit) : '',
        type: f && f.type != null ? String(f.type) : 'number',
      })).filter((f) => f.key)
    : [];
  const ops = Array.isArray(r && r.ops)
    ? r.ops.map((o) => {
        const op = String((o && (o.op != null ? o.op : o.value)) || '');
        return { op, label: o && o.label != null ? String(o.label) : op };
      }).filter((o) => o.op)
    : [];
  const tasks = Array.isArray(r && r.tasks)
    ? r.tasks.map((t) => ({
        kind: String((t && t.kind) || ''),
        label: t && t.label != null ? String(t.label) : String((t && t.kind) || ''),
        params: Array.isArray(t && t.params) ? t.params.map(normalizeParam).filter((p) => p.key) : [],
      })).filter((t) => t.kind)
    : [];
  return { fields, ops, tasks };
}
function fallbackMeta() {
  return normalizeMeta(FALLBACK_META);
}

async function ensureMeta() {
  if (metaLoaded.value) return;
  if (metaPromise) return metaPromise;
  metaPromise = (async () => {
    try {
      const r = await callTool('autobuild_workflow_meta', {});
      if (r && r.ok === false) throw new Error(r.error || 'meta 加载失败');
      const m = normalizeMeta(r);
      const fb = fallbackMeta();
      meta.value = {
        fields: m.fields.length ? m.fields : fb.fields,
        ops: m.ops.length ? m.ops : fb.ops,
        tasks: m.tasks.length ? m.tasks : fb.tasks,
      };
      metaErr.value = '';
    } catch (e) {
      meta.value = fallbackMeta();
      metaErr.value = errText(e);
    } finally {
      metaLoaded.value = true;
      metaPromise = null;
    }
  })();
  return metaPromise;
}

/* ============================================================================
 * 字段 / 任务辅助
 * ========================================================================== */
function taskDef(kind) {
  return (meta.value.tasks || []).find((t) => t.kind === kind) || null;
}
function taskParams(kind) {
  const d = taskDef(kind);
  return d && Array.isArray(d.params) ? d.params : [];
}
function taskLabel(kind) {
  const d = taskDef(kind);
  return d ? (d.label || d.kind) : (kind || '任务');
}
function fieldMeta(key) {
  return (meta.value.fields || []).find((f) => f.key === key) || null;
}
function fieldExists(key) {
  return !!fieldMeta(key);
}
function fieldLabel(key) {
  const f = fieldMeta(key);
  return f ? (f.label || f.key) : (key || '未选字段');
}
function fieldUnit(key) {
  const f = fieldMeta(key);
  return f && f.unit ? f.unit : '';
}
function fieldOptionLabel(f) {
  const name = f.label || f.key;
  let out = name;
  if (f.unit) out += ' (' + f.unit + ')';
  if (f.key && f.key !== name) out += ' · ' + f.key;
  return out;
}
function opExists(op) {
  return (meta.value.ops || []).some((o) => o.op === op);
}
function paramValueType(p) {
  const t = String((p && p.type) || '').toLowerCase();
  if (['number', 'int', 'integer', 'long', 'short', 'byte', 'float', 'double', 'decimal'].indexOf(t) >= 0) return 'number';
  if (['boolean', 'bool'].indexOf(t) >= 0) return 'boolean';
  if (t === 'string' || t === 'text') return 'text';
  const d = p ? p.default : undefined;
  if (typeof d === 'number') return 'number';
  if (typeof d === 'boolean') return 'boolean';
  return 'text';
}
function paramStep(p) {
  const t = String((p && p.type) || '').toLowerCase();
  if (t === 'float' || t === 'double' || t === 'decimal') return 'any';
  return '1';
}
function defaultParamsFor(kind) {
  const out = {};
  for (const p of taskParams(kind)) {
    if (p.default !== undefined) out[p.key] = p.default;
    else out[p.key] = paramValueType(p) === 'number' ? 0 : (paramValueType(p) === 'boolean' ? false : '');
  }
  return out;
}
function applyMetaDefaults() {
  const tasks = meta.value.tasks || [];
  const fields = meta.value.fields || [];
  const ops = meta.value.ops || [];
  for (const n of specNodes.value) {
    if (n.type === 'condition') {
      if (!n.field && fields.length) n.field = fields[0].key;
      if (!n.op && ops.length) n.op = ops[0].op;
      if (n.value === undefined || n.value === null) n.value = 0;
    } else if (n.type === 'task') {
      if (!n.kind && tasks.length) n.kind = tasks[0].kind;
      const def = tasks.find((t) => t.kind === n.kind);
      if (def) {
        if (!n.params || typeof n.params !== 'object') n.params = {};
        for (const p of def.params || []) {
          if (!(p.key in n.params) || n.params[p.key] === undefined) {
            n.params[p.key] = p.default !== undefined ? p.default : (paramValueType(p) === 'number' ? 0 : '');
          }
        }
      }
    }
  }
}
function taskParamsSummary(n) {
  const params = n && n.params && typeof n.params === 'object' ? n.params : {};
  const keys = Object.keys(params);
  if (!keys.length) return '（无参数）';
  return keys.map((k) => k + '=' + fmtScalar(params[k])).join(' · ');
}

/* ============================================================================
 * 视图辅助（节点卡片、根节点摘要）
 * ========================================================================== */
const specById = computed(() => {
  const m = {};
  for (const n of specNodes.value) m[n.id] = n;
  return m;
});
function nodeSpec(id) {
  return specById.value[id] || null;
}
const condViews = computed(() => {
  const m = {};
  for (const n of specNodes.value) {
    if (n.type !== 'condition') continue;
    m[n.id] = {
      field: n.field || '',
      label: fieldLabel(n.field),
      op: n.op || '',
      value: fmtScalar(n.value),
      unit: fieldUnit(n.field),
    };
  }
  return m;
});
const taskViews = computed(() => {
  const m = {};
  for (const n of specNodes.value) {
    if (n.type !== 'task') continue;
    m[n.id] = { label: taskLabel(n.kind), kind: n.kind || '', summary: taskParamsSummary(n) };
  }
  return m;
});
function condViewOf(id) {
  return condViews.value[id] || { field: '', label: '', op: '', value: '', unit: '' };
}
function taskViewOf(id) {
  return taskViews.value[id] || { label: '任务', kind: '', summary: '' };
}
function nodeTitle(id) {
  const n = nodeSpec(id);
  if (!n) return String(id || '?');
  if (n.type === 'condition') {
    const v = condViewOf(id);
    return '条件 ' + id + '：' + (v.label || '未选字段') + ' ' + (v.op || '?') + ' ' + v.value + (v.unit ? ' ' + v.unit : '');
  }
  const t = taskViewOf(id);
  return '任务 ' + id + '：' + (t.label || t.kind || '?');
}

const inputType = computed(() => (spec.value && spec.value.input && spec.value.input.type === 'single' ? 'single' : 'devices'));
const rootSummary = computed(() => {
  const inp = (spec.value && spec.value.input) || {};
  if (inp.type === 'single') {
    return {
      tag: '单机坐标',
      main: 'dim ' + fmtScalar(inp.dim) + ' · (' + fmtScalar(inp.x) + ', ' + fmtScalar(inp.y) + ', ' + fmtScalar(inp.z) + ')',
      detail: '只匹配这一台机器；拆掉 / 改名 / 区块未加载时本轮跳过',
    };
  }
  const ids = Array.isArray(inp.deviceIds) ? inp.deviceIds : [];
  const rx = String(inp.nameRegex || '').trim();
  const parts = [];
  if (ids.length) parts.push('设备 ' + ids.length + ' 台');
  if (rx) parts.push('正则 /' + rx + '/');
  let detail = '';
  if (ids.length) detail = ids.slice(0, 2).join('、') + (ids.length > 2 ? ' 等 ' + ids.length + ' 台' : '');
  else if (rx) detail = '仅按名称正则匹配';
  return {
    tag: '设备列表 + 正则',
    main: parts.join(' · ') || '尚未配置设备 / 正则',
    detail: detail || '设备列表与名称正则至少填一项',
  };
});
const isNew = computed(() => String((route && route.params && route.params.id) || 'new') === 'new');
const canToggleEnable = computed(() => ready.value && !isNew.value);
const canDelete = computed(() => ready.value && !isNew.value);
const enableHint = computed(() => {
  if (isNew.value) return '新建工作流需先保存，之后才能启用';
  return spec.value.enabled
    ? '停用：停止 watcher 与自动开单（不删除已生成工单）'
    : '启用：按入参扫描并挂 watcher（只作用于已保存的定义）';
});
const deleteHint = computed(() => (isNew.value ? '新建工作流还没有保存，无需删除；返回列表即可' : '删除工作流定义（不会删除已生成的工单）'));

const orderTasks = computed(() => order.value.map((id) => specById.value[id]).filter((n) => !!n && n.type === 'task'));
const conditionCount = computed(() => specNodes.value.filter((n) => n.type === 'condition').length);
const taskCount = computed(() => specNodes.value.filter((n) => n.type === 'task').length);

const selectedNode = computed(() => (selectedNodeId.value ? nodeSpec(selectedNodeId.value) : null));
const selectedCondition = computed(() => {
  const n = selectedNode.value;
  return n && n.type === 'condition' ? n : null;
});
const selectedTask = computed(() => {
  const n = selectedNode.value;
  return n && n.type === 'task' ? n : null;
});
const selectedEdge = computed(() => flowEdges.value.find((e) => e.id === selectedEdgeId.value) || null);

/* ============================================================================
 * 构建 spec / 校验
 * ========================================================================== */
function buildSpec() {
  const s = spec.value || {};
  const inp = s.input || {};
  const inType = inp.type === 'single' ? 'single' : 'devices';
  let input;
  if (inType === 'single') {
    input = {
      type: 'single',
      dim: numOrNull(inp.dim),
      x: numOrNull(inp.x),
      y: numOrNull(inp.y),
      z: numOrNull(inp.z),
    };
  } else {
    input = {
      type: 'devices',
      deviceIds: Array.isArray(inp.deviceIds) ? inp.deviceIds.map(String) : [],
      nameRegex: inp.nameRegex != null ? String(inp.nameRegex) : '',
    };
  }
  const nodes = specNodes.value.map((n) => {
    if (n.type === 'condition') {
      return { id: n.id, type: 'condition', field: n.field || '', op: n.op || '', value: numOrNull(n.value) };
    }
    const params = {};
    const src = n.params && typeof n.params === 'object' ? n.params : {};
    for (const k of Object.keys(src)) {
      const v = src[k];
      params[k] = (typeof v === 'number' && !Number.isFinite(v)) ? null : v;
    }
    return { id: n.id, type: 'task', kind: n.kind || '', params };
  });
  const edges = flowEdges.value.map((e) => ({ from: e.source, to: e.target }));
  const taskIds = specNodes.value.filter((n) => n.type === 'task').map((n) => n.id);
  const ord = [];
  for (const id of order.value) if (taskIds.indexOf(id) >= 0 && ord.indexOf(id) < 0) ord.push(id);
  for (const id of taskIds) if (ord.indexOf(id) < 0) ord.push(id);
  return {
    schema: 1,
    id: String(s.id || ''),
    name: String(s.name == null ? '' : s.name).trim(),
    enabled: !!s.enabled,
    intervalTicks: numOrNull(s.intervalTicks),
    input,
    nodes,
    edges,
    order: ord,
  };
}
function buildSignature() {
  const c = buildSpec();
  delete c.enabled;
  return JSON.stringify(c);
}
const signature = computed(() => buildSignature());
const dirty = computed(() => baseline.value !== '' && baseline.value !== signature.value);

function localErrors() {
  const out = [];
  const s = spec.value || {};
  if (!String(s.name || '').trim()) out.push({ path: 'name', message: '名称不能为空' });
  const it = Number(s.intervalTicks);
  if (s.intervalTicks === '' || s.intervalTicks == null || !Number.isFinite(it) || it <= 0 || !Number.isInteger(it)) {
    out.push({ path: 'intervalTicks', message: 'intervalTicks 必须是大于 0 的整数' });
  } else if (it > 2000) {
    out.push({ path: 'intervalTicks', message: 'intervalTicks 必须在 1..2000 之间' });
  }
  const inp = s.input || {};
  if (inp.type === 'single') {
    for (const k of ['dim', 'x', 'y', 'z']) {
      const v = inp[k];
      if (v === '' || v == null || !Number.isFinite(Number(v))) {
        out.push({ path: 'input.' + k, message: k + ' 必须是整数坐标' });
      } else if (!Number.isInteger(Number(v))) {
        out.push({ path: 'input.' + k, message: k + ' 必须是整数' });
      }
    }
  } else {
    const ids = Array.isArray(inp.deviceIds) ? inp.deviceIds : [];
    const rx = String(inp.nameRegex || '');
    if (!ids.length && !rx.trim()) out.push({ path: 'input', message: '设备列表与名称正则至少填一项' });
    if (rx) {
      try { new RegExp(rx); } catch (e) {
        out.push({ path: 'input.nameRegex', message: '正则无法编译：' + String((e && e.message) || e) });
      }
    }
  }
  specNodes.value.forEach((n, i) => {
    if (n.type === 'condition') {
      if (!n.field) out.push({ path: 'nodes[' + i + '].field', message: '请选择条件字段' });
      if (!n.op) out.push({ path: 'nodes[' + i + '].op', message: '请选择比较算子' });
      if (n.value === '' || n.value == null || !Number.isFinite(Number(n.value))) {
        out.push({ path: 'nodes[' + i + '].value', message: '条件值必须是数字' });
      }
    } else if (n.type === 'task') {
      if (!n.kind) out.push({ path: 'nodes[' + i + '].kind', message: '请选择任务类型' });
      for (const p of taskParams(n.kind)) {
        const t = paramValueType(p);
        const v = n.params ? n.params[p.key] : undefined;
        if (t === 'number' && (v === '' || v == null || !Number.isFinite(Number(v)))) {
          out.push({ path: 'nodes[' + i + '].params.' + p.key, message: (p.label || p.key) + ' 必须是数字' });
        }
      }
    }
  });
  return out.filter((e, i, a) => a.findIndex((x) => x.path === e.path && x.message === e.message) === i);
}

function normalizeErrors(r) {
  return Array.isArray(r && r.errors) ? r.errors : [];
}
function setErrors(list) {
  const arr = Array.isArray(list) ? list : [];
  const mapped = arr.map((e) => {
    if (typeof e === 'string') return { path: '', message: e };
    return {
      path: e && e.path != null ? String(e.path) : '',
      message: e && e.message != null ? String(e.message) : (e && e.msg != null ? String(e.msg) : '校验失败'),
    };
  }).filter((e) => e.path || e.message);
  // 收到错误时就把 path 里的 nodes[i] / edges[i] / order[i] 解析成节点 id 存下来：
  // 之后用户增删节点，旧错误也不会错配到别的节点上。
  errors.value = mapped.map((e) => ({ ...e, __nodeIds: errorNodeIds(e) }));
  validNotice.value = false;
}
function clearErrors() {
  errors.value = [];
  validNotice.value = false;
}
function scrollErrors() {
  nextTick(() => {
    try {
      if (errorsBox.value && errorsBox.value.scrollIntoView) errorsBox.value.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
    } catch (e) { /* ignore */ }
  });
}

async function runValidate() {
  const specOut = buildSpec();
  const local = localErrors();
  if (local.length) {
    setErrors(local);
    return false;
  }
  try {
    const r = await callTool('autobuild_workflow_validate', { spec: specOut });
    if (r && r.ok === false) throw new Error(r.error || '校验失败');
    const errs = normalizeErrors(r);
    if (errs.length || r.valid === false) {
      setErrors(errs.length ? errs : [{ path: '', message: (r && r.error) || '校验未通过' }]);
      return false;
    }
    return true;
  } catch (e) {
    setErrors([{ path: '', message: '校验请求失败：' + errText(e) }]);
    return false;
  }
}

/* ============================================================================
 * 校验错误 → 节点高亮（按 path 里 node id / nodes[i] / edges[i] / order[i] 匹配）
 * ========================================================================== */
function errorNodeIds(err) {
  const ids = [];
  const path = String((err && err.path) || '');
  if (!path) return ids;
  for (const n of specNodes.value) if (n.id && boundaryIncludes(path, n.id)) ids.push(n.id);
  let m;
  const reNodeIdx = /\bnodes\s*(?:\[\s*["']?(\d+)["']?\s*\]|\.\s*(\d+)\b)/g;
  while ((m = reNodeIdx.exec(path))) {
    const idx = Number(m[1] != null ? m[1] : m[2]);
    const n = specNodes.value[idx];
    if (n && n.id) ids.push(n.id);
  }
  const reEdgeIdx = /\bedges\s*(?:\[\s*["']?(\d+)["']?\s*\]|\.\s*(\d+)\b)/g;
  while ((m = reEdgeIdx.exec(path))) {
    const idx = Number(m[1] != null ? m[1] : m[2]);
    const e = flowEdges.value[idx];
    if (e) { ids.push(e.source); ids.push(e.target); }
  }
  const reOrderIdx = /\border\s*\[\s*["']?(\d+)["']?\s*\]/g;
  while ((m = reOrderIdx.exec(path))) {
    const id = order.value[Number(m[1])];
    if (id) ids.push(id);
  }
  return ids.filter(Boolean);
}
const nodeErrorIds = computed(() => {
  const s = new Set();
  for (const e of errors.value) for (const id of errorIdsOf(e)) s.add(id);
  return s;
});
function errorIdsOf(e) {
  if (e && Array.isArray(e.__nodeIds)) return e.__nodeIds;
  return errorNodeIds(e);
}
function nodeErrorTitle(id) {
  const msgs = [];
  for (const e of errors.value) {
    if (errorIdsOf(e).indexOf(id) >= 0) msgs.push((e.path ? e.path + ': ' : '') + (e.message || ''));
  }
  return msgs.join('\n');
}
const selectedNodeErrors = computed(() => {
  const id = selectedNodeId.value;
  if (!id) return [];
  return errors.value.filter((e) => errorIdsOf(e).indexOf(id) >= 0);
});
function fieldErr(prefix) {
  const p = String(prefix || '');
  return errors.value.find((e) => {
    const x = String((e && e.path) || '');
    return x === p || x.indexOf(p + '.') === 0 || x.indexOf(p + '[') === 0;
  }) || null;
}
function fieldErrMsg(prefix) {
  const e = fieldErr(prefix);
  return e ? (e.message || '') : '';
}

/* ============================================================================
 * 图 → flow / flow 操作
 * ========================================================================== */
function rootFlowNode() {
  return {
    id: ROOT_ID,
    type: 'wf-root',
    position: { x: LAYOUT.rootX, y: LAYOUT.rootY },
    data: { nodeType: 'input' },
    draggable: false,
    selectable: false,
    connectable: false,
    deletable: false,
  };
}
function nextCondY() {
  const n = specNodes.value.filter((x) => x.type === 'condition').length;
  return LAYOUT.startY + n * LAYOUT.gapY;
}
function nextTaskY() {
  const n = specNodes.value.filter((x) => x.type === 'task').length;
  return LAYOUT.startY + n * LAYOUT.gapY;
}
function buildFlowNodes(list) {
  const out = [rootFlowNode()];
  let ci = 0;
  let ti = 0;
  for (const n of list) {
    if (n.type === 'condition') {
      out.push({
        id: n.id,
        type: 'wf-condition',
        position: { x: LAYOUT.condX, y: LAYOUT.startY + ci * LAYOUT.gapY },
        data: { nodeType: 'condition' },
      });
      ci += 1;
    } else {
      out.push({
        id: n.id,
        type: 'wf-task',
        position: { x: LAYOUT.taskX, y: LAYOUT.startY + ti * LAYOUT.gapY },
        data: { nodeType: 'task' },
      });
      ti += 1;
    }
  }
  return out;
}

let fitWanted = false;
let fitPad = 0.16;
let fitTimer = null;
function applyFit() {
  try {
    if (vf.value && typeof vf.value.fitView === 'function') vf.value.fitView({ padding: fitPad, maxZoom: 1, minZoom: 0.3 });
  } catch (e) { /* ignore */ }
}
function fitGraph(padding) {
  fitPad = padding == null ? 0.16 : padding;
  fitWanted = true;
  nextTick(() => {
    if (fitTimer) clearTimeout(fitTimer);
    fitTimer = setTimeout(() => {
      fitTimer = null;
      if (!fitWanted) return;
      fitWanted = false;
      applyFit();
    }, 90);
  });
}
function onNodesInitialized() {
  if (!fitWanted) return;
  fitWanted = false;
  if (fitTimer) { clearTimeout(fitTimer); fitTimer = null; }
  applyFit();
}

function uid(prefix) {
  const ids = new Set(specNodes.value.map((n) => n.id));
  let i = 1;
  while (ids.has(prefix + i)) i += 1;
  return prefix + i;
}

function selectNode(id) {
  if (!id || id === ROOT_ID || !nodeSpec(id)) return;
  selectedNodeId.value = id;
  selectedEdgeId.value = '';
}

function addCondition() {
  const id = uid('c_');
  const fields = meta.value.fields || [];
  const ops = meta.value.ops || [];
  const node = {
    id,
    type: 'condition',
    field: fields.length ? fields[0].key : 'water.mb',
    op: ops.length ? ops[0].op : '<',
    value: 0,
  };
  specNodes.value = [...specNodes.value, node];
  flowNodes.value = [...flowNodes.value, { id, type: 'wf-condition', position: { x: LAYOUT.condX, y: nextCondY() - LAYOUT.gapY }, data: { nodeType: 'condition' } }];
  selectedNodeId.value = id;
  selectedEdgeId.value = '';
  fitGraph(0.2);
}

function addTask() {
  const id = uid('t_');
  const tasks = meta.value.tasks || [];
  const kind = tasks.length ? tasks[0].kind : 'FILL_WATER';
  const node = { id, type: 'task', kind, params: defaultParamsFor(kind) };
  specNodes.value = [...specNodes.value, node];
  flowNodes.value = [...flowNodes.value, { id, type: 'wf-task', position: { x: LAYOUT.taskX, y: nextTaskY() - LAYOUT.gapY }, data: { nodeType: 'task' } }];
  // 新任务按默认优先级插入（补水 → 清灰 → 补煤）；其它 kind 追加到末尾。
  const rank = TASK_KIND_RANK[kind] != null ? TASK_KIND_RANK[kind] : 999;
  const ord = order.value.slice();
  let at = ord.length;
  for (let i = 0; i < ord.length; i += 1) {
    const other = specById.value[ord[i]];
    if (!other) continue;
    const r = TASK_KIND_RANK[other.kind] != null ? TASK_KIND_RANK[other.kind] : 999;
    if (r > rank) { at = i; break; }
  }
  ord.splice(at, 0, id);
  order.value = ord;
  selectedNodeId.value = id;
  selectedEdgeId.value = '';
  fitGraph(0.2);
}

function removeNode(id) {
  if (!id || id === ROOT_ID) return;
  specNodes.value = specNodes.value.filter((n) => n.id !== id);
  order.value = order.value.filter((x) => x !== id);
  flowNodes.value = flowNodes.value.filter((n) => n.id !== id);
  flowEdges.value = flowEdges.value.filter((e) => e.source !== id && e.target !== id);
  if (selectedNodeId.value === id) selectedNodeId.value = '';
  if (selectedEdgeId.value && !flowEdges.value.some((e) => e.id === selectedEdgeId.value)) selectedEdgeId.value = '';
}

function removeEdge(id) {
  if (!id) return;
  flowEdges.value = flowEdges.value.filter((e) => e.id !== id);
  if (selectedEdgeId.value === id) selectedEdgeId.value = '';
}

function moveOrder(idx, delta) {
  const arr = order.value.slice();
  const to = idx + delta;
  if (to < 0 || to >= arr.length) return;
  const t = arr[idx];
  arr[idx] = arr[to];
  arr[to] = t;
  order.value = arr;
}

function changeTaskKind(kind) {
  const n = selectedTask.value;
  if (!n || !kind || n.kind === kind) return;
  n.kind = kind;
  n.params = defaultParamsFor(kind);
}

/* ------------------------------------------------------------------ Vue Flow 事件 */
function isValidConnection(conn) {
  if (!conn) return false;
  const from = String(conn.source || '');
  const to = String(conn.target || '');
  const a = nodeSpec(from);
  const b = nodeSpec(to);
  if (!a || !b || a.type !== 'condition' || b.type !== 'task') return false;
  if (from === to) return false;
  // 注意：Vue Flow 在 setEdges 时也会用这个函数校验已有边（包括刚加进来的新边），
  // 所以这里只校验「条件 → 任务」类型；重复边由 @connect 里的 onConnect 拦。
  return true;
}
function onConnect(conn) {
  if (!conn) return;
  const from = String(conn.source || '');
  const to = String(conn.target || '');
  const a = nodeSpec(from);
  const b = nodeSpec(to);
  if (!a || !b || a.type !== 'condition' || b.type !== 'task') {
    notify('只能从「条件」连到「任务」', true);
    return;
  }
  if (flowEdges.value.some((e) => e.source === from && e.target === to)) {
    notify('这条边已经存在', true);
    return;
  }
  flowEdges.value = [
    ...flowEdges.value,
    { id: 'e:' + from + '->' + to, source: from, target: to, type: 'wf', markerEnd: MarkerType.ArrowClosed },
  ];
}
function onNodeClick(ev) {
  const id = ev && ev.node && ev.node.id;
  if (!id || id === ROOT_ID) {
    selectedNodeId.value = '';
    selectedEdgeId.value = '';
    return;
  }
  // 点节点里的删除按钮 / 原生控件时不改选择（按钮已 stop，这里再兜一层）
  const t = ev && ev.event && ev.event.target;
  if (t && typeof t.closest === 'function' && t.closest('.wf-node-x')) return;
  selectedNodeId.value = id;
  selectedEdgeId.value = '';
}
function onNodeDragStart(ev) {
  const id = ev && ev.node && ev.node.id;
  if (id && id !== ROOT_ID && nodeSpec(id)) {
    selectedNodeId.value = id;
    selectedEdgeId.value = '';
  }
}
function onEdgeClick(ev) {
  const id = ev && ev.edge && ev.edge.id;
  if (!id) return;
  selectedEdgeId.value = id;
  selectedNodeId.value = '';
}
function onPaneClick() {
  selectedNodeId.value = '';
  selectedEdgeId.value = '';
}

function edgeGeom(ep) {
  try {
    const res = getBezierPath({
      sourceX: ep.sourceX,
      sourceY: ep.sourceY,
      sourcePosition: ep.sourcePosition,
      targetX: ep.targetX,
      targetY: ep.targetY,
      targetPosition: ep.targetPosition,
    });
    return { path: res[0] || '', labelX: res[1] || 0, labelY: res[2] || 0 };
  } catch (e) {
    return { path: '', labelX: 0, labelY: 0 };
  }
}
function edgeLabelStyle(ep) {
  const g = edgeGeom(ep);
  return { transform: 'translate(-50%, -50%) translate(' + g.labelX + 'px, ' + g.labelY + 'px)' };
}
function edgeStyle(ep) {
  const sel = selectedEdgeId.value === ep.id;
  return { stroke: sel ? '#2563eb' : '#98a2b3', strokeWidth: sel ? 2.4 : 1.8 };
}
function edgeTitle(ep) {
  return nodeTitle(ep && ep.source) + ' → ' + nodeTitle(ep && ep.target);
}

/* ============================================================================
 * 入参表单
 * ========================================================================== */
function setInputType(type) {
  if (type !== 'single' && type !== 'devices') return;
  if (!spec.value.input) {
    spec.value.input = { type: 'devices', deviceIds: [], nameRegex: '', dim: 0, x: 0, y: 0, z: 0 };
  }
  const inp = spec.value.input;
  inp.type = type;
  if (type === 'single') {
    for (const k of ['dim', 'x', 'y', 'z']) if (inp[k] == null || inp[k] === '') inp[k] = 0;
  } else {
    if (!Array.isArray(inp.deviceIds)) inp.deviceIds = [];
    if (inp.nameRegex == null) inp.nameRegex = '';
  }
}
function parseDeviceIds(text) {
  return String(text == null ? '' : text).split(/[\n,，;；]+/).map((s) => s.trim()).filter(Boolean);
}
function onDeviceIdsInput(e) {
  if (!spec.value.input) return;
  spec.value.input.deviceIds = parseDeviceIds(e && e.target ? e.target.value : deviceIdsText.value);
}

/* ============================================================================
 * 载入 / 应用工作流
 * ========================================================================== */
function syncInputText() {
  const ids = spec.value && spec.value.input && Array.isArray(spec.value.input.deviceIds) ? spec.value.input.deviceIds : [];
  deviceIdsText.value = ids.join('\n');
}
function initNew() {
  spec.value = {
    schema: 1,
    id: 'wf.custom.' + Date.now(),
    name: '新工作流',
    enabled: false,
    intervalTicks: 20,
    input: { type: 'devices', deviceIds: [], nameRegex: '', dim: 0, x: 0, y: 0, z: 0 },
  };
  specNodes.value = [];
  order.value = [];
  flowEdges.value = [];
  flowNodes.value = [rootFlowNode()];
  selectedNodeId.value = '';
  selectedEdgeId.value = '';
  errors.value = [];
  validNotice.value = false;
  savedAt.value = 0;
  baseline.value = '';
  loadError.value = '';
  syncInputText();
}
function applyWorkflow(wf) {
  const w = wf && typeof wf === 'object' ? wf : {};
  const inp = w.input && typeof w.input === 'object' ? w.input : {};
  const inType = inp.type === 'single' ? 'single' : 'devices';
  spec.value = {
    schema: 1,
    id: String(w.id != null ? w.id : (route.params.id || '')),
    name: w.name != null ? String(w.name) : '',
    enabled: !!w.enabled,
    intervalTicks: w.intervalTicks != null ? Number(w.intervalTicks) : 20,
    input: {
      type: inType,
      deviceIds: Array.isArray(inp.deviceIds) ? inp.deviceIds.map(String) : [],
      nameRegex: inp.nameRegex != null ? String(inp.nameRegex) : '',
      dim: numOr(inp.dim, 0),
      x: numOr(inp.x, 0),
      y: numOr(inp.y, 0),
      z: numOr(inp.z, 0),
    },
  };
  const srcNodes = Array.isArray(w.nodes) ? w.nodes : [];
  const list = [];
  const seen = new Set();
  srcNodes.forEach((n, i) => {
    if (!n || typeof n !== 'object') return;
    let id = String(n.id != null ? n.id : (n.type === 'condition' ? 'c_' : 't_') + (i + 1));
    while (seen.has(id)) id = id + '_' + (i + 1);
    seen.add(id);
    if (n.type === 'condition') {
      let val = n.value;
      if (typeof val === 'string' && val.trim() !== '' && Number.isFinite(Number(val))) val = Number(val);
      list.push({
        id,
        type: 'condition',
        field: n.field != null ? String(n.field) : '',
        op: n.op != null ? String(n.op) : '',
        value: val === undefined || val === null ? '' : val,
      });
    } else if (n.type === 'task') {
      let params;
      if (n.params && typeof n.params === 'object' && !Array.isArray(n.params)) {
        params = { ...n.params };
      } else {
        // 兼容设计稿 §4.1 的扁平写法：kind 以外的字段都当参数（保存只写 params 对象）
        params = {};
        for (const k of Object.keys(n)) {
          if (k !== 'id' && k !== 'type' && k !== 'kind' && k !== 'params') params[k] = n[k];
        }
      }
      list.push({ id, type: 'task', kind: n.kind != null ? String(n.kind) : '', params });
    }
  });
  const ids = new Set(list.map((n) => n.id));

  const edges = [];
  const seenEdges = new Set();
  const srcEdges = Array.isArray(w.edges) ? w.edges : [];
  srcEdges.forEach((e) => {
    if (!e || typeof e !== 'object') return;
    const from = String(e.from != null ? e.from : (e.source != null ? e.source : ''));
    const to = String(e.to != null ? e.to : (e.target != null ? e.target : ''));
    if (!from || !to || !ids.has(from) || !ids.has(to)) return;
    const key = from + '->' + to;
    if (seenEdges.has(key)) return;
    seenEdges.add(key);
    edges.push({ id: 'e:' + from + '->' + to, source: from, target: to, type: 'wf', markerEnd: MarkerType.ArrowClosed });
  });

  const taskIds = list.filter((n) => n.type === 'task').map((n) => n.id);
  const ord = [];
  const rawOrder = Array.isArray(w.order) ? w.order : [];
  for (const raw of rawOrder) {
    const s = String(raw);
    if (taskIds.indexOf(s) >= 0 && ord.indexOf(s) < 0) ord.push(s);
  }
  for (const id of taskIds) if (ord.indexOf(id) < 0) ord.push(id);

  specNodes.value = list;
  order.value = ord;
  flowNodes.value = buildFlowNodes(list);
  flowEdges.value = edges;
  selectedNodeId.value = '';
  selectedEdgeId.value = '';
  errors.value = [];
  validNotice.value = false;
  savedAt.value = 0;
  loadError.value = '';
  syncInputText();
}

async function loadFromRoute() {
  const rid = String((route && route.params && route.params.id) || 'new');
  const seq = (loadSeq += 1);
  ready.value = false;
  loadError.value = '';
  loading.value = true;
  try {
    if (rid === 'new') {
      initNew();
      await ensureMeta();
      if (seq !== loadSeq) return;
      applyMetaDefaults();
      baseline.value = buildSignature();
      ready.value = true;
      fitGraph(0.24);
      return;
    }
    const r = await callTool('autobuild_workflow_get', { id: rid });
    if (seq !== loadSeq) return;
    const wf = r && (r.workflow || r.spec);
    if (!wf) throw new Error((r && r.error) || '后端没有返回工作流定义');
    const wasInvalid = r && r.valid === false;
    applyWorkflow(wf);
    await ensureMeta();
    if (seq !== loadSeq) return;
    applyMetaDefaults();
    baseline.value = buildSignature();
    if (wasInvalid && Array.isArray(r.errors) && r.errors.length) setErrors(r.errors);
    if (justSavedId && justSavedId === rid) {
      savedAt.value = Date.now();
      justSavedId = '';
    }
    ready.value = true;
    fitGraph(0.16);
  } catch (e) {
    if (seq !== loadSeq) return;
    ready.value = false;
    loadError.value = errText(e);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/* ============================================================================
 * 顶部动作：校验 / 保存 / 启停 / 删除 / 返回
 * ========================================================================== */
async function onValidate() {
  if (busyKind.value) return;
  busyKind.value = 'validate';
  try {
    const ok = await runValidate();
    if (ok) {
      errors.value = [];
      validNotice.value = true;
      notify('校验通过', false);
    } else {
      validNotice.value = false;
      notify('校验未通过：请查看顶部错误列表', true);
      scrollErrors();
    }
  } finally {
    busyKind.value = '';
  }
}

async function onSave() {
  if (busyKind.value) return;
  busyKind.value = 'save';
  try {
    const ok = await runValidate();
    if (!ok) {
      notify('校验未通过，未保存；请查看顶部错误列表', true);
      scrollErrors();
      return;
    }
    const specOut = buildSpec();
    const r = await callTool('autobuild_workflow_save', { spec: specOut });
    const errs = normalizeErrors(r);
    if ((r && r.ok === false) || errs.length || (r && r.valid === false)) {
      setErrors(errs.length ? errs : [{ path: '', message: (r && r.error) || '保存失败' }]);
      notify('保存失败：请查看顶部错误列表', true);
      scrollErrors();
      return;
    }
    const savedId = String((r && (r.id || (r.workflow && r.workflow.id))) || specOut.id || '');
    errors.value = [];
    validNotice.value = false;
    const curId = String((route && route.params && route.params.id) || 'new');
    if (savedId && savedId !== String(specOut.id)) spec.value.id = savedId;
    if (isNew.value || curId !== savedId) {
      // 新建保存成功 / 后端换了 id：把 URL 换成真实 id，避免刷新后又变成空白新建
      justSavedId = savedId;
      savedAt.value = Date.now();
      baseline.value = buildSignature();
      await router.replace({ name: 'workflow-edit', params: { id: savedId } });
    } else {
      savedAt.value = Date.now();
      baseline.value = buildSignature();
    }
    notify('已保存工作流：' + (spec.value.name || spec.value.id), false);
  } catch (e) {
    setErrors([{ path: '', message: '保存请求失败：' + errText(e) }]);
    notify('保存失败：' + errText(e), true);
    scrollErrors();
  } finally {
    busyKind.value = '';
  }
}

async function onToggleEnable() {
  if (busyKind.value || !canToggleEnable.value) return;
  const target = !spec.value.enabled;
  busyKind.value = 'enable';
  try {
    const r = await callTool('autobuild_workflow_enable', { id: String(spec.value.id), enabled: target });
    if (r && r.ok === false) throw new Error(r.error || '切换启用状态失败');
    spec.value.enabled = target;
    if (!savedAt.value) savedAt.value = Date.now();
    notify((target ? '已启用工作流：' : '已停用工作流：') + (spec.value.name || spec.value.id), false);
  } catch (e) {
    notify('切换启用状态失败：' + errText(e), true);
  } finally {
    busyKind.value = '';
  }
}

async function onDelete() {
  if (busyKind.value || !canDelete.value) return;
  const name = spec.value.name || spec.value.id;
  const yes = await askConfirm(
    '删除工作流',
    '确定删除工作流「' + name + '」？\n\n它的 watcher 会停止；已生成的工单不会被删除。此操作不可恢复。',
    { okText: '删除' }
  );
  if (!yes) return;
  busyKind.value = 'delete';
  try {
    const r = await callTool('autobuild_workflow_delete', { id: String(spec.value.id) });
    if (r && r.ok === false) throw new Error(r.error || '删除工作流失败');
    notify('已删除工作流：' + name, false);
    bypassGuard = true;
    await router.push({ name: 'workflows' });
  } catch (e) {
    notify('删除工作流失败：' + errText(e), true);
  } finally {
    busyKind.value = '';
  }
}

function goBack() {
  router.push({ name: 'workflows' });
}

/* ============================================================================
 * 键盘 / 离开守卫
 * ========================================================================== */
function isEditableTarget(t) {
  if (!t || !t.tagName) return false;
  const tag = String(t.tagName).toUpperCase();
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || t.isContentEditable === true;
}
function onKeydown(e) {
  if (!e) return;
  const editable = isEditableTarget(e.target);
  if (e.key === 'Escape') {
    if (editable) return;
    if (selectedNodeId.value || selectedEdgeId.value) {
      selectedNodeId.value = '';
      selectedEdgeId.value = '';
    }
    return;
  }
  if (e.key !== 'Delete' && e.key !== 'Backspace') return;
  if (editable) return;
  if (selectedEdgeId.value) {
    e.preventDefault();
    removeEdge(selectedEdgeId.value);
    return;
  }
  if (selectedNodeId.value && selectedNodeId.value !== ROOT_ID) {
    e.preventDefault();
    removeNode(selectedNodeId.value);
  }
}
function onBeforeUnload(e) {
  if (!dirty.value) return;
  e.preventDefault();
  e.returnValue = '';
}

/* ============================================================================
 * 生命周期
 * ========================================================================== */
watch(
  () => (route && route.params ? route.params.id : ''),
  () => { loadFromRoute(); },
  { immediate: true }
);

watch(signature, () => {
  if (validNotice.value) validNotice.value = false;
});

onMounted(() => {
  window.addEventListener('keydown', onKeydown);
  window.addEventListener('beforeunload', onBeforeUnload);
  if (router && typeof router.beforeEach === 'function') {
    guardRemove = router.beforeEach(async (to) => {
      if (bypassGuard) return true;
      if (!ready.value || !dirty.value) return true;
      if (to && to.name === 'workflow-edit') return true; // 保存后换 id / 编辑器内部跳转
      const yes = await askConfirm(
        '放弃未保存的修改？',
        '当前工作流有未保存的修改。离开后这些修改会丢失。',
        { okText: '放弃并离开', cancelText: '继续编辑' }
      );
      return !!yes;
    });
  }
});
onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown);
  window.removeEventListener('beforeunload', onBeforeUnload);
  if (guardRemove) {
    try { guardRemove(); } catch (e) { /* ignore */ }
    guardRemove = null;
  }
});
</script>
