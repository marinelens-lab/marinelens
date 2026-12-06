<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { api } from "../api";
import ProtectedImage from "./ProtectedImage.vue";

const props = defineProps<{
  kind: "published" | "favorites" | "liked";
  userId?: string;
  postKind?: "all" | "moment" | "blog";
}>();
const emit = defineEmits<{ "open-post": [postId: string] }>();
const emptyMessages = {
  published: { all: "暂无发布。", moment: "暂无动态。", blog: "暂无博客。" }[props.postKind ?? "all"],
  favorites: "暂无收藏的帖子。",
  liked: "暂无点赞的帖子。",
};

type ActivityPost = {
  id: string;
  kind: "moment" | "blog";
  title: string;
  body: string;
  author_name: string;
  created_at: string;
  like_count: number;
  comment_count: number;
  favorite_count: number;
  view_count: number;
  image_ids?: string[];
};
type ActivityPage = { items: ActivityPost[]; has_more: boolean };

const posts = ref<ActivityPost[]>([]);
const page = ref(0);
const hasMore = ref(false);
const loading = ref(false);
const errorMessage = ref("");
const controller = new AbortController();

async function loadNext() {
  if (loading.value || (page.value > 0 && !hasMore.value)) return;
  const nextPage = page.value + 1;
  const query = new URLSearchParams({ page: String(nextPage) });
  let endpoint = `/community/me/${props.kind}`;
  if (props.kind === "published") {
    if (!props.userId) return;
    endpoint = `/community/users/${encodeURIComponent(props.userId)}/posts`;
    query.set("kind", props.postKind ?? "all");
  }
  loading.value = true;
  errorMessage.value = "";
  try {
    const result: ActivityPage = await api(`${endpoint}?${query}`, { signal: controller.signal });
    if (controller.signal.aborted) return;
    const loadedIds = new Set(posts.value.map((post) => post.id));
    posts.value.push(...result.items.filter((post) => !loadedIds.has(post.id)));
    hasMore.value = result.has_more;
    page.value = nextPage;
  } catch (error) {
    if (!controller.signal.aborted)
      errorMessage.value = error instanceof Error ? error.message : "帖子加载失败";
  } finally {
    loading.value = false;
  }
}

onMounted(loadNext);
onBeforeUnmount(() => controller.abort());
</script>

<template>
  <div :aria-busy="loading">
    <p v-if="loading && !posts.length" class="muted" role="status">正在加载帖子…</p>
    <p v-else-if="page && !posts.length" class="muted">{{ emptyMessages[kind] }}</p>
    <ul v-if="posts.length" class="activity-feed">
      <li v-for="post in posts" :key="post.id" class="activity-post" :class="{ 'has-cover': post.image_ids?.[0] }">
        <div v-if="post.image_ids?.[0]" class="activity-cover">
          <ProtectedImage :path="`/community/images/${encodeURIComponent(post.image_ids[0])}`" alt="发布配图" />
        </div>
        <div class="activity-copy">
          <header class="activity-meta muted small">
            <el-tag type="info" size="small">{{ post.kind === "blog" ? "博客" : "动态" }}</el-tag>
            <span v-if="kind !== 'published'">{{ post.author_name }}</span>
            <time :datetime="post.created_at">{{ new Date(post.created_at).toLocaleString("zh-CN") }}</time>
          </header>
          <h3 v-if="post.title">
            <button type="button" class="activity-title" @click="emit('open-post', post.id)">{{ post.title }}</button>
          </h3>
          <p v-if="post.body" class="activity-excerpt">{{ post.body }}</p>
          <footer class="activity-meta">
            <span class="muted small">
              {{ post.view_count }} 阅读 · {{ post.like_count }} 赞 · {{ post.comment_count }} 评论 · {{ post.favorite_count }} 收藏
            </span>
            <el-button v-if="!post.title || kind !== 'published'" link type="primary"
              :aria-label="`查看原帖 ${post.title || post.author_name}`" @click="emit('open-post', post.id)">查看原帖</el-button>
          </footer>
        </div>
      </li>
    </ul>
    <div v-if="errorMessage" class="activity-controls">
      <p class="muted" role="status">{{ errorMessage }}</p>
      <el-button size="small" @click="loadNext">重试</el-button>
    </div>
    <el-button v-else-if="hasMore" :loading="loading" @click="loadNext">加载更多</el-button>
  </div>
</template>

<style scoped>
.activity-feed {
  display: grid;
  padding: 0;
  margin: 0 0 12px;
  list-style: none;
}
.activity-post {
  display: grid;
  gap: 14px;
  padding: 16px 0;
  border-bottom: 1px solid #e4ecef;
  overflow-wrap: anywhere;
}
.activity-post:first-child {
  padding-top: 6px;
}
.activity-post.has-cover {
  grid-template-columns: clamp(70px, 18%, 160px) minmax(0, 1fr);
}
.activity-cover {
  aspect-ratio: 4 / 3;
  border-radius: 8px;
  overflow: hidden;
  background: #edf3f5;
}
.activity-cover :deep(img) {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.activity-copy {
  display: grid;
  align-content: start;
  gap: 7px;
  min-width: 0;
}
.activity-meta,
.activity-controls {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
}
.activity-post h3,
.activity-excerpt {
  margin: 0;
}
.activity-post h3 {
  font-size: 17px;
}
.activity-title {
  padding: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: start;
  overflow-wrap: anywhere;
  cursor: pointer;
}
.activity-title:hover {
  color: var(--el-color-primary);
  text-decoration: underline;
}
.activity-excerpt {
  display: -webkit-box;
  overflow: hidden;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  white-space: pre-wrap;
}
.activity-post footer {
  justify-content: space-between;
}
</style>
