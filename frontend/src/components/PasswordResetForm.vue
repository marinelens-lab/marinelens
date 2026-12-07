<script setup lang="ts">
import { reactive, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { notify, post } from "../api";
import EmailVerificationFields from "./EmailVerificationFields.vue";

const props = defineProps<{ boundEmail?: string }>();
const emit = defineEmits<{ back: []; completed: []; "busy-change": [busy: boolean] }>();
const fromProfile = props.boundEmail !== undefined;
const endpoints = fromProfile
  ? {
      code: "/auth/change-password/email-code",
      verify: "/auth/change-password/email-verify",
      reset: "/auth/change-password/with-email",
    }
  : {
      code: "/auth/password-reset-code",
      verify: "/auth/password-reset-verify",
      reset: "/auth/reset-password",
    };
const form = reactive({ email: props.boundEmail ?? "", code: "", password: "", confirmation: "" });
const verified = ref<{ email: string; token: string }>();
const submitting = ref(false);
watch(submitting, (busy) => emit("busy-change", busy), { flush: "sync" });

async function verifyEmail() {
  if (submitting.value) return;
  const email = form.email.trim();
  if (!email || !/^[0-9]{6}$/.test(form.code)) {
    ElMessage.warning("请输入绑定邮箱和 6 位验证码");
    return;
  }
  submitting.value = true;
  try {
    const result = await post(endpoints.verify, { email, code: form.code });
    verified.value = { email, token: result.reset_token };
    form.code = "";
  } catch (error) {
    notify(error);
  } finally {
    submitting.value = false;
  }
}

function verifyAgain() {
  verified.value = undefined;
  form.code = "";
  form.password = "";
  form.confirmation = "";
}

async function resetPassword() {
  const proof = verified.value;
  if (submitting.value || !proof) return;
  if (form.password.length < 8 || form.password.length > 128) {
    ElMessage.warning("新密码需 8–128 字");
    return;
  }
  if (form.password !== form.confirmation) {
    ElMessage.warning("两次输入的密码不一致");
    return;
  }

  submitting.value = true;
  try {
    await post(endpoints.reset, {
      email: proof.email,
      reset_token: proof.token,
      password: form.password,
    });
    ElMessage.success("密码已重置，请使用新密码登录");
    emit("completed");
  } catch (error) {
    notify(error);
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <el-form v-show="!verified" label-position="top" :disabled="submitting" @submit.prevent="verifyEmail">
    <EmailVerificationFields
      v-model:email="form.email"
      v-model:code="form.code"
      :code-endpoint="endpoints.code"
      email-label="绑定邮箱"
      :email-readonly="fromProfile"
      sent-message="如果该邮箱已绑定账号，稍后会收到验证码"
    />
    <el-button type="primary" class="full" native-type="submit" :loading="submitting">
      验证邮箱
    </el-button>
  </el-form>
  <el-form v-if="verified" label-position="top" :disabled="submitting" @submit.prevent="resetPassword">
    <el-form-item label="新密码" required>
      <el-input
        v-model="form.password"
        type="password"
        autocomplete="new-password"
        minlength="8"
        maxlength="128"
        placeholder="8–128 个字符"
        show-password
        required
      />
    </el-form-item>
    <el-form-item label="确认新密码" required>
      <el-input
        v-model="form.confirmation"
        type="password"
        autocomplete="new-password"
        maxlength="128"
        required
      />
    </el-form-item>
    <el-button type="primary" class="full" native-type="submit" :loading="submitting">
      {{ fromProfile ? "应用新密码" : "重置密码" }}
    </el-button>
  </el-form>
  <el-button v-if="verified" link class="auth-toggle" :disabled="submitting" @click="verifyAgain">
    重新验证邮箱
  </el-button>
  <el-button v-else link class="auth-toggle" :disabled="submitting" @click="emit('back')">
    {{ fromProfile ? "返回原密码验证" : "返回登录" }}
  </el-button>
</template>
