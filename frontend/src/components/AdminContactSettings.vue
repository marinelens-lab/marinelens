<script setup lang="ts">
import { onMounted, ref } from "vue";
import { ElMessage } from "element-plus";
import { api, notify, type ContactDetails } from "../api";

const details = ref<ContactDetails>({ phone: "", wechat: "", qq: "", note: "" });
const loading = ref(true);
const ready = ref(false);

async function load() {
  loading.value = true;
  try {
    details.value = await api("/admin/contact");
    ready.value = true;
  } catch (error) {
    notify(error);
  } finally {
    loading.value = false;
  }
}

async function save() {
  if (!ready.value || loading.value) return;
  loading.value = true;
  try {
    details.value = await api("/admin/contact", {
      method: "PUT",
      body: JSON.stringify(details.value),
    });
    ElMessage.success("公开联系方式已更新");
  } catch (error) {
    notify(error);
  } finally {
    loading.value = false;
  }
}

onMounted(load);
</script>

<template>
  <div class="contact-settings" v-loading="loading">
    <p class="muted">这里填写的联系方式会显示在已登录用户的管理员联系卡上。清空三个联系方式可隐藏联系卡。</p>
    <el-form v-if="ready" label-position="top" :disabled="loading" @submit.prevent="save">
      <el-form-item label="公开手机号">
        <el-input v-model="details.phone" type="tel" aria-label="公开手机号" maxlength="32" />
      </el-form-item>
      <el-form-item label="公开微信号">
        <el-input v-model="details.wechat" aria-label="公开微信号" maxlength="40" />
      </el-form-item>
      <el-form-item label="公开 QQ 号">
        <el-input v-model="details.qq" aria-label="公开 QQ 号" inputmode="numeric" maxlength="20" />
      </el-form-item>
      <el-form-item label="联系说明">
        <el-input v-model="details.note" aria-label="联系说明" type="textarea" maxlength="200" />
      </el-form-item>
      <el-button type="primary" native-type="submit" :loading="loading">保存公开联系方式</el-button>
    </el-form>
    <el-button v-else-if="!loading" @click="load">重新加载</el-button>
  </div>
</template>

<style scoped>
.contact-settings {
  max-width: 560px;
  min-height: 100px;
}
</style>
