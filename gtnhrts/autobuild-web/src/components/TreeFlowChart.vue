<template>
  <VueFlow
    ref="vf"
    class="tree-flow"
    :nodes="nodes"
    :edges="edges"
    :min-zoom="0.12"
    :max-zoom="2.5"
    :nodes-draggable="false"
    :nodes-connectable="false"
    :elements-selectable="false"
    :zoom-on-scroll="true"
    :zoom-on-double-click="false"
    :zoom-on-pinch="true"
    :pan-on-drag="true"
    :prevent-scrolling="true"
    :fit-view-on-init="false"
    @node-click="onNodeClick"
    @viewport-change="onViewportChange"
  >
    <Background pattern-color="#dbe3ee" :gap="18" :size="1" />
    <Controls :show-interactive="false" position="bottom-left" />

    <template #node-tree="{ id, data }">
      <div
        :key="data.branchKey"
        class="vf-node"
        :class="['tone-' + (data.tone || 'muted'), { missing: data.missing, collapsed: data.collapsed, ghost: data.ghost, place: data.place }]"
        :title="data.tooltip"
        @click.stop="clickNode(id)"
      >
        <span class="vf-strip"></span>
        <span class="item-ico vf-ico" :data-item-key="data.iconKey || ''" :data-fallback="data.fallback || ''"></span>
        <button
          v-if="data.placementAction"
          type="button"
          class="vf-machine-ico placement-action"
          title="查看放置步骤"
          aria-label="查看放置步骤"
          @click.stop="clickMachine(id)"
        ></button>
        <span
          v-else-if="data.machineIcon"
          class="item-ico vf-machine-ico"
          :class="{ 'is-ghost': data.ghost }"
          :data-item-key="data.machineIcon"
          :data-fallback="data.machineFallback || '机'"
          :title="data.machineHint || '查看机器状态'"
          role="button"
          tabindex="0"
          @click.stop="clickMachine(id)"
          @keydown.enter.stop="clickMachine(id)"
          @keydown.space.prevent.stop="clickMachine(id)"
        ></span>
        <div class="vf-main">
          <div class="vf-line1">
            <span class="vf-name">{{ data.label }}</span>
            <span class="vf-qty">×{{ data.qty }}</span>
          </div>
          <div class="vf-line2">
            <span v-if="data.chip" class="vf-chip" :class="'tone-' + (data.tone || 'muted')">{{ data.chip }}</span>
            <span class="vf-sub">{{ data.sub }}</span>
          </div>
        </div>
        <button
          v-if="data.expandable"
          type="button"
          class="vf-toggle"
          :title="data.collapsed ? '展开' : '折叠'"
          @click.stop="toggleCollapse(id)"
        >{{ data.collapsed ? '▸' : '▾' }}</button>
        <Handle type="target" position="top" />
        <Handle type="source" position="bottom" />
      </div>
    </template>
  </VueFlow>
</template>

<script setup>
import { nextTick, ref } from 'vue';
import { VueFlow, Handle } from '@vue-flow/core';
import { Background } from '@vue-flow/background';
import { Controls } from '@vue-flow/controls';
import '@vue-flow/core/dist/style.css';
import '@vue-flow/core/dist/theme-default.css';
import '@vue-flow/controls/dist/style.css';

const vf = ref(null);
const nodes = ref([]);
const edges = ref([]);

function observeIcons() {
  try { if (window.GtnhIcons) window.GtnhIcons.observe(document.querySelector('.tree-flow')); } catch (e) { /* ignore */ }
}

/** 更新图数据。opts.fit=true → 更新完自动适应视图（新树/换条目时用）。 */
function setGraph(newNodes, newEdges, opts) {
  // A different recipe can occupy the same path. Release observers of the
  // old elements before keyed replacement, then bind only the current icons.
  const root = document.querySelector('.tree-flow');
  if (root) window.GtnhIcons?.release(root);
  if (opts?.incremental) {
    // Preserve unchanged node objects and icon bindings while the draft grows.
    const oldNodes = new Map(nodes.value.map(n => [n.id, n]));
    const oldEdges = new Map(edges.value.map(e => [e.id, e]));
    nodes.value = newNodes.map(n => {
      const old = oldNodes.get(n.id);
      if (!old || old.position.x !== n.position.x || old.position.y !== n.position.y) return n;
      return Object.keys(n.data).every(k => n.data[k] === old.data[k]) ? old : n;
    });
    edges.value = newEdges.map(e => {
      const old = oldEdges.get(e.id);
      return old && old.style.stroke === e.style.stroke && old.style.strokeDasharray === e.style.strokeDasharray ? old : e;
    });
  } else {
    nodes.value = newNodes || [];
    edges.value = newEdges || [];
  }
  nextTick(() => {
    observeIcons();
    if (opts && opts.fit) {
      setTimeout(() => {
        try { if (vf.value && vf.value.fitView) vf.value.fitView({ padding: 0.16, maxZoom: 1, minZoom: 0.12 }); } catch (e) { /* ignore */ }
      }, 50);
    }
  });
}

function zoomIn() { try { vf.value && vf.value.zoomIn(); } catch (e) { /* ignore */ } }
function zoomOut() { try { vf.value && vf.value.zoomOut(); } catch (e) { /* ignore */ } }
function fitView() {
  try { vf.value && vf.value.fitView({ padding: 0.16, maxZoom: 1, minZoom: 0.12 }); } catch (e) { /* ignore */ }
}

function clickNode(id) {
  try { if (window.GtnhTree && window.GtnhTree.openPath) window.GtnhTree.openPath(id); } catch (e) { /* ignore */ }
}
function clickMachine(id) {
  try { if (window.GtnhTree && window.GtnhTree.openMachine) window.GtnhTree.openMachine(id); } catch (e) { /* ignore */ }
}
function toggleCollapse(id) {
  try { if (window.GtnhTree && window.GtnhTree.toggleCollapse) window.GtnhTree.toggleCollapse(id); } catch (e) { /* ignore */ }
}
function onNodeClick(ev) {
  try {
    const t = ev && ev.event && ev.event.target;
    if (t && t.closest && t.closest('.vf-machine-ico')) return; // 点机器图标只开「机器状态」弹窗
  } catch (e) { /* ignore */ }
  if (ev && ev.node && ev.node.id != null) clickNode(ev.node.id);
}
function onViewportChange(viewport) {
  try {
    const label = document.getElementById('treeZoomLabel');
    if (label && viewport && typeof viewport.zoom === 'number') label.textContent = Math.round(viewport.zoom * 100) + '%';
  } catch (e) { /* ignore */ }
}

defineExpose({ setGraph, zoomIn, zoomOut, fitView, setViewport: (vp) => { try { vf.value && vf.value.setViewport(vp); } catch (e) { /* ignore */ } } });
</script>
