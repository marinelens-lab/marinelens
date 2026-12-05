<script setup lang="ts">
import { onUnmounted, ref, watch } from "vue";
import { api, notify } from "../api";

const emit = defineEmits<{ (e: "open-post", postId: string): void; (e: "changed"): void }>();

type Item = {
  id: string;
  target: string;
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
  { value: "all", label: "全部" },
  { value: "like", label: "赞了你" },
  { value: "reply", label: "回复了你" },
  { value: "mention", label: "提到了你" },
];

const tab = ref("all");
const items = ref<Item[]>([]);
const page = ref(0);
const hasMore = ref(false);
const loading = ref(false);
const failedPage = ref<number | null>(null);
const marking = ref(false);
const opening = ref(false);
let generation = 0;
let active = true;

const TYPE_TEXT: Record<string, string> = {
  like: "赞了你的发布",
  comment_like: "赞了你的评论",
  reply: "回复了你",
  mention: "在评论里提到了你",
};

function groupKey(item: Item) {
  return `${item.type}:${item.target}`;
}

async function load(next = 1) {
  const request = ++generation;
  loading.value = true;
  failedPage.value = null;
  try {
    const query = new URLSearchParams({ type: tab.value, page: String(next) });
    const data: { items: Item[]; has_more: boolean } = await api(`/notifications?${query}`);
    if (request !== generation) return;
    const seen = new Set(items.value.map(groupKey));
    items.value = next === 1
      ? data.items
      : [...items.value, ...data.items.filter((item) => !seen.has(groupKey(item)))];
    page.value = next;
    hasMore.value = data.has_more;
  } catch {
    if (request === generation) failedPage.value = next;
  } finally {
    if (request === generation) loading.value = false;
  }
}

watch(tab, () => {
  items.value = [];
  page.value = 0;
  hasMore.value = false;
  void load();
}, { immediate: true });

async function open(item: Item) {
  if (opening.value || marking.value) return;
  opening.value = true;
  if (!item.read) {
    try {
      for (let offset = 0; active && offset < item.group_ids.length; offset += 200) {
        await api("/notifications/read", {
          method: "PUT",
          body: JSON.stringify({ ids: item.group_ids.slice(offset, offset + 200) }),
        });
      }
      item.read = true;
    } catch (error) {
      if (active) notify(error);
    } finally {
      if (active) emit("changed");
    }
  }
  opening.value = false;
  if (active && item.post_id) emit("open-post", item.post_id);
}

async function readAll() {
  if (loading.value || opening.value || marking.value) return;
  marking.value = true;
  try {
    await api("/notifications/read-all", { method: "PUT" });
    if (active) {
      items.value.forEach((item) => (item.read = true));
      emit("changed");
    }
  } catch (error) {
    if (active) notify(error);
  } finally {
    marking.value = false;
  }
}

function groupLabel(item: Item) {
  if (item.group_size <= 1) return item.actor_name;
  const names = item.group_actors.slice(0, 2).join("、");
  return `${names} 等 ${item.group_size} 人`;
}

onUnmounted(() => { active = false; generation++; });
</script>

<template>
  <section class="panel notification-panel">
    <header class="panel-head">
      <h1>互动通知</h1>
      <el-button size="small" :loading="marking" :disabled="loading || opening" @click="readAll">全部标记已读</el-button>
    </header>

    <el-segmented v-model="tab" :options="TABS" :disabled="opening || marking" aria-label="通知类型" />

    <p v-if="failedPage !== null" class="muted">
      通知加载失败。
      <el-button link type="primary" :disabled="opening || marking" @click="load(failedPage)">重试</el-button>
    </p>
    <p v-else-if="!loading && !items.length" class="muted">暂无通知。</p>

    <ul class="notice-list">
      <li v-for="item in items" :key="groupKey(item)" class="notice" :class="{ unread: !item.read }"
        tabindex="0" role="button" :aria-disabled="opening || marking"
        @click="open(item)" @keydown.enter.prevent="open(item)" @keydown.space.prevent="open(item)">
        <span class="dot" aria-hidden="true">{{ item.read ? "" : "●" }}</span>
        <div class="notice-main">
          <p class="notice-line">
            <strong>{{ groupLabel(item) }}</strong>
            <span class="muted">{{ TYPE_TEXT[item.type] }}</span>
          </p>
          <p v-if="item.post_title" class="muted small notice-target">《{{ item.post_title }}》</p>
          <p v-if="!item.post_id" class="muted small notice-target">原发布已不可查看</p>
          <p v-if="item.comment_body" class="muted small notice-quote">
            {{ item.comment_body.slice(0, 60) }}{{ item.comment_body.length > 60 ? "…" : "" }}
          </p>
        </div>
        <time class="muted small" :datetime="item.created_at">
          {{ new Date(item.created_at).toLocaleString("zh-CN") }}
        </time>
      </li>
    </ul>
    <el-button v-if="hasMore && failedPage === null" class="load-more" :loading="loading"
      :disabled="opening || marking" @click="load(page + 1)">加载更多</el-button>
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
.load-more { justify-self: center; }
.small { font-size: 12px; }
</style>
