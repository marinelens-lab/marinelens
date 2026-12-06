<script setup lang="ts">
import { computed, nextTick, onUnmounted, reactive, ref, watch } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify, setCommunityFollowing } from "../api";
import ProtectedImage from "./ProtectedImage.vue";
import CommentSection from "./CommentSection.vue";
import CommunityAuthor from "./CommunityAuthor.vue";

const props = defineProps<{ focusPost?: string }>();
const emit = defineEmits<{ "open-profile": [userId: string] }>();

type Kind = "moment" | "blog";
type Feed = "recommended" | "following" | "mine";
type Post = {
  id: string;
  author_id: string;
  author_name: string;
  has_avatar: boolean;
  created_at: string;
  kind: Kind;
  title: string;
  body: string;
  mine: boolean;
  following: boolean;
  liked: boolean;
  like_count: number;
  comment_count: number;
  favorite_count: number;
  view_count: number;
  favorited: boolean;
  image_ids: string[];
};

const feed = ref<Feed>("recommended");
const kind = ref<"all" | Kind>("all");
const posts = ref<Post[]>([]);
const followed = ref<{ id: string; name: string }[]>([]);
const page = ref(1);
const hasMore = ref(false);
const loading = ref(false);
const feedFailed = ref(false);
const pending = reactive(new Set<string>());
const openComments = reactive(new Set<string>());
const focusedPost = ref<Post | null>(null);
const focusLoading = ref(false);
const focusError = ref("");
const composer = ref(false);
const publishing = ref(false);
const draft = ref<{ kind: Kind; title: string; body: string }>({ kind: "moment", title: "", body: "" });
const pictures = ref<{ file: File; preview: string }[]>([]);
const blog = ref<Post | null>(null);
const previewImage = ref("");
let generation = 0;
let focusGeneration = 0;

const displayedPosts = computed(() => {
  const focused = focusedPost.value;
  return focused ? [focused, ...posts.value.filter((post) => post.id !== focused.id)] : posts.value;
});

const feedOptions = [
  { label: "推荐", value: "recommended" },
  { label: "关注", value: "following" },
  { label: "我的发布", value: "mine" },
];
const kindOptions = [
  { label: "全部", value: "all" },
  { label: "动态", value: "moment" },
  { label: "博客", value: "blog" },
];
const emptyMessage: Record<Feed, string> = {
  recommended: "还没有人发布动态或博客。",
  following: "关注的用户暂无这类发布。",
  mine: "你还没有这类发布。",
};

async function loadPosts(next = 1) {
  const request = ++generation;
  loading.value = true;
  feedFailed.value = false;
  try {
    const query = new URLSearchParams({ feed: feed.value, kind: kind.value, page: String(next) });
    const result: { items: Post[]; has_more: boolean } = await api(`/community/posts?${query}`);
    if (request !== generation) return;
    const focused = focusedPost.value;
    const received = result.items.map((post) => focused && post.id === focused.id ? focused : post);
    const seen = new Set(posts.value.map((post) => post.id));
    posts.value = next === 1 ? received : [...posts.value, ...received.filter((post) => !seen.has(post.id))];
    page.value = next;
    hasMore.value = result.has_more;
  } catch (error) {
    if (request === generation) {
      feedFailed.value = true;
      notify(error);
    }
  } finally {
    if (request === generation) loading.value = false;
  }
}

async function loadFollows() {
  try {
    followed.value = await api("/community/follows");
  } catch (error) {
    notify(error);
  }
}

watch([feed, kind], () => {
  clearFocus();
  posts.value = [];
  hasMore.value = false;
  void loadPosts();
  if (feed.value === "following") void loadFollows();
}, { immediate: true });

async function changeFollow(id: string, following: boolean) {
  if (pending.has(id)) return;
  pending.add(id);
  try {
    const result = await setCommunityFollowing(id, following);
    for (const post of displayedPosts.value) {
      if (post.author_id === id) post.following = result.following;
    }
    if (feed.value === "following") await Promise.all([loadFollows(), loadPosts()]);
    ElMessage.success(result.following ? "已关注" : "已取消关注");
  } catch (error) {
    notify(error);
  } finally {
    pending.delete(id);
  }
}

async function toggleLike(post: Post) {
  if (pending.has(post.id)) return;
  pending.add(post.id);
  try {
    const result = await api(`/community/posts/${post.id}/like`, { method: post.liked ? "DELETE" : "PUT" });
    post.liked = result.liked;
    post.like_count = result.like_count;
  } catch (error) {
    notify(error);
  } finally {
    pending.delete(post.id);
  }
}

