<!-- 登录页（2026-12-22 重做版式，骨架照 gvdata 登录页）：左上品牌、右上要点、左下标语 + 图谱纹样、
     右侧登录卡竖直居中。之前是若依出厂版换了底色——没有品牌图标、标题显示仓库名、页脚是若依的版权行。
     有意的偏离：gvdata 是标语压在插画上；这里的纹样是节点和线条，压在文字下会乱，所以标语放在纹样
     正上方——两者按构造不可能重叠（走查用坐标钉住）。
     登录逻辑是若依原样（userStore.login → 跳 redirect 或 /；记住密码走 30 天 cookie），这次只改版式。
     文案经词典上屏（S.login.*）。没有副标题、没有页脚、没有提示文字。 -->
<template>
  <div class="login-viewport" data-testid="login-page">
    <header class="brand" data-testid="login-brand">
      <img :src="branding.logo" class="brand-logo" alt="" />
      <span class="brand-name">{{ branding.name }}</span>
    </header>

    <div class="values" data-testid="login-values">
      <template v-for="(w, i) in valueWords" :key="w">
        <span v-if="i > 0" class="v-sep">|</span>
        <span class="v-word">{{ w }}</span>
      </template>
    </div>

    <div class="stage">
      <div class="slogan" data-testid="login-slogan">
        <i class="bar"></i>
        <p class="line dark">{{ S.login.sloganLine1 }}</p>
        <p class="line blue">{{ S.login.sloganLine2 }}</p>
        <p class="tags">{{ S.login.sloganTags }}</p>
        <p class="caps">{{ S.login.sloganCaps }}</p>
      </div>
      <LoginGraph class="graph" />
    </div>

    <el-form
      ref="loginRef"
      :model="loginForm"
      :rules="loginRules"
      class="login-card"
      data-testid="login-card"
    >
      <h1 class="title">{{ S.login.signIn }}</h1>
      <el-form-item prop="username">
        <el-input
          v-model="loginForm.username"
          type="text"
          size="large"
          auto-complete="off"
          :placeholder="S.login.username"
          data-testid="login-username"
        >
          <template #prefix><Icon icon="lucide:user-round" width="15" height="15" /></template>
        </el-input>
      </el-form-item>
      <el-form-item prop="password">
        <el-input
          v-model="loginForm.password"
          type="password"
          size="large"
          auto-complete="off"
          show-password
          :placeholder="S.login.password"
          data-testid="login-password"
          @keyup.enter="handleLogin"
        >
          <template #prefix><Icon icon="lucide:lock" width="15" height="15" /></template>
        </el-input>
      </el-form-item>
      <el-checkbox v-model="loginForm.rememberMe" class="remember" data-testid="login-remember">
        {{ S.login.remember }}
      </el-checkbox>
      <el-form-item class="submit-item">
        <el-button
          :loading="loading"
          size="large"
          type="primary"
          class="login-btn"
          data-testid="login-submit"
          @click.prevent="handleLogin"
        >
          {{ loading ? S.login.signingIn : S.login.signIn }}
        </el-button>
      </el-form-item>
    </el-form>
  </div>
</template>

<script setup lang="ts">
import { ref, watch } from "vue"
import { useRoute, useRouter } from "vue-router"
import Cookies from "js-cookie"
import { Icon } from "@iconify/vue/dist/offline"
import { encrypt, decrypt } from "@/utils/jsencrypt"
import useUserStore from "@/store/modules/user"
import type { LoginForm } from "@/types/api/login"
import { S } from "@/i18n"
import { useBrandingStoreHook } from "@/store/knowledge/modules/branding"
import { LoginGraph } from "./login-graph"

const branding = useBrandingStoreHook()
const userStore = useUserStore()
const route = useRoute()
const router = useRouter()
// 表单实例的类型照 HeaderNotice 的写法（这个版本的 vue-tsc 在 .vue 里认不出 element-plus 的具名类型）
const loginRef = ref<InstanceType<typeof import("element-plus")["ElForm"]>>()

/** 右上的三组要点（词典里用竖线隔开） */
const valueWords = S.login.valueWords.split("|")

// 不预填账号密码（2026-12-10 用户走查：若依出厂值在这里写死 admin / admin123，
// 打开登录页就能看到）。勾了「记住密码」的账号由 getCookie() 从 cookie 回填。
const loginForm = ref<LoginForm>({
  username: "",
  password: "",
  rememberMe: false
})

const loginRules = {
  username: [{ required: true, trigger: "blur", message: S.login.usernameRequired }],
  password: [{ required: true, trigger: "blur", message: S.login.passwordRequired }]
}

const loading = ref(false)
const redirect = ref<string | undefined>(undefined)

watch(route, (newRoute: any) => {
    redirect.value = (newRoute.query && newRoute.query.redirect) as string | undefined
}, { immediate: true })

