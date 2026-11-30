<script setup lang="ts">
/**
 * 1:1 复刻原 Vben Admin 5 锁屏遮罩（时钟翻页视图 + 点击解锁 + 返回登录）。
 * 解锁使用当前账号的登录密码，经与登录页相同的验证码与加密路径校验；
 * 明文仅在输入框中短暂存在，提交时立即清空，不进入 Pinia 或浏览器存储。
 */
import type { InputInstance } from 'element-plus';

import { LockKeyhole, LogOut } from '@lucide/vue';
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import CaptchaVerify from '@/components/CaptchaVerify.vue';
import { getAppConfig } from '@/config/app';
import { FIELD_LIMITS } from '@/constants/validation';

defineProps<{
  avatar?: string;
  username: string;
}>();

const emit = defineEmits<{
  /** done(error) settles the attempt; an error message keeps the lock and allows a retry. */
  (
    e: 'unlock',
    password: string,
    captchaVerification: string | undefined,
    done: (error?: string) => void,
  ): void;
  (e: 'logout'): void;
}>();

/** Must stay above the overlay's z-[2500]. */
const CAPTCHA_Z_INDEX = 3000;
const { captchaEnabled } = getAppConfig();

const now = ref(new Date());
const showUnlockForm = ref(false);
const unlockPassword = ref('');
const submitting = ref(false);
const errorText = ref('');
const rootRef = ref<HTMLElement | null>(null);
const triggerRef = ref<HTMLButtonElement | null>(null);
const passwordInputRef = ref<InputInstance | null>(null);
const captchaRef = ref<InstanceType<typeof CaptchaVerify> | null>(null);
let clockTimer: ReturnType<typeof setInterval> | null = null;

const hourText = computed(() => String(now.value.getHours()).padStart(2, '0'));
const minuteText = computed(() => String(now.value.getMinutes()).padStart(2, '0'));
const dateText = computed(() => {
  const d = now.value;
  const weekDays = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'];
  return `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日 ${weekDays[d.getDay()]}`;
});

function focusPrimary() {
  if (showUnlockForm.value && passwordInputRef.value) {
    passwordInputRef.value.focus();
  } else {
    triggerRef.value?.focus();
  }
}

watch(showUnlockForm, (visible) => {
  if (!visible) {
    unlockPassword.value = '';
    errorText.value = '';
  }
});

function handleSubmitUnlock() {
  if (submitting.value) return;
  if (!unlockPassword.value) {
    errorText.value = '请输入当前账号的登录密码';
    focusPrimary();
    return;
  }
  errorText.value = '';
  if (captchaEnabled) {
    captchaRef.value?.show();
    return;
  }
  submitUnlock();
}

function submitUnlock(captchaVerification?: string) {
  if (submitting.value) return;
  const password = unlockPassword.value;
  // Drop the plaintext from component state before the request starts.
  unlockPassword.value = '';
  if (!password) return;
  submitting.value = true;
  emit('unlock', password, captchaVerification, (error) => {
    submitting.value = false;
    if (error) {
      errorText.value = error;
      void nextTick(focusPrimary);
    } else {
      errorText.value = '';
      showUnlockForm.value = false;
    }
  });
}

function handleCaptchaSuccess({ captchaVerification }: { captchaVerification: string }) {
  submitUnlock(captchaVerification);
}

/** Keeps keyboard focus inside the lock (or the captcha dialog opened from it). */
function handleFocusIn(event: FocusEvent) {
  const target = event.target;
  if (!(target instanceof Element) || !rootRef.value) return;
  if (rootRef.value.contains(target) || target.closest('.bf-captcha-overlay')) return;
  focusPrimary();
}

onMounted(() => {
  clockTimer = setInterval(() => {
    now.value = new Date();
  }, 1000);
  document.addEventListener('focusin', handleFocusIn);
  if (document.activeElement instanceof HTMLElement && !rootRef.value?.contains(document.activeElement)) {
    document.activeElement.blur();
  }
  void nextTick(focusPrimary);
});

onBeforeUnmount(() => {
  document.removeEventListener('focusin', handleFocusIn);
  unlockPassword.value = '';
  if (clockTimer) {
    clearInterval(clockTimer);
    clockTimer = null;
  }
});
</script>

