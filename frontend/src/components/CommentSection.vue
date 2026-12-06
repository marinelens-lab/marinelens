<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { api, notify, post } from "../api";
import CommunityAuthor from "./CommunityAuthor.vue";

const props = defineProps<{ postId: string }>();
const emit = defineEmits<{
  "count-change": [total: number];
  "open-profile": [userId: string];
}>();

type Comment = {
  id: string;
  author_id: string | null;
  author_name: string;
  has_avatar: boolean;
  body: string;
  created_at: string;
  mine: boolean;
  liked: boolean;
  like_count: number;
  deleted: boolean;
  replies: Comment[];
};

const items = ref<Comment[]>([]);
const total = ref(0);
const loading = ref(false);
const failed = ref(false);
const expanded = ref(false);
const draft = ref("");
const replyTo = ref<Comment | null>(null);
const pending = ref(new Set<string>());
const submitting = ref(false);
let active = true;
let loadGeneration = 0;

const visible = computed(() => (expanded.value ? items.value : items.value.slice(0, 3)));

async function load() {
  if (!active) return;
  const generation = ++loadGeneration;
  loading.value = true;
  failed.value = false;
  try {
    const data = await api(`/community/posts/${props.postId}/comments`);
    if (!active || generation !== loadGeneration) return;
    items.value = data.items;
    total.value = data.total;
    if (replyTo.value) {
      const comment = findComment(replyTo.value.id);
      replyTo.value = comment && !comment.deleted ? comment : null;
    }
    emit("count-change", total.value);
  } catch {
    if (active && generation === loadGeneration) failed.value = true;
  } finally {
    if (active && generation === loadGeneration) loading.value = false;
  }
}

function findComment(id: string) {
  for (const root of items.value) {
    if (root.id === id) return root;
    const reply = root.replies?.find((comment) => comment.id === id);
    if (reply) return reply;
  }
}

function startReply(comment: Comment) {
  if (!submitting.value && !comment.deleted) replyTo.value = comment;
}

function cancelReply() {
  replyTo.value = null;
}

async function submit() {
  const body = draft.value.trim();
  if (!body || submitting.value) return;
  submitting.value = true;
  try {
    await post(`/community/posts/${props.postId}/comments`, {
      body,
      parent_id: replyTo.value?.id ?? null,
    });
    draft.value = "";
    replyTo.value = null;
    expanded.value = true;
    await load();
  } catch (error) {
    if (active) notify(error);
  } finally {
    submitting.value = false;
  }
}

async function toggleLike(comment: Comment) {
  if (comment.deleted || pending.value.has(comment.id)) return;
  pending.value.add(comment.id);
  try {
    const data = await api(`/community/comments/${comment.id}/like`, {
      method: comment.liked ? "DELETE" : "PUT",
    });
    const current = findComment(comment.id);
    if (active && current && !current.deleted) {
      current.liked = data.liked;
      current.like_count = data.like_count;
    }
  } catch (error) {
    if (active) notify(error);
  } finally {
    pending.value.delete(comment.id);
  }
}

async function remove(comment: Comment) {
  if (!comment.mine || comment.deleted || pending.value.has(comment.id)) return;
  pending.value.add(comment.id);
  try {
    await api(`/community/comments/${comment.id}`, { method: "DELETE" });
    await load();
  } catch (error) {
    if (active) notify(error);
  } finally {
    pending.value.delete(comment.id);
  }
}

onMounted(load);
onUnmounted(() => { active = false; });
</script>