async function toggleFavorite(post: Post) {
  if (pending.has(post.id)) return;
  pending.add(post.id);
  try {
    const result = await api(`/community/posts/${post.id}/favorite`, {
      method: post.favorited ? "DELETE" : "PUT",
    });
    post.favorited = result.favorited;
    post.favorite_count = result.favorite_count;
  } catch (error) {
    notify(error);
  } finally {
    pending.delete(post.id);
  }
}

function toggleComments(post: Post) {
  if (openComments.has(post.id)) {
    openComments.delete(post.id);
    return;
  }
  openComments.add(post.id);
  void recordView(post);
}

function openBlog(post: Post) {
  blog.value = post;
  void recordView(post);
}

async function recordView(post: Post) {
  try {
    const result = await api(`/community/posts/${post.id}/view`, { method: "POST" });
    post.view_count = result.views;
  } catch {
    /* 阅读量失败不影响评论 */
  }
}

function clearFocus() {
  focusGeneration++;
  if (focusedPost.value) openComments.delete(focusedPost.value.id);
  focusedPost.value = null;
  focusLoading.value = false;
  focusError.value = "";
}

async function focusOn(id?: string) {
  clearFocus();
  if (!id) return;
  const request = focusGeneration;
  focusLoading.value = true;
  try {
    const post: Post = await api(`/community/posts/${encodeURIComponent(id)}`);
    if (request !== focusGeneration) return;
    focusedPost.value = post;
    posts.value = posts.value.map((item) => item.id === post.id ? post : item);
    openComments.add(post.id);
    void recordView(post);
    await nextTick();
    if (request === focusGeneration) {
      document.getElementById(`post-${post.id}`)?.scrollIntoView({ behavior: "smooth", block: "center" });
    }
  } catch (error) {
    if (request === focusGeneration) {
      focusError.value = error instanceof Error ? error.message : "请稍后重试。";
    }
  } finally {
    if (request === focusGeneration) focusLoading.value = false;
  }
}

watch(() => props.focusPost, focusOn, { immediate: true });

async function deletePost(post: Post) {
  try {
    await ElMessageBox.confirm("删除后，其他用户将无法查看这条内容。", "删除发布", {
      confirmButtonText: "删除", cancelButtonText: "取消", type: "warning",
    });
  } catch {
    return;
  }
  pending.add(post.id);
  try {
    await api(`/community/posts/${post.id}`, { method: "DELETE" });
    if (focusedPost.value?.id === post.id) clearFocus();
    openComments.delete(post.id);
    await loadPosts();
    ElMessage.success("发布已删除");
  } catch (error) {
    notify(error);
  } finally {
    pending.delete(post.id);
  }
}

function clearPictures() {
  for (const picture of pictures.value) URL.revokeObjectURL(picture.preview);
  pictures.value = [];
}

function choosePictures(event: Event) {
  const input = event.target as HTMLInputElement;
  const files = Array.from(input.files ?? []);
  input.value = "";
  const valid = files.filter((file) => ["image/jpeg", "image/png"].includes(file.type) && file.size > 0 && file.size <= 5 * 1024 * 1024);
  if (valid.length < files.length) ElMessage.warning("只接受 5 MB 内的 JPEG 或 PNG 图片");
  if (valid.length > 4 - pictures.value.length) ElMessage.warning("每条发布最多添加 4 张图片");
  for (const file of valid.slice(0, 4 - pictures.value.length)) {
    pictures.value.push({ file, preview: URL.createObjectURL(file) });
  }
}

function removePicture(index: number) {
  URL.revokeObjectURL(pictures.value[index].preview);
  pictures.value.splice(index, 1);
}

function openComposer() {
  draft.value = { kind: kind.value === "blog" ? "blog" : "moment", title: "", body: "" };
  clearPictures();
  composer.value = true;
}

async function publish() {
  if (publishing.value) return;
  const data = new FormData();
  for (const [key, value] of Object.entries(draft.value)) data.set(key, value);
  for (const picture of pictures.value) data.append("images", picture.file);
  publishing.value = true;
  try {
    await api("/community/posts", { method: "POST", body: data });
    composer.value = false;
    if (feed.value === "mine" && kind.value === "all") await loadPosts();
    else { feed.value = "mine"; kind.value = "all"; }
    ElMessage.success("已发布");
  } catch (error) {
    notify(error);
  } finally {
    publishing.value = false;
  }
}

const imagePath = (id: string) => `/community/images/${id}`;
const shortBlog = (post: Post) => post.kind === "blog" && post.body.length > 220;

onUnmounted(() => { generation++; focusGeneration++; clearPictures(); });
</script>

