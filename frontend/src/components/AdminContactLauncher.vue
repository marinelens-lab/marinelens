<script setup lang="ts">
import { ref } from "vue";
import { ElMessage } from "element-plus";
import { api, notify, type ContactDetails } from "../api";

type Contact = ContactDetails & { id: string; name: string };
const open = ref(false);
const loading = ref(false);
const failed = ref(false);
const contacts = ref<Contact[]>([]);
const channels = [
  { key: "phone", label: "手机号" },
  { key: "wechat", label: "微信号" },
  { key: "qq", label: "QQ 号" },
] as const;
defineProps<{ isAdmin: boolean }>();
const emit = defineEmits<{ "open-settings": [] }>();

async function showContacts() {
  open.value = true;
  if (loading.value) return;
  loading.value = true;
  failed.value = false;
  try {
    contacts.value = await api("/contact/admins");
  } catch (error) {
    failed.value = true;
    notify(error);
  } finally {
    loading.value = false;
  }
}

async function copy(value: string) {
  try {
    await navigator.clipboard.writeText(value);
    ElMessage.success("已复制");
  } catch {
    ElMessage.info("可选中号码手动复制");
  }
}
</script>

<template>
  <button class="contact-launcher" type="button" aria-label="联系管理员" title="联系管理员" @click="showContacts">
    <span class="contact-glyph" aria-hidden="true"><i></i><i></i><i></i></span>
  </button>
  <el-dialog v-model="open" title="联系管理员" width="min(440px, 94vw)">
    <p v-if="loading" class="muted">正在加载联系方式…</p>
    <el-button v-else-if="failed" @click="showContacts">重新加载</el-button>
    <p v-else-if="!contacts.length" class="muted">管理员尚未填写公开联系方式。</p>
    <article v-for="contact in loading || failed ? [] : contacts" :key="contact.id" class="contact-card">
      <header>
        <span class="avatar" aria-hidden="true">{{ Array.from(contact.name)[0]?.toUpperCase() }}</span>
        <strong>{{ contact.name }}</strong>
        <el-tag size="small" type="info">管理员</el-tag>
      </header>
      <p v-if="contact.note" class="contact-note">{{ contact.note }}</p>
      <dl>
        <template v-for="channel in channels" :key="channel.key">
          <div v-if="contact[channel.key]" class="contact-line">
            <dt>{{ channel.label }}</dt>
            <dd>{{ contact[channel.key] }}</dd>
            <el-button link type="primary" :aria-label="`复制${channel.label}`" @click="copy(contact[channel.key])">复制</el-button>
          </div>
        </template>
      </dl>
    </article>
    <template v-if="isAdmin" #footer>
      <el-button @click="open = false; emit('open-settings')">编辑公开联系方式</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.contact-launcher {
  position: fixed;
  right: clamp(14px, 2.5vw, 32px);
  bottom: clamp(14px, 2.5vw, 32px);
  z-index: 40;
  display: grid;
  place-items: center;
  width: 54px;
  height: 54px;
  color: #fff;
  background: #224b67;
  border: 0;
  border-radius: 50%;
  box-shadow: 0 5px 16px #15394b36;
  cursor: pointer;
}
.contact-launcher:hover { background: #16354c; }
.contact-launcher:focus-visible { outline: 2px solid #224b67; outline-offset: 3px; }
.contact-glyph {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  width: 25px;
  height: 18px;
  border-radius: 9px;
  background: #fff;
}
.contact-glyph::after {
  position: absolute;
  content: "";
  left: 4px;
  bottom: -4px;
  border: 4px solid transparent;
  border-left-color: #fff;
}
.contact-glyph i { width: 3px; height: 3px; border-radius: 50%; background: #224b67; }
.contact-card { padding: 14px; margin-top: 8px; border: 1px solid #e1ebef; border-radius: 10px; }
.contact-card header { display: flex; gap: 9px; align-items: center; }
.contact-card strong, .contact-note, .contact-line dd { overflow-wrap: anywhere; }
.contact-note { white-space: pre-wrap; }
.contact-card dl { margin: 8px 0 0; }
.contact-line {
  display: grid;
  grid-template-columns: 58px minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px;
  padding: 8px 0;
  border-top: 1px solid #eff3f4;
}
.contact-line dt { color: #57707c; }
.contact-line dd { margin: 0; }
</style>