<template>
  <div
    ref="rootRef"
    role="dialog"
    aria-modal="true"
    aria-labelledby="bf-lock-title"
    class="fixed inset-0 z-[2500] flex flex-col items-center justify-between bg-white/92 px-6 py-10 backdrop-blur-md select-none"
  >
    <h2 id="bf-lock-title" class="sr-only">屏幕已锁定</h2>

    <!-- 顶部解锁触发按钮 -->
    <div class="flex flex-col items-center">
      <button
        ref="triggerRef"
        type="button"
        class="group flex cursor-pointer flex-col items-center gap-1.5 text-[#334155] transition hover:text-[#006be6]"
        :aria-expanded="showUnlockForm"
        @click="showUnlockForm = !showUnlockForm"
      >
        <div
          class="flex h-10 w-10 items-center justify-center rounded-full bg-[#f4f4f5] transition group-hover:scale-105 group-hover:bg-[#e6f0fc]"
        >
          <LockKeyhole class="h-5 w-5" :stroke-width="1.75" aria-hidden="true" />
        </div>
        <span class="text-xs font-medium">
          {{ showUnlockForm ? '返回时钟' : '点击解锁' }}
        </span>
      </button>
    </div>

    <!-- 中央区域：时钟或解锁表单 -->
    <transition name="bf-fade-slide" mode="out-in" @after-enter="focusPrimary">
      <div
        v-if="!showUnlockForm"
        key="clock"
        class="flex cursor-pointer flex-col items-center"
        @click="showUnlockForm = true"
      >
        <div class="flex items-center gap-5 sm:gap-8" aria-hidden="true">
          <div
            class="flex h-40 w-40 items-center justify-center rounded-3xl border border-[#e4e4e7] bg-[#f4f4f5] text-7xl font-bold tracking-tight text-[#18181b] shadow-sm sm:h-52 sm:w-52 sm:text-8xl"
          >
            {{ hourText }}
          </div>
          <span class="text-5xl font-bold text-[#a1a1aa]">:</span>
          <div
            class="flex h-40 w-40 items-center justify-center rounded-3xl border border-[#e4e4e7] bg-[#f4f4f5] text-7xl font-bold tracking-tight text-[#18181b] shadow-sm sm:h-52 sm:w-52 sm:text-8xl"
          >
            {{ minuteText }}
          </div>
        </div>
        <div class="mt-8 text-lg font-medium text-[#64748b]">
          {{ dateText }}
        </div>
      </div>

      <div
        v-else
        key="unlock"
        role="group"
        aria-label="解锁屏幕"
        class="flex w-full max-w-[320px] flex-col items-center"
      >
        <el-avatar
          :size="76"
          :src="avatar || undefined"
          class="enter-x mb-4 !bg-[#006be6] text-2xl font-semibold text-white shadow-md"
        >
          {{ (username || 'A').slice(0, 1).toUpperCase() }}
        </el-avatar>
        <div class="enter-x mb-5 text-lg font-semibold text-[#18181b]">
          {{ username }}
        </div>
        <el-input
          ref="passwordInputRef"
          v-model="unlockPassword"
          type="password"
          show-password
          size="large"
          :maxlength="FIELD_LIMITS.PASSWORD_MAX"
          :disabled="submitting"
          placeholder="请输入登录密码"
          aria-label="当前账号登录密码"
          autocomplete="current-password"
          class="enter-x mb-3 w-full"
          @keyup.enter="handleSubmitUnlock"
        />
        <div
          v-if="errorText"
          role="alert"
          class="enter-x -mt-1 mb-3 w-full text-xs text-[#ef4444]"
        >
          {{ errorText }}
        </div>
        <el-button
          type="primary"
          size="large"
          class="enter-x w-full"
          :loading="submitting"
          @click="handleSubmitUnlock"
        >
          进入系统
        </el-button>
        <div class="enter-x mt-4 flex w-full items-center justify-between text-xs text-[#64748b]">
          <button
            type="button"
            class="cursor-pointer transition hover:text-[#18181b]"
            @click="showUnlockForm = false"
          >
            返回时钟
          </button>
          <button
            type="button"
            class="inline-flex cursor-pointer items-center gap-1 transition hover:text-[#ef4444]"
            aria-label="退出当前账号并返回登录页"
            @click="emit('logout')"
          >
            <LogOut class="h-3.5 w-3.5" :stroke-width="1.75" aria-hidden="true" />
            返回登录
          </button>
        </div>
      </div>
    </transition>

    <div class="text-xs text-[#94a3b8]">
      {{ dateText }}
    </div>

    <CaptchaVerify ref="captchaRef" :z-index="CAPTCHA_Z_INDEX" @success="handleCaptchaSuccess" />
  </div>
</template>