<template>
  <section class="community">
    <div class="page-heading">
      <h1>社区</h1>
      <el-button type="primary" @click="openComposer">发布内容</el-button>
    </div>
    <div class="panel community-controls">
      <el-segmented v-model="feed" :options="feedOptions" aria-label="社区内容来源" />
      <el-segmented v-model="kind" :options="kindOptions" aria-label="帖子类型" />
    </div>
    <div v-if="feed === 'following' && followed.length" class="following-list panel">
      <strong>关注的人</strong>
      <div class="following-tags">
        <el-tag v-for="account in followed" :key="account.id" closable type="info" @close="changeFollow(account.id, false)">
          <CommunityAuthor :user-id="account.id" :name="account.name" @open="emit('open-profile', $event)" />
        </el-tag>
      </div>
    </div>
    <div class="community-results" v-loading="loading && !displayedPosts.length">
      <p v-if="focusLoading" class="panel muted" role="status">正在打开指定发布…</p>
      <p v-else-if="focusError" class="panel muted" role="status">无法打开指定发布。{{ focusError }}</p>
      <article v-for="post in displayedPosts" :id="`post-${post.id}`" :key="post.id" class="panel post-card">
        <header class="post-header">
          <CommunityAuthor class="post-avatar" avatar :has-avatar="post.has_avatar"
            :user-id="post.author_id" :name="post.author_name" @open="emit('open-profile', $event)" />
          <div class="post-byline">
            <CommunityAuthor :user-id="post.author_id" :name="post.author_name" @open="emit('open-profile', $event)" />
            <time :datetime="post.created_at" class="muted small">{{ new Date(post.created_at).toLocaleString('zh-CN') }}</time>
          </div>
          <el-tag v-if="post.kind === 'blog'" size="small" type="info">博客</el-tag>
          <el-button v-if="!post.mine" size="small" :plain="!post.following"
            :type="post.following ? 'default' : 'primary'" :disabled="pending.has(post.author_id)"
            @click="changeFollow(post.author_id, !post.following)">{{ post.following ? '已关注' : '关注' }}</el-button>
        </header>
        <h2 v-if="post.title">{{ post.title }}</h2>
        <p v-if="post.body" class="post-body">{{ shortBlog(post) ? post.body.slice(0, 220) + '…' : post.body }}</p>
        <el-button v-if="shortBlog(post)" link type="primary" @click="openBlog(post)">阅读全文</el-button>
        <div v-if="post.image_ids.length" class="post-images" :class="{ single: post.image_ids.length === 1 }">
          <button v-for="(id, index) in post.image_ids" :key="id" type="button"
            :aria-label="`查看配图 ${index + 1}`" @click="previewImage = id">
            <ProtectedImage :path="imagePath(id)" :alt="`发布配图 ${index + 1}`" />
          </button>
        </div>
        <footer class="post-actions">
          <el-button link :type="post.liked ? 'primary' : 'default'" :disabled="pending.has(post.id)"
            :aria-pressed="post.liked" @click="toggleLike(post)">
            {{ post.liked ? '已点赞' : '点赞' }}{{ post.like_count ? ` ${post.like_count}` : '' }}
          </el-button>
          <el-button link :type="post.favorited ? 'warning' : 'default'" :disabled="pending.has(post.id)"
            :aria-pressed="post.favorited" @click="toggleFavorite(post)">
            {{ post.favorited ? '已收藏' : '收藏' }}{{ post.favorite_count ? ` ${post.favorite_count}` : '' }}
          </el-button>
          <el-button link :type="openComments.has(post.id) ? 'primary' : 'default'"
            :aria-expanded="openComments.has(post.id)" @click="toggleComments(post)">
            评论{{ post.comment_count ? ` ${post.comment_count}` : '' }}
          </el-button>
          <span class="muted small post-views">{{ post.view_count || 0 }} 阅读</span>
          <el-button v-if="post.mine" link type="danger" :disabled="pending.has(post.id)" @click="deletePost(post)">删除</el-button>
        </footer>
        <CommentSection v-if="openComments.has(post.id)" :post-id="post.id"
          @count-change="post.comment_count = $event" @open-profile="emit('open-profile', $event)" />
      </article>
      <div v-if="feedFailed" class="panel muted">加载失败。<el-button link type="primary" @click="loadPosts()">重新加载</el-button></div>
      <div v-else-if="!loading && !focusLoading && !displayedPosts.length" class="panel muted empty-feed">{{ emptyMessage[feed] }}</div>
      <el-button v-if="hasMore && !feedFailed" class="load-more" :loading="loading" @click="loadPosts(page + 1)">加载更多</el-button>
    </div>
  </section>

  <el-dialog v-model="composer" title="发布内容" width="min(660px, 95vw)" :close-on-click-modal="false"
    :close-on-press-escape="!publishing" :show-close="!publishing" @closed="clearPictures">
    <el-form label-position="top" :disabled="publishing" @submit.prevent="publish">
      <el-form-item label="发布类型">
        <el-segmented v-model="draft.kind" :options="kindOptions.slice(1)" aria-label="发布类型" />
      </el-form-item>
      <el-form-item v-if="draft.kind === 'blog'" label="博客标题" required>
        <el-input v-model="draft.title" aria-label="博客标题" maxlength="120" />
      </el-form-item>
      <el-form-item :label="draft.kind === 'blog' ? '博客正文' : '动态内容'">
        <el-input v-model="draft.body" :aria-label="draft.kind === 'blog' ? '博客正文' : '动态内容'"
          type="textarea" :rows="draft.kind === 'blog' ? 10 : 5" :maxlength="draft.kind === 'blog' ? 10000 : 1000"
          show-word-limit />
      </el-form-item>
      <div v-if="pictures.length" class="draft-pictures">
        <div v-for="(picture, index) in pictures" :key="picture.preview">
          <img :src="picture.preview" :alt="picture.file.name" />
          <el-button link :disabled="publishing" @click="removePicture(index)">移除</el-button>
        </div>
      </div>
      <label class="el-button upload-label" v-if="pictures.length < 4 && !publishing">添加图片
        <input type="file" accept="image/jpeg,image/png" aria-label="添加图片" multiple @change="choosePictures" />
      </label>
      <span class="muted small image-limit">JPEG / PNG，最多 4 张，每张 5 MB 以内</span>
    </el-form>
    <template #footer>
      <el-button :disabled="publishing" @click="composer = false">取消</el-button>
      <el-button type="primary" :loading="publishing"
        :disabled="draft.kind === 'blog' ? !draft.body.trim() || !draft.title.trim() : !draft.body.trim() && !pictures.length"
        @click="publish">发布</el-button>
    </template>
  </el-dialog>

  <el-dialog :model-value="!!blog" :title="blog?.title" width="min(760px, 95vw)" @close="blog = null">
    <template v-if="blog">
      <p class="muted small">
        <CommunityAuthor :user-id="blog.author_id" :name="blog.author_name" @open="emit('open-profile', $event)" />
        · {{ new Date(blog.created_at).toLocaleString('zh-CN') }}
      </p>
      <p class="post-body">{{ blog.body }}</p>
      <div v-if="blog.image_ids.length" class="blog-images">
        <ProtectedImage v-for="(id, index) in blog.image_ids" :key="id" :path="imagePath(id)" :alt="`博客配图 ${index + 1}`" />
      </div>
    </template>
  </el-dialog>
  <el-dialog :model-value="!!previewImage" title="查看配图" width="min(820px, 95vw)" @close="previewImage = ''">
    <div v-if="previewImage" class="image-preview">
      <ProtectedImage :path="imagePath(previewImage)" alt="预览配图" />
    </div>
  </el-dialog>
