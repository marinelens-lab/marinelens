<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { api, notify } from "../api";

const props = defineProps<{
  codeEndpoint: string;
  emailLabel?: string;
  emailReadonly?: boolean;
  sentMessage?: string;
}>();
const email = defineModel<string>("email", { required: true });
const code = defineModel<string>("code", { required: true });
const emailTestMode = import.meta.env.DEV && import.meta.env.VITE_EMAIL_TEST_MODE === true;
const testCode = ref("");
const normalizedEmail = computed(() => {
  const address = email.value.trim();
  return /^[^\s@,]+@[^\s@,]+\.[^\s@,]+$/.test(address) ? address.toLowerCase() : "";
});
const sending = ref(false);
const now = ref(Date.now());
const resendAt = reactive(new Map<string, number>());
const secondsLeft = computed(() =>
  Math.max(0, Math.ceil(((resendAt.get(normalizedEmail.value) ?? 0) - now.value) / 1000)),
);
let countdown: ReturnType<typeof setInterval> | undefined;
let request: AbortController | undefined;

watch(normalizedEmail, () => {
  code.value = "";
  testCode.value = "";
});

function updateCountdown() {
  now.value = Date.now();
  for (const [address, deadline] of resendAt) {
    if (deadline <= now.value) resendAt.delete(address);
  }
  if (!resendAt.size) {
    clearInterval(countdown);
    countdown = undefined;
  }
}

async function sendCode() {
  const address = normalizedEmail.value;
  if (!address || sending.value || secondsLeft.value) return;
  const current = new AbortController();
  request = current;
  sending.value = true;
  testCode.value = "";
  try {
    const result = await api(props.codeEndpoint, {
      method: "POST",
      headers: emailTestMode ? { "X-Email-Test": "true" } : undefined,
      body: JSON.stringify({ email: address }),
      signal: current.signal,
    });
    if (current.signal.aborted) return;
    const sentAt = Date.now();
    resendAt.set(address, sentAt + result.retry_after_seconds * 1000);
    updateCountdown();
    countdown ??= setInterval(updateCountdown, 250);
    code.value = "";
    if (emailTestMode && typeof result.test_code === "string") {
      testCode.value = result.test_code;
    } else {
      ElMessage.success(props.sentMessage || "验证码已发送到邮箱");
    }
  } catch (error) {
    if (!current.signal.aborted) notify(error);
  } finally {
    request = undefined;
    sending.value = false;
  }
}

onBeforeUnmount(() => {
  request?.abort();
  clearInterval(countdown);
});
</script>

<template>
  <el-form-item :label="emailLabel || '邮箱'" required>
    <el-input
      v-model="email"
      type="email"
      autocomplete="email"
      maxlength="254"
      :disabled="sending"
      :readonly="emailReadonly"
      required
    />
  </el-form-item>
  <el-form-item label="邮箱验证码" required>
    <div class="email-code-line">
      <el-input
        v-model="code"
        inputmode="numeric"
        autocomplete="one-time-code"
        aria-label="邮箱验证码"
        maxlength="6"
        pattern="[0-9]{6}"
        placeholder="6 位验证码"
        required
      />
      <el-button
        type="primary"
        plain
        native-type="button"
        :loading="sending"
        :disabled="!normalizedEmail || secondsLeft > 0"
        @click="sendCode"
      >{{ secondsLeft ? `${secondsLeft} 秒后重发` : "获取验证码" }}</el-button>
    </div>
    <div v-if="testCode" class="email-code-preview" role="status">
      <span>模拟邮箱验证码</span>
      <strong>{{ testCode }}</strong>
    </div>
  </el-form-item>
</template>

<style scoped>
.email-code-line {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 116px;
  gap: 8px;
  width: 100%;
}
.email-code-line .el-button {
  height: auto;
  margin-left: 0;
  padding-inline: 8px;
}
.email-code-preview {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  margin-top: 8px;
  padding: 4px 12px;
  border-radius: 6px;
  color: var(--el-color-primary-dark-2);
  background: var(--el-color-primary-light-9);
}
.email-code-preview strong {
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.1em;
}
</style>
