<template>
   <div>
      <!-- 后端默认关掉 Druid 控制台（JKNOW_DRUID_CONSOLE_ENABLED 开）：探测 404 就
           说明一句，不嵌一张白板 iframe；开着则照旧 -->
      <i-frame v-if="url" v-model:src="url"></i-frame>
      <div v-else class="monitor-disabled">
         <p>数据监控未开启——后端默认关闭 Druid 控制台。</p>
         <p class="monitor-disabled-hint">需要时在部署侧设置环境变量 JKNOW_DRUID_CONSOLE_ENABLED=true 开启，重启后端后刷新本页。</p>
      </div>
   </div>
</template>

<script setup lang="ts">
import iFrame from '@/components/iFrame/index.vue'

const url = ref<string | null>(null)

onMounted(async () => {
   try {
      // 探测登录页在不在（关着时后端 404）：同源代理路径，无需鉴权头
      const res = await fetch(import.meta.env.VITE_APP_BASE_API + '/druid/login.html')
      if (res.status !== 404) url.value = import.meta.env.VITE_APP_BASE_API + '/druid/login.html'
   } catch {
      /* 探测失败（后端没起）：按未开启处理，不嵌 iframe */
   }
})
</script>

<style scoped>
.monitor-disabled {
   padding: 48px 16px;
   text-align: center;
   color: var(--el-text-color-regular);
   line-height: 2;
}
.monitor-disabled-hint {
   font-size: 12px;
   color: var(--el-text-color-secondary);
}
</style>
