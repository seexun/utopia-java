<template>
   <!-- 后端默认关掉接口文档（JKNOW_API_DOCS_ENABLED 开）：探测 404 就说明一句，
        不嵌一张白板 iframe；开着则照旧 -->
   <i-frame v-if="url" v-model:src="url"></i-frame>
   <div v-else class="swagger-disabled">
      <p>接口文档未开启——后端默认关闭 OpenAPI 文档。</p>
      <p class="swagger-disabled-hint">需要时在部署侧设置环境变量 JKNOW_API_DOCS_ENABLED=true 开启，重启后端后刷新本页。</p>
   </div>
</template>

<script setup lang="ts">
import iFrame from '@/components/iFrame/index.vue'

const url = ref<string | null>(null)

onMounted(async () => {
   try {
      // 探测 api-docs 在不在（关着时后端 404）：文档关掉时 swagger-ui 页同样不在
      const res = await fetch(import.meta.env.VITE_APP_BASE_API + '/v3/api-docs')
      if (res.status !== 404) url.value = import.meta.env.VITE_APP_BASE_API + '/swagger-ui/index.html'
   } catch {
      /* 探测失败（后端没起）：按未开启处理，不嵌 iframe */
   }
})
</script>

<style scoped>
.swagger-disabled {
   padding: 48px 16px;
   text-align: center;
   color: var(--el-text-color-regular);
   line-height: 2;
}
.swagger-disabled-hint {
   font-size: 12px;
   color: var(--el-text-color-secondary);
}
</style>
