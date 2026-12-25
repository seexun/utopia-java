<!-- 系统信息（系统管理 → 系统信息，V0128）：全站一份的系统名称与 logo。
     真源是站点品牌 store（启动时取的那一份）：这里改成功就直接写回它——侧栏、登录页、
     浏览器标签页的标题与图标立刻换，不用刷新。
     两样各管各的：名称一行（输入框 + 保存），logo 一行（现在的图 + 选择图片 + 保存），
     与部署页同一副「按一下才算数」的骨架。
     上传的要求（SVG 或 PNG、200 KB 以内、SVG 不能带脚本外链）不写成常驻提示：
     选了不合规的图才在那一行下面说一句。 -->
<script setup lang="ts">
import { ref, computed, onBeforeUnmount } from "vue";
import { S } from "@/i18n";
import { toast } from "@/domain/toast";
import { saveBranding } from "@/api/knowledge/branding";
import { useBrandingStoreHook } from "@/store/knowledge/modules/branding";

/** 与服务端同一个上限（ImageLogos.MAX_BYTES）：超的在浏览器里就拦下，不白传一遍 */
const LOGO_MAX_BYTES = 200 * 1024;

const branding = useBrandingStoreHook();

// ---- 名称 ----
const name = ref<string | null>(null);
const shownName = computed(() => name.value ?? branding.name);
const nameDirty = computed(
  () => name.value !== null && name.value !== branding.name && name.value.trim() !== ""
);
const savingName = ref(false);
const nameError = ref("");

async function saveName() {
  if (!nameDirty.value || savingName.value) return;
  savingName.value = true;
  nameError.value = "";
  try {
    branding.set(await saveBranding(name.value!.trim()));
    name.value = null;
    toast.success(S.toast.saved);
  } catch (e) {
    nameError.value = (e as Error).message;
  } finally {
    savingName.value = false;
  }
}

// ---- logo ----
const fileInput = ref<HTMLInputElement | null>(null);
const picked = ref<{ file: File; preview: string } | null>(null);
const savingLogo = ref(false);
const logoError = ref("");

function releasePreview() {
  if (picked.value) URL.revokeObjectURL(picked.value.preview);
}

function onPick(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  // 先清掉选择：再选同一个文件也要触发 change
  input.value = "";
  logoError.value = "";
  if (!file) return;
  const isSvg = file.type === "image/svg+xml" || /\.svg$/i.test(file.name);
  const isPng = file.type === "image/png" || /\.png$/i.test(file.name);
  if (!isSvg && !isPng) {
    logoError.value = S.err.branding_logo_type;
    return;
  }
  if (file.size > LOGO_MAX_BYTES) {
    logoError.value = S.err.branding_logo_too_large;
    return;
  }
  releasePreview();
  picked.value = { file, preview: URL.createObjectURL(file) };
}

async function saveLogo() {
  if (!picked.value || savingLogo.value) return;
  savingLogo.value = true;
  logoError.value = "";
  try {
    // 只换图：名称按现在的原样带上（接口要 name 必填）
    branding.set(await saveBranding(branding.name, picked.value.file));
    releasePreview();
    picked.value = null;
    toast.success(S.toast.saved);
  } catch (e) {
    logoError.value = (e as Error).message;
  } finally {
    savingLogo.value = false;
  }
}

onBeforeUnmount(releasePreview);
</script>

<template>
  <div class="space-y-4">
    <!-- 系统名称 -->
    <div class="rounded-card border border-line bg-card">
      <div class="flex-bc gap-3 px-5 py-4" data-testid="branding-name-row">
        <div class="min-w-0 text-card-title font-semibold text-ink">
          {{ S.settings.branding.name }}
        </div>
        <div class="flex shrink-0 items-center gap-3">
          <el-input
            :model-value="shownName"
            maxlength="40"
            style="width: 16rem"
            data-testid="branding-name-input"
            @update:model-value="(v: string) => (name = v)"
            @keyup.enter="saveName"
          />
          <el-button
            type="primary"
            :disabled="!nameDirty || savingName"
            data-testid="branding-name-save"
            @click="saveName"
          >
            {{ S.settings.branding.save }}
          </el-button>
        </div>
      </div>
      <p v-if="nameError" class="border-t border-line px-5 py-2 text-sub text-danger" data-testid="branding-name-error">
        {{ nameError }}
      </p>
    </div>

    <!-- logo -->
    <div class="rounded-card border border-line bg-card">
      <div class="flex-bc gap-3 px-5 py-4" data-testid="branding-logo-row">
        <div class="min-w-0 text-card-title font-semibold text-ink">
          {{ S.settings.branding.logo }}
        </div>
        <div class="flex shrink-0 items-center gap-3">
          <img
            :src="picked?.preview ?? branding.logo"
            alt=""
            class="h-10 w-10 rounded-ctl border border-line bg-fill object-contain p-1"
            data-testid="branding-logo-preview"
          />
          <el-button data-testid="branding-logo-choose" @click="fileInput?.click()">
            {{ S.settings.branding.chooseImage }}
          </el-button>
          <el-button
            type="primary"
            :disabled="!picked || savingLogo"
            data-testid="branding-logo-save"
            @click="saveLogo"
          >
            {{ S.settings.branding.save }}
          </el-button>
          <input
            ref="fileInput"
            type="file"
            accept=".svg,.png,image/svg+xml,image/png"
            class="hidden"
            data-testid="branding-logo-file"
            @change="onPick"
          />
        </div>
      </div>
      <p v-if="logoError" class="border-t border-line px-5 py-2 text-sub text-danger" data-testid="branding-logo-error">
        {{ logoError }}
      </p>
    </div>
  </div>
</template>
