<!-- 品牌字标（对照旧仓 ui/index.tsx Wordmark）：渐变色块里一个首字 + 系统名称。
     故障页（服务端失联、404）用（.logo-mark/.logo-name 在 utopia.scss）。
     名称来自站点品牌（V0128，系统管理 → 系统信息里改），不再是词典里写死的。
     旧仓这里是指向 utopia.bi 的外链——那是原产品的官网；名称可以改之后没有对应的
     地址可链，去掉。 -->
<script setup lang="ts">
import { computed } from "vue";
import { useBrandingStoreHook } from "@/store/knowledge/modules/branding";

const branding = useBrandingStoreHook();
const mark = computed(() => [...branding.name][0] ?? "");
</script>

<template>
  <div class="inline-flex items-center gap-2.5">
    <span class="logo-mark">{{ mark }}</span>
    <span class="logo-name">{{ branding.name }}</span>
  </div>
</template>