function handleLogin(): void {
  loginRef.value?.validate((valid: boolean) => {
    if (valid) {
      loading.value = true
      // 勾选了需要记住密码设置在 cookie 中设置记住用户名和密码
      if (loginForm.value.rememberMe) {
        Cookies.set("username", loginForm.value.username, { expires: 30 })
        Cookies.set("password", String(encrypt(loginForm.value.password)), { expires: 30 })
        Cookies.set("rememberMe", String(loginForm.value.rememberMe), { expires: 30 })
      } else {
        // 否则移除
        Cookies.remove("username")
        Cookies.remove("password")
        Cookies.remove("rememberMe")
      }
      // 调用action的登录方法
      userStore.login(loginForm.value).then(() => {
        const query = route.query
        const otherQueryParams = Object.keys(query).reduce((acc: Record<string, any>, cur) => {
          if (cur !== "redirect") {
            acc[cur] = query[cur]
          }
          return acc
        }, {})
        router.push({ path: redirect.value || "/", query: otherQueryParams })
      }).catch(() => {
        loading.value = false
      })
    }
  })
}

function getCookie(): void {
  const username = Cookies.get("username")
  const password = Cookies.get("password")
  const rememberMe = Cookies.get("rememberMe")
  loginForm.value = {
    username: username === undefined ? loginForm.value.username : username,
    password: password === undefined ? loginForm.value.password : decrypt(password),
    rememberMe: rememberMe === undefined ? false : Boolean(rememberMe)
  }
}

getCookie()
</script>

<style lang="scss" scoped>
/* 登录页自有的画布色：取自 gvdata 登录页（它的登录页也是自己写死的这一套），不属于设计令牌。
   令牌够用的地方（主色、墨色、卡面）仍然走令牌。深色那套在 html.dark 下另给。 */
