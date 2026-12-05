<script setup lang="ts">
import { onMounted, ref } from "vue";
import { ElMessage } from "element-plus";
import { api, notify, type ContactDetails } from "../api";

const details = ref<ContactDetails>({
  phone: "",
  wechat: "",
  qq: "",
  note: "",
});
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
  <section
    class="panel contact-settings"
    v-loading="loading"
    aria-labelledby="admin-contact-heading"
  >
    <h2 id="admin-contact-heading">公开联系方式</h2>
    <p class="muted">
      用户可以在 ML Chat
      的「管理员」会话中查看这些信息。清空下方三个号码即可隐藏公开联系信息。
    </p>
    <el-form
      v-if="ready"
      label-position="top"
      :disabled="loading"
      @submit.prevent="save"
    >
      <div class="contact-fields">
        <el-form-item label="手机号">
          <el-input
            v-model="details.phone"
            type="tel"
            aria-label="公开手机号"
            maxlength="32"
          />
        </el-form-item>
        <el-form-item label="微信号">
          <el-input
            v-model="details.wechat"
            aria-label="公开微信号"
            maxlength="40"
          />
        </el-form-item>
        <el-form-item label="QQ 号">
          <el-input
            v-model="details.qq"
            aria-label="公开 QQ 号"
            inputmode="numeric"
            maxlength="20"
          />
        </el-form-item>
      </div>
      <el-form-item label="联系说明">
        <el-input
          v-model="details.note"
          aria-label="联系说明"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
        />
      </el-form-item>
      <el-button type="primary" native-type="submit" :loading="loading"
        >保存公开联系方式</el-button
      >
    </el-form>
    <el-button v-else-if="!loading" @click="load">重新加载</el-button>
  </section>
</template>

<style scoped>
.contact-settings {
  min-height: 140px;
}
.contact-settings .el-form {
  max-width: 820px;
}
.contact-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(195px, 100%), 1fr));
  column-gap: 16px;
}
@media (max-width: 620px) {
  .contact-settings {
    padding: 16px;
  }
}
</style>
