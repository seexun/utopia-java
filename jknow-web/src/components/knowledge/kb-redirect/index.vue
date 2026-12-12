<!-- 旧路径（`/graph` 这类不带库的地址）的接管兜底（对照旧仓 KbScope.tsx 的 KbRedirect）。
     jknow 实况（T3 修复轮更正）：源仓「守卫里 await resolveLegacyKbPath 直接
     返回重定向、组件只兜解析失败」的双层结构没有随迁——若依 permission.ts
     守卫不认知域库解析，resolveLegacyKbPath 无守卫接线（函数本体仍在
     composables/useKbContext.ts 供复用）。**本组件就是唯一接管机制**：挂载后
     等 useKbContext 把库解析出来（workspaces/kbs 两个 useQuery 落定）再
     replace 到 /kb/{id}/{page}；解析不出（无工作区/无库）就停在「加载中」
     等待页。不能在路由守卫里同步重定向——那时候库列表还没取回来，localStorage
     里也可能什么都没有（新设备、清过缓存）。（旧仓注释原话。） -->
<script setup lang="ts">
import { computed, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { S } from "@/i18n";
import { useKbContext } from "@/composables/useKbContext";

const route = useRoute();
const router = useRouter();
const { kb, settled } = useKbContext();

const PAGES = [
  "graph",
  "search",
  "chat",
  "library",
  "ontology",
  "mappings",
  "review",
  "settings"
] as const;

/** 页名取自路径第一段；/kb-settings 是老名字，页名是 settings（旧仓路由表逐条） */
const page = computed<(typeof PAGES)[number] | null>(() => {
  const seg = route.path.replace(/^\//, "").split("/")[0] ?? "";
  if (seg === "kb-settings") return "settings";
  return (PAGES as readonly string[]).includes(seg)
    ? (seg as (typeof PAGES)[number])
    : null;
});

watch(
  [() => kb.value?.id, settled],
  ([id, ready]) => {
    if (!id || !ready || !page.value) return;
    router.replace({
      path: `/kb/${id}/${page.value}`,
      query: route.query
    });
  },
  { immediate: true }
);

function reload() {
  window.location.reload();
}
</script>

<!-- 解析落定但无库可去（不是任何工作区成员 / 工作区里没有库且无权自建）时给
     引导卡而不是永远「加载中」（审查 L6 的观察项；文案与 kb-entry 的 8s 引导卡
     同一套——那边等 8 秒才说，这里列表落定就该说）。两个分支下组件根都必须是
     单个真实元素：模板里不放根级注释（dev 模式注释是真实节点，会把根变
     Fragment 卡住 AppMain 的 Transition，kb-entry 根注释的同一条教训） -->
<template>
  <div v-if="settled && !kb" class="grid h-full place-items-center px-6">
    <div class="max-w-sm text-center">
      <h2 class="text-xl text-ink">
        {{ S.kbEntry.guideTitle }}
      </h2>
      <p class="mt-2 text-sm leading-relaxed text-ink-2">
        {{ S.kbEntry.guideBody }}
      </p>
      <el-button class="mt-4" size="default" @click="reload">
        {{ S.kbEntry.retry }}
      </el-button>
    </div>
  </div>
  <!-- 兜底等待页：壳在、内容空（与旧仓 KbRedirect 同宿主同观感——一行「加载中」）。
       **根必须是带内容盒的真实元素**：主区 Transition(mode=out-in) 的离场
       要靠 transitionend/时长超时收尾，空 div 会把离场卡在半途。 -->
  <div v-else class="grid h-full place-items-center px-6">
    <p class="text-sm" style="color: var(--color-ink-3)">{{ S.nav.loading }}</p>
  </div>
</template>