.login-viewport {
  --lg-name: #172746; /* 品牌名 */
  --lg-muted: #7d8fb2; /* 标语下面的要点行 */
  --lg-faint: #9fb0cd; /* 英文小字行 */
  --lg-value: #5e7090; /* 右上要点 */
  --lg-sep: #c3d2e8; /* 右上要点的分隔线 */
  --lg-canvas: linear-gradient(96deg, #ebf4fd 0%, #f2f8fe 48%, #f5fafe 100%);
  --lg-card-shadow: 0 26px 70px rgb(35 80 160 / 12%);
  --lg-btn-shadow: 0 5px 12px rgb(50 120 232 / 22%);
  --lg-edge: #c4d7f2;
  --lg-edge-flow: #8fb8f6;
  --lg-node-stroke: var(--el-bg-color);
  --lg-a: #60a5fa;
  --lg-b: #93c5fd;
  --lg-g: #22c55e;

  position: fixed;
  inset: 0;
  overflow: hidden;
  background: var(--lg-canvas);
  font-family: var(--el-font-family);
  user-select: none;
}

html.dark .login-viewport {
  --lg-name: var(--color-ink);
  --lg-muted: #8ea0c4;
  --lg-faint: #6f82a5;
  --lg-value: #9aa9c4;
  --lg-sep: #3a4a66;
  --lg-canvas: linear-gradient(96deg, #0f1726 0%, #151b26 48%, #171d28 100%);
  --lg-card-shadow: 0 26px 70px rgb(0 0 0 / 55%);
  --lg-btn-shadow: 0 5px 12px rgb(37 99 235 / 30%);
  --lg-edge: rgb(96 165 250 / 30%);
  --lg-edge-flow: rgb(96 165 250 / 60%);
}

.brand {
  position: absolute;
  left: 48px;
  top: 38px;
  display: flex;
  align-items: center;
  gap: 12px;

  .brand-logo {
    width: 38px;
    height: 38px;
  }
  .brand-name {
    font-size: 20px;
    font-weight: 700;
    color: var(--lg-name);
    letter-spacing: 1px;
  }
}

.values {
  position: absolute;
  right: 48px;
  top: 44px;
  display: flex;
  align-items: center;
  font-size: 14px;
  color: var(--lg-value);

  .v-sep {
    margin: 0 13px;
    color: var(--lg-sep);
    font-weight: 300;
  }
}

/* 左下：标语在上、纹样在下，整组贴着视口底边。宽度与登录卡之间留 48px */
.stage {
  position: absolute;
  left: 48px;
  bottom: 0;
  display: flex;
  width: calc(100vw - 632px);
  flex-direction: column;
  justify-content: flex-end;
}

.slogan {
  .bar {
    display: block;
    width: 44px;
    height: 5px;
    margin-bottom: 27px;
    border-radius: 3px;
    background: var(--color-primary);
  }
  .line {
    margin: 0;
    font-size: 46px;
    font-weight: 800;
    line-height: 1.2;
    letter-spacing: 2px;
    white-space: nowrap;

    &.dark {
      color: var(--lg-name);
    }
    &.blue {
      color: var(--color-primary);
    }
  }
  .tags {
    margin: 20px 0 0;
    font-size: 20px;
    color: var(--lg-muted);
    letter-spacing: 3px;
  }
  .caps {
    margin: 28px 0 0;
    font-size: 11px;
    color: var(--lg-faint);
    letter-spacing: 4px;
  }
}

html.dark .slogan .line.blue {
  color: var(--color-primary-text);
}

/* 图谱纹样：宽撑满左栏，高按画布比例 */
.graph {
  display: block;
  width: 100%;
  margin-top: 28px;
  aspect-ratio: 1000 / 280;
  pointer-events: none;

  :deep(.login-graph-edge) {
    stroke: var(--lg-edge);
    stroke-width: 1.6;
    stroke-linecap: round;

    &.is-faint {
      opacity: 0.5;
    }
    &.is-dashed {
      stroke-dasharray: 4 7;
    }
    &.is-flow {
      stroke: var(--lg-edge-flow);
      stroke-width: 1.8;
      stroke-dasharray: 5 11;
      animation: login-graph-flow 1.3s linear infinite;
    }
  }
  :deep(.login-graph-node) {
    stroke: var(--lg-node-stroke);

    &.is-hub {
      fill: var(--color-primary);
      stroke-width: 3;
    }
    &.is-a,
    &.is-b,
    &.is-g {
      stroke-width: 2.5;
    }
    &.is-a {
      fill: var(--lg-a);
    }
    &.is-b {
      fill: var(--lg-b);
    }
    &.is-g {
      fill: var(--lg-g);
    }
    &.is-dot {
      stroke-width: 0;
    }
  }
  :deep(.login-graph-core) {
    fill: #fff;
  }
  /* 枢纽上的脉冲环：从节点大小扩散到两倍多，同时淡出 */
  :deep(.login-graph-pulse) {
    fill: none;
    stroke: var(--color-primary);
    stroke-width: 1.5;
    transform-box: fill-box;
    transform-origin: center;
    animation: login-graph-pulse 3.2s ease-out infinite;
  }
}

@keyframes login-graph-flow {
  to {
    stroke-dashoffset: -16;
  }
}

@keyframes login-graph-pulse {
  from {
    opacity: 0.5;
    transform: scale(1);
  }
  to {
    opacity: 0;
    transform: scale(2.2);
  }
}

.login-card {
  position: absolute;
  top: 50%;
  right: 96px;
  box-sizing: border-box;
  width: 440px;
  padding: 34px 40px 32px;
  background: var(--el-bg-color);
  border-radius: 20px;
  box-shadow: var(--lg-card-shadow);
  transform: translateY(-50%);

  .title {
    margin: 0 0 28px;
    font-size: 22px;
    font-weight: 600;
    line-height: 1.3;
    color: var(--color-ink);
    letter-spacing: 0.3px;
  }
  :deep(.el-form-item) {
    margin-bottom: 16px;
  }
  :deep(.el-input__prefix-inner) {
    color: var(--color-ink-3);
  }
  .remember {
    --el-checkbox-text-color: var(--color-ink-2);
    --el-checkbox-font-size: 13px;

    margin: 2px 0 18px;
  }
  :deep(.el-form-item.submit-item) {
    margin-bottom: 0;
  }
  /* gvdata 登录按钮的做法：通栏、主色渐变、字距拉开 */
  .login-btn {
    width: 100%;
    height: 40px;
    border: none;
    border-radius: 8px;
    background: linear-gradient(105deg, var(--color-primary), var(--color-primary-hover));
    color: #fff;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: 4px;
    text-indent: 4px;
    box-shadow: var(--lg-btn-shadow);
    transition: filter 0.16s, transform 0.1s;

    &:hover {
      filter: brightness(1.05);
    }
    &:active {
      transform: translateY(1px);
    }
  }
}

@media (prefers-reduced-motion: reduce) {
  .graph :deep(.login-graph-pulse) {
    display: none;
  }
  .graph :deep(.login-graph-edge.is-flow) {
    animation: none;
  }
}

/* 窄屏（断点照 gvdata）：先收标语，再收纹样与要点、卡片居中 */
@media (max-width: 1279px) {
  .slogan {
    display: none;
  }
  .graph {
    margin-top: 0;
  }
}

@media (max-width: 1023px) {
  .stage,
  .values {
    display: none;
  }
  .brand {
    left: 32px;
  }
  .login-card {
    right: auto;
    left: 50%;
    transform: translate(-50%, -50%);
  }
}

@media (max-width: 560px) {
  .login-card {
    width: calc(100vw - 40px);
    padding: 28px 24px 26px;
  }
}
</style>
