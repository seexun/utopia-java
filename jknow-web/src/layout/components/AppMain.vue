<template>
  <section class="app-main" :class="{ 'app-main--flush': flush }">
    <router-view v-slot="{ Component, route }">
      <transition name="fade-transform" mode="out-in">
        <keep-alive :include="tagsViewStore.cachedViews">
          <component v-if="!route.meta.link" :is="Component" :key="route.path"/>
        </keep-alive>
      </transition>
    </router-view>
    <iframe-toggle />
    <copyright />
  </section>
</template>

<script setup lang="ts">
import copyright from "./Copyright/index.vue"
import iframeToggle from "./IframeToggle/index.vue"
import useTagsViewStore from '@/store/modules/tagsView'

const route = useRoute()
const tagsViewStore = useTagsViewStore()

/** 贴边页（路由链上任一记录带 meta.flush）：主区不留那圈 16px 内边距，由页面自己
 *  铺到边。账户层壳自带页签条与灰底——留着边，页签条会缩在标签栏里面，四周再露
 *  一圈白，像白框里又套了一个框 */
const flush = computed(() => route.matched.some(r => r.meta.flush))

onMounted(() => {
  addIframe()
})

watchEffect(() => {
  addIframe()
})

function addIframe(): void {
  if (route.meta.link) {
    useTagsViewStore().addIframeView(route)
  }
}
</script>

<style lang="scss" scoped>
.app-main {
  /* 54 = navbar 54 */
  min-height: calc(100vh - 54px);
  width: 100%;
  position: relative;
  overflow: hidden;
}

/* 贴边页：盖掉 theme.scss 给 .app-main 的 padding: 16px（底部版权条的留白另有规则，照旧） */
.app-main--flush {
  padding: 0;
}

.fixed-header + .app-main {
  overflow-y: auto;
  scrollbar-gutter: auto;
  height: calc(100vh - 54px);
  min-height: 0px;
}

.app-main:has(.copyright) {
  padding-bottom: 36px;
}

.fixed-header + .app-main {
  margin-top: 54px;
}

.hasTagsView {
  .app-main {
    /* 92 = navbar + tags-view = 54 + 38 */
    min-height: calc(100vh - 92px);
  }

  .fixed-header + .app-main {
    margin-top: 92px;
    height: calc(100vh - 92px);
    min-height: 0px;
  }
}

/* 移动端fixed-header优化 */
@media screen and (max-width: 991px) {
  .fixed-header + .app-main {
    padding-bottom: max(60px, calc(constant(safe-area-inset-bottom) + 40px));
    padding-bottom: max(60px, calc(env(safe-area-inset-bottom) + 40px));
    overscroll-behavior-y: none;
  }

  .hasTagsView .fixed-header + .app-main {
    padding-bottom: max(60px, calc(constant(safe-area-inset-bottom) + 40px));
    padding-bottom: max(60px, calc(env(safe-area-inset-bottom) + 40px));
    overscroll-behavior-y: none;
  }
}

@supports (-webkit-touch-callout: none) {
  @media screen and (max-width: 991px) {
    .fixed-header + .app-main {
      padding-bottom: max(17px, calc(constant(safe-area-inset-bottom) + 10px));
      padding-bottom: max(17px, calc(env(safe-area-inset-bottom) + 10px));
      height: calc(100svh - 54px);
      height: calc(100dvh - 54px);
    }

    .hasTagsView .fixed-header + .app-main {
      padding-bottom: max(17px, calc(constant(safe-area-inset-bottom) + 10px));
      padding-bottom: max(17px, calc(env(safe-area-inset-bottom) + 10px));
      height: calc(100svh - 92px);
      height: calc(100dvh - 92px);
    }
  }
}
</style>

<style lang="scss">
::-webkit-scrollbar {
  width: 6px;
  height: 6px;
}

::-webkit-scrollbar-track {
  background-color: #e8ebf0;
}

::-webkit-scrollbar-thumb {
  background-color: #c8ced8;
  border-radius: 3px;
}
</style>
