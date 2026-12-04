<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, notify } from "../api";

const emit = defineEmits<{ (e: "open-post", postId: string): void; (e: "changed"): void }>();

type Item = {
  id: string;
  type: "like" | "comment_like" | "reply" | "mention";
  post_id: string | null;
  comment_id: string | null;
  actor_name: string;
  post_title: string | null;
  comment_body: string | null;
  read: boolean;
  created_at: string;
  group_size: number;
  group_ids: string[];
  group_actors: string[];
};

const TABS = [
  { key: "all", label: "全部" },
  { key: "like", label: "赞了你" },
  { key: "reply", label: "回复了你" },
  { key: "mention", label: "提到了你" },
];

const tab = ref("all");
const items = ref<Item[]>([]);
const loading = ref(false);
const failed = ref(false);
const marking = ref(false);

const TYPE_TEXT: Record<string, string> = {
  like: "赞了你的发布",
  comment_like: "赞了你的评论",
  reply: "回复了你",
  mention: "在评论里提到了你",
};

async function load() {
  loading.value = true;
  failed.value = false;
  try {
    const data = await api(`/notifications?type=${tab.value}&page=1`);
    items.value = data.items;
  } catch (error) {
    failed.value = true;
    items.value = [];
  } finally {
    loading.value = false;
  }
}

async function switchTab(key: string) {
  if (tab.value === key) return;
  tab.value = key;
  await load();
}

async function open(item: Item) {
  if (!item.read) {
    try {
      await api("/notifications/read", {
        method: "PUT",
        body: JSON.stringify({ ids: item.group_ids }),
      });
      item.group_ids.forEach((id) => {
        const row = items.value.find((entry) => entry.id === id);
        if (row) row.read = true;
      });
      emit("changed");
    } catch (error) {
      notify(error);
    }
  }
  if (item.post_id) emit("open-post", item.post_id);
}

async function readAll() {
  marking.value = true;
  try {
    await api("/notifications/read-all", { method: "PUT" });
    items.value.forEach((item) => (item.read = true));
    emit("changed");
  } catch (error) {
    notify(error);
  } finally {
    marking.value = false;
  }
}

function groupLabel(item: Item) {
  if (item.group_size <= 1) return item.actor_name;
  const names = item.group_actors.slice(0, 2).join("、");
  return `${names} 等 ${item.group_size} 人`;
}

onMounted(load);
defineExpose({ load });
</script>

<template>
  <section class="panel notification-panel">
    <header class="panel-head">
      <h1>互动通知</h1>
      <el-button size="small" :loading="marking" @click="readAll">全部标记已读</el-button>
    </header>

    <el-segmented v-model="tab" :options="TABS.map((entry) => ({ label: entry.label, value: entry.key }))"
      @change="switchTab" />

    <p v-if="failed" class="muted">
      通知加载失败。
      <el-button link type="primary" @click="load">重试</el-button>
    </p>
    <p v-else-if="!loading && !items.length" class="muted">暂无通知。</p>

    <ul class="notice-list">
      <li v-for="item in items" :key="item.id" class="notice" :class="{ unread: !item.read }"
        tabindex="0" role="button" @click="open(item)" @keydown.enter="open(item)">
        <span class="dot" aria-hidden="true">{{ item.read ? "" : "●" }}</span>
        <div class="notice-main">
          <p class="notice-line">
            <strong>{{ groupLabel(item) }}</strong>
            <span class="muted">{{ TYPE_TEXT[item.type] }}</span>
          </p>
          <p v-if="item.post_title" class="muted small notice-target">《{{ item.post_title }}》</p>
          <p v-if="item.comment_body" class="muted small notice-quote">
            {{ item.comment_body.slice(0, 60) }}{{ item.comment_body.length > 60 ? "…" : "" }}
          </p>
        </div>
        <time class="muted small" :datetime="item.created_at">
          {{ new Date(item.created_at).toLocaleString("zh-CN") }}
        </time>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.notification-panel { display: grid; gap: 12px; }
.panel-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.panel-head h1 { margin: 0; font-size: 18px; }
.notice-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 6px; }
.notice {
  display: flex; gap: 10px; align-items: flex-start;
  padding: 10px 12px; border-radius: 8px; cursor: pointer;
  background: var(--el-fill-color-lighter);
}
.notice.unread { background: var(--el-color-primary-light-9); }
.notice:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
.dot { color: var(--el-color-primary); width: 12px; flex: none; }
.notice-main { flex: 1; min-width: 0; }
.notice-line { margin: 0; display: flex; gap: 6px; flex-wrap: wrap; }
.notice-target, .notice-quote { margin: 2px 0 0; }
.small { font-size: 12px; }
</style>
