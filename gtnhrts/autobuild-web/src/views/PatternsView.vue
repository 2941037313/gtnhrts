<template>
  <div class="view view-patternsview">
    <div class="mes-page">
      <div class="mes-head">
        <div>
          <h1>样板 · 收藏</h1>
          <p class="lede">生成样板时锁定的自制子配方、收藏的优先配方，以及已禁用配方的恢复入口。</p>
        </div>
      </div>

      <a-row :gutter="[16, 16]">
        <a-col :xs="24" :lg="8">
          <a-card class="mes-card patterns-card" :bordered="false" title="样板">
            <template #extra><a-tag id="patternCountLabel" color="blue">0</a-tag></template>
            <p class="card-desc">生产中锁定的自制子配方。</p>
            <div id="patternList" class="list"></div>
          </a-card>
        </a-col>
        <a-col :xs="24" :lg="8">
          <a-card class="mes-card patterns-card" :bordered="false" title="收藏">
            <template #extra><a-tag id="favoriteCountLabel" color="gold">0</a-tag></template>
            <p class="card-desc">优先选用的配方收藏。</p>
            <div id="favoriteList" class="list"></div>
          </a-card>
        </a-col>
        <a-col :xs="24" :lg="8">
          <a-card class="mes-card patterns-card" :bordered="false" title="已禁用配方">
            <template #extra><a-tag id="disabledCountLabel" color="default">0</a-tag></template>
            <p class="card-desc">被手动禁用的配方，可在这里恢复。</p>
            <div id="disabledList" class="list"></div>
          </a-card>
        </a-col>
      </a-row>
    </div>
  </div>
</template>

<script>
export default { name: "PatternsView" };
</script>
