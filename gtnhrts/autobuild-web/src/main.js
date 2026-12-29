import * as Vue from 'vue';
import { createApp } from 'vue';
import Antd from 'ant-design-vue';
import 'ant-design-vue/dist/reset.css';
import '../style.css';
import App from './App.vue';
import router from './router';

// 旧页面脚本（app.js / tree.js / map.js / jobs.js ...）还是按全局 Vue 写的；先把它挂回 window。
window.Vue = Vue;
window.Antd = Antd;

const app = createApp(App);
app.use(router);
app.use(Antd);
app.mount('#app');

// 旧脚本里有大量按 id 取 DOM 的初始化，必须在 Vue 把五个视图都渲染出来之后才 import。
// （views 都用 v-show 常驻，DOM 一直在，老代码里的 document.getElementById 都还能用）
await import('../app.js');
await import('../icons.js');
await import('../tree.js');
await import('../nei.js');
await import('../jobs.js');
await import('../map.js');
await import('../hot.js');

// 初始进入的页面补一次 onShow（等价于 old setTab 里的分发）
const name = (router.currentRoute.value && router.currentRoute.value.name) || 'build';
if (name === 'tree' && window.GtnhTree && window.GtnhTree.onShow) window.GtnhTree.onShow();
if (name === 'patterns' && window.GtnhTree && window.GtnhTree.onShowPatterns) window.GtnhTree.onShowPatterns();
if (name === 'jobs' && window.GtnhJobs && window.GtnhJobs.onShow) window.GtnhJobs.onShow();
if (name === 'map' && window.GtnhMap && window.GtnhMap.onShow) window.GtnhMap.onShow();
