<!-- 库级页面的「打不开」状态页（审查 L6 / cfg P3-4）：库不存在或已删除（404）、
     无权访问（其余状态）。各 kb 页共用——`v-if="scope.noAccess.value"` 挂上即可
     （页面原内容挪进 v-else 分支），不再渲染成 0 文档/0 来源的空库。
     标题与说明出自词典 kbScope；动作两路：「回到首页」（经 / 的库解析落到自己
     的库）和自己的库列表（点一个 = 同页换库，switchKb 停在当前页）。
     注意：模板根内不要放注释——本组件常作为页面根的 v-if 分支，dev 模式下根级
     注释是真实节点，会把组件根变成 Fragment 卡住 AppMain 的 Transition（kb-entry
     根注释的同一条教训）。 -->
<script setup lang="ts">
import { computed } from "vue";
import { useRouter } from "vue-router";
import { S } from "@/i18n";
import { useKbContext } from "@/composables/useKbContext";

const props = defineProps<{ status: number }>();

const router = useRouter();
const { kbs, switchKb } = useKbContext();

const missing = computed(() => props.status === 404);
</script>

<template>
  <div class="utopia-page-scope grid h-full place-items-center px-6">
    <div class="max-w-sm text-center">
      <h2 class="text-xl text-ink">
        {{ missing ? S.kbScope.missingTitle : S.kbScope.deniedTitle }}
      </h2>
      <p class="mt-2 text-body/relaxed text-ink-2">
        {{ missing ? S.kbScope.missingBody : S.kbScope.deniedBody }}
      </p>
      <el-button class="mt-4" size="default" @click="router.push('/')">
        {{ S.nav.returnHome }}
      </el-button>
      <!-- 自己的库：点一个同页换库（列表经 useKbContext 解析当前工作区；
           没有库就不摆这一节——引导卡的话由 /graph 那条路的 KbRedirect 说） -->
      <div v-if="kbs.length > 0" class="mt-6">
        <p class="text-sub text-ink-3">{{ S.kbScope.myKbs }}</p>
        <div class="mt-2 flex flex-wrap justify-center gap-2">
          <el-button
            v-for="k in kbs"
            :key="k.id"
            size="small"
            @click="switchKb(k.id)"
          >
            {{ k.name }}
          </el-button>
        </div>
      </div>
    </div>
  </div>
</template>
