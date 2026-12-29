<template>
  <a-layout class="app-shell">
    <a-layout-sider class="app-side" :width="212" theme="dark">
      <div class="side-brand">
        <span class="side-logo" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2 3 7v10l9 5 9-5V7l-9-5Z"/><path d="m3 7 9 5 9-5"/><path d="M12 12v10"/></svg>
        </span>
        <div>
          <div class="side-name">GTNH MES</div>
          <div class="side-sub">生产制造执行系统</div>
        </div>
      </div>

      <a-menu class="side-menu" theme="dark" mode="inline" :selectedKeys="[menuKey]" @click="onMenuClick">
        <a-menu-item key="/build"><span class="side-ico">▤</span><span>自动建造</span></a-menu-item>
        <a-menu-item key="/tree"><span class="side-ico">⌘</span><span>合成树</span></a-menu-item>
        <a-menu-item key="/patterns"><span class="side-ico">▦</span><span>样板 · 收藏</span></a-menu-item>
        <a-menu-item key="/jobs"><span class="side-ico">≡</span><span>工单</span></a-menu-item>
        <a-menu-item key="/workflows"><span class="side-ico">⇄</span><span>工作流</span></a-menu-item>
        <a-menu-item key="/map"><span class="side-ico">◈</span><span>区域地图</span></a-menu-item>
      </a-menu>

      <div class="side-foot">本地控制台 · GTNH-RTS</div>
    </a-layout-sider>

    <a-layout class="app-body">
      <a-layout-header class="top topbar">
        <span id="conn" class="pill warn">连接中…</span>
        <button id="btnRefresh" class="ghost sm">刷新</button>
      </a-layout-header>
      <a-layout-content class="app-main">
        <BuildView v-show="page === 'build'" />
        <TreeView v-show="page === 'tree'" />
        <PatternsView v-show="page === 'patterns'" />
        <JobsView v-show="page === 'jobs'" />
        <WorkflowsView v-show="page === 'workflows'" />
        <MapView v-show="page === 'map'" />
      </a-layout-content>
    </a-layout>
  </a-layout>
</template>

<script setup>
import { computed, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import BuildView from './views/BuildView.vue';
import TreeView from './views/TreeView.vue';
import PatternsView from './views/PatternsView.vue';
import JobsView from './views/JobsView.vue';
import WorkflowsView from './views/WorkflowsView.vue';
import MapView from './views/MapView.vue';

const route = useRoute();
const router = useRouter();
// 路由的 meta.page 可以让多个子路由共用同一个常驻视图（如 /workflows 与 /workflows/:id）。
const page = computed(() => (route.meta && route.meta.page) || route.name || 'build');
const menuKey = computed(() => (String(route.path || '').indexOf('/workflows') === 0 ? '/workflows' : route.path));

function onMenuClick(info) {
  if (info && info.key && info.key !== route.path) router.push(info.key);
}

watch(page, (name) => {
  if (name === 'tree' && window.GtnhTree && window.GtnhTree.onShow) window.GtnhTree.onShow();
  if (name === 'patterns' && window.GtnhTree && window.GtnhTree.onShowPatterns) window.GtnhTree.onShowPatterns();
  if (name === 'jobs' && window.GtnhJobs && window.GtnhJobs.onShow) window.GtnhJobs.onShow();
  if (name === 'map' && window.GtnhMap && window.GtnhMap.onShow) window.GtnhMap.onShow();
});
</script>