</template>

<style scoped>
.community { max-width: 920px; margin: 0 auto; }
.community-controls, .following-list, .post-actions, .post-header, .following-tags {
  display: flex;
  align-items: center;
  gap: 12px;
}
.community-controls, .following-list { flex-wrap: wrap; padding: 12px 16px; margin-bottom: 14px; }
.community-controls { justify-content: space-between; }
.following-tags { flex-wrap: wrap; gap: 8px; }
.community-results { min-height: 92px; display: grid; gap: 14px; }
.post-card { min-width: 0; }
.post-header { margin-bottom: 14px; }
.post-avatar { width: 42px; height: 42px; }
.post-byline { min-width: 0; flex: 1; display: grid; justify-items: start; gap: 3px; overflow-wrap: anywhere; }
.post-card h2 { margin: 0 0 10px; font-size: 20px; overflow-wrap: anywhere; }
.post-body { margin: 0 0 10px; white-space: pre-wrap; line-height: 1.65; overflow-wrap: anywhere; }
.post-images { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; margin: 12px 0; max-width: 550px; }
.post-images.single { grid-template-columns: minmax(0, 1fr); max-width: 420px; }
.post-images button { padding: 0; border: 0; border-radius: 8px; background: #edf3f5; aspect-ratio: 4 / 3; overflow: hidden; cursor: zoom-in; }
.post-images img, .draft-pictures img { display: block; width: 100%; height: 100%; object-fit: cover; }
.blog-images { display: grid; gap: 12px; }
.blog-images img, .image-preview img { display: block; width: 100%; max-height: 65vh; object-fit: contain; }
.post-actions { flex-wrap: wrap; padding-top: 5px; }
.post-views { margin-left: auto; }
.empty-feed { text-align: center; }
.load-more { justify-self: center; }
.draft-pictures { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-bottom: 12px; }
.draft-pictures img { height: auto; aspect-ratio: 1 / 1; border-radius: 6px; }
.image-limit { margin-left: 8px; }
@media (max-width: 480px) {
  .community-controls { gap: 8px; }
  .post-header { gap: 8px; }
  .draft-pictures { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .image-limit { display: block; margin: 6px 0 0; }
}
</style>
