import { createRouter, createWebHashHistory } from 'vue-router';
import BuildView from '../views/BuildView.vue';
import TreeView from '../views/TreeView.vue';
import PatternsView from '../views/PatternsView.vue';
import JobsView from '../views/JobsView.vue';
import WorkflowsView from '../views/WorkflowsView.vue';
import MapView from '../views/MapView.vue';

export const routes = [
  { path: '/', redirect: '/build' },
  { path: '/build', name: 'build', component: BuildView, meta: { title: '自动建造' } },
  { path: '/tree', name: 'tree', component: TreeView, meta: { title: '合成树' } },
  { path: '/patterns', name: 'patterns', component: PatternsView, meta: { title: '样板 · 收藏' } },
  { path: '/jobs', name: 'jobs', component: JobsView, meta: { title: '工单' } },
  { path: '/workflows', name: 'workflows', component: WorkflowsView, meta: { title: '工作流' } },
  { path: '/workflows/:id', name: 'workflow-edit', component: WorkflowsView, meta: { title: '工作流 · 图编排', page: 'workflows' } },
  { path: '/map', name: 'map', component: MapView, meta: { title: '区域地图' } },
];

export default createRouter({
  history: createWebHashHistory(),
  routes,
});