<template>
  <section class="comments" :aria-label="`评论 ${total} 条`">
    <div class="comment-head">
      <strong>评论</strong>
      <span class="muted small">{{ total }} 条</span>
      <el-button link size="small" :loading="loading" @click="load">刷新</el-button>
    </div>

    <p v-if="failed" class="muted small">
      评论加载失败。
      <el-button link type="primary" size="small" @click="load">重试</el-button>
    </p>
    <p v-else-if="!loading && !items.length" class="muted small">暂无评论。</p>

    <ul class="comment-list">
      <li v-for="comment in visible" :key="comment.id" class="comment">
        <CommunityAuthor class="comment-avatar" avatar :has-avatar="comment.has_avatar"
          :user-id="comment.author_id" :name="comment.author_name" @open="emit('open-profile', $event)" />
        <div class="comment-main">
          <div class="comment-meta">
            <CommunityAuthor :user-id="comment.author_id" :name="comment.author_name" @open="emit('open-profile', $event)" />
            <time :datetime="comment.created_at" class="muted small">
              {{ new Date(comment.created_at).toLocaleString("zh-CN") }}
            </time>
          </div>
          <p v-if="comment.deleted" class="muted small">该评论已删除</p>
          <p v-else class="comment-body">{{ comment.body }}</p>

          <div v-if="!comment.deleted" class="comment-actions">
            <el-button link size="small" :type="comment.liked ? 'primary' : 'default'"
              :aria-pressed="comment.liked" :disabled="pending.has(comment.id)"
              @click="toggleLike(comment)">
              {{ comment.liked ? "已赞" : "赞" }}{{ comment.like_count ? ` ${comment.like_count}` : "" }}
            </el-button>
            <el-button link size="small" @click="startReply(comment)">回复</el-button>
            <el-button v-if="comment.mine" link size="small" type="danger"
              :disabled="pending.has(comment.id)" @click="remove(comment)">删除</el-button>
          </div>

          <ul v-if="comment.replies?.length" class="reply-list">
            <li v-for="reply in comment.replies" :key="reply.id" class="comment reply">
              <CommunityAuthor class="comment-avatar small-avatar" avatar :has-avatar="reply.has_avatar"
                :user-id="reply.author_id" :name="reply.author_name" @open="emit('open-profile', $event)" />
              <div class="comment-main">
                <div class="comment-meta">
                  <CommunityAuthor :user-id="reply.author_id" :name="reply.author_name" @open="emit('open-profile', $event)" />
                  <time :datetime="reply.created_at" class="muted small">
                    {{ new Date(reply.created_at).toLocaleString("zh-CN") }}
                  </time>
                </div>
                <p v-if="reply.deleted" class="muted small">该评论已删除</p>
                <p v-else class="comment-body">{{ reply.body }}</p>
                <div v-if="!reply.deleted" class="comment-actions">
                  <el-button link size="small" :type="reply.liked ? 'primary' : 'default'"
                    :aria-pressed="reply.liked" :disabled="pending.has(reply.id)"
                    @click="toggleLike(reply)">
                    {{ reply.liked ? "已赞" : "赞" }}{{ reply.like_count ? ` ${reply.like_count}` : "" }}
                  </el-button>
                  <el-button link size="small" @click="startReply(reply)">回复</el-button>
                  <el-button v-if="reply.mine" link size="small" type="danger"
                    :disabled="pending.has(reply.id)" @click="remove(reply)">删除</el-button>
                </div>
              </div>
            </li>
          </ul>
        </div>
      </li>
    </ul>

    <el-button v-if="items.length > 3 && !expanded" link type="primary" size="small"
      @click="expanded = true">展开全部 {{ items.length }} 条评论</el-button>

    <div class="comment-compose">
      <el-input v-model="draft" type="textarea" :rows="2" maxlength="1000" show-word-limit :disabled="submitting"
        :placeholder="replyTo ? `回复 ${replyTo.author_name}…` : '写下你的评论…（可用 @用户名 提到某人）'"
        @keydown.ctrl.enter.prevent="submit" />
      <div class="compose-actions">
        <el-button v-if="replyTo" size="small" :disabled="submitting" @click="cancelReply">取消回复</el-button>
        <el-button type="primary" size="small" :loading="submitting" :disabled="!draft.trim()"
          @click="submit">发表</el-button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.comments { margin-top: 12px; padding-top: 12px; border-top: 1px dashed var(--el-border-color); }
.comment-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; }
.comment-list, .reply-list { list-style: none; margin: 0; padding: 0; }
.comment { display: flex; gap: 8px; padding: 6px 0; }
.reply-list { margin-top: 6px; padding-left: 12px; border-left: 2px solid var(--el-border-color-lighter); }
.comment-main { flex: 1; min-width: 0; }
.comment-meta { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 8px; }
.comment-body { margin: 2px 0 0; white-space: pre-wrap; word-break: break-word; }
.comment-actions { display: flex; gap: 4px; margin-top: 2px; }
.comment-avatar { width: 28px; height: 28px; font-size: 12px; flex: none; }
.small-avatar { width: 24px; height: 24px; font-size: 11px; }
.comment-compose { margin-top: 10px; }
.compose-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 6px; }
.small { font-size: 12px; }
</style>
