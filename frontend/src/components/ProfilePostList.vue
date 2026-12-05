<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { api } from "../api";

const props = defineProps<{ kind: "favorites" | "liked" }>();
const emit = defineEmits<{ "open-post": [postId: string] }>();

type ActivityPost = {
  id: string;
  kind: "moment" | "blog";
  title: string;
  body: string;
  author_name: string;
  created_at: string;
  like_count: number;
  comment_count: number;
  view_count: number;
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
  loading.value = true;
  errorMessage.value = "";
  const nextPage = page.value + 1;
  try {
    const result: ActivityPage = await api(
      `/community/me/${props.kind}?page=${nextPage}`,
      { signal: controller.signal },
    );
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
    <p v-else-if="page && !posts.length" class="muted">
      {{ kind === "favorites" ? "暂无收藏的帖子。" : "暂无点赞的帖子。" }}
    </p>
    <ul v-if="posts.length" class="activity-feed">
      <li v-for="post in posts" :key="post.id" class="activity-post">
        <header class="activity-meta muted small">
          <el-tag type="info" size="small">{{ post.kind === "blog" ? "博客" : "动态" }}</el-tag>
          <span>{{ post.author_name }}</span>
          <time :datetime="post.created_at">{{ new Date(post.created_at).toLocaleString("zh-CN") }}</time>
        </header>
        <h3 v-if="post.title">{{ post.title }}</h3>
        <p v-if="post.body" class="activity-excerpt">{{ post.body }}</p>
        <footer class="activity-meta">
          <span class="muted small">{{ post.like_count }} 赞 · {{ post.comment_count }} 评论 · {{ post.view_count }} 阅读</span>
          <el-button
            link
            type="primary"
            :aria-label="`查看原帖 ${post.title || post.author_name}`"
            @click="emit('open-post', post.id)"
          >查看原帖</el-button>
        </footer>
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
  gap: 12px;
  padding: 0;
  margin: 0 0 14px;
  list-style: none;
}
.activity-post {
  display: grid;
  gap: 8px;
  padding: 12px 16px;
  border: 1px solid #e4ecef;
  border-radius: 12px;
  overflow-wrap: anywhere;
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
  font-size: 15px;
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
