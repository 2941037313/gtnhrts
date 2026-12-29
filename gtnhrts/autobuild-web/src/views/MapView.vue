<template>
<div class="view view-mapview" id="tabMap">
  <div id="mapApp" class="map-app page-wrap" v-html="html"></div>
</div>
</template>

<script>
import html from './mapInner.html?raw';
export default { name: "MapView", data() { return { html }; } };
</script>
