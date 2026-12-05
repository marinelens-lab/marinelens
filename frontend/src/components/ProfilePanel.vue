<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { api, notify, type Profile, type ProfileDetails } from "../api";
import ProfilePostList from "./ProfilePostList.vue";

const props = defineProps<{ profile: Profile; avatarUrl: string; userId?: string }>();
const emit = defineEmits<{
  saved: [Profile];
  "avatar-changed": [boolean];
  "open-post": [postId: string];
}>();
const avatarInput = ref<HTMLInputElement>();
const saving = ref(false);
const avatarBusy = ref(false);
const activeTab = ref("details");
const shownName = computed(() => props.profile.display_name || props.profile.username);
const avatarInitial = computed(() => Array.from(shownName.value)[0]?.toUpperCase() || "?");

type CommunityStats = { following: number; followers: number; posts: number; views: number };
const stats = ref<CommunityStats | null>(null);
const statsError = ref(false);
let statsRequest: AbortController | undefined;

async function loadStats() {
  statsRequest?.abort();
  stats.value = null;
  statsError.value = false;
  if (!props.userId) return;
  const request = new AbortController();
  statsRequest = request;
  try {
    const result: CommunityStats = await api(
      `/community/users/${encodeURIComponent(props.userId)}/stats`,
      { signal: request.signal },
    );
    if (!request.signal.aborted) stats.value = result;
  } catch {
    if (!request.signal.aborted) statsError.value = true;
  } finally {
    if (statsRequest === request) statsRequest = undefined;
  }
}
watch(() => props.userId, loadStats, { immediate: true });
onBeforeUnmount(() => statsRequest?.abort());

function editableDetails(profile: Profile): ProfileDetails {
  const { display_name, signature, bio, phone, wechat, qq } = profile;
  return { display_name, signature, bio, phone, wechat, qq };
}

const form = ref(editableDetails(props.profile));

async function save() {
  if (saving.value) return;
  saving.value = true;
  try {
    const profile: Profile = await api("/profile", {
      method: "PUT",
      body: JSON.stringify(form.value),
    });
    form.value = editableDetails(profile);
    emit("saved", profile);
    ElMessage.success("个人资料已保存");
  } catch (error) {
    notify(error);
  } finally {
    saving.value = false;
  }
}

async function uploadAvatar(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file || avatarBusy.value) return;
  if (!["image/jpeg", "image/png"].includes(file.type) || !file.size || file.size > 5 * 1024 * 1024) {
    ElMessage.warning("请选择 5 MB 内的 JPEG 或 PNG 图片");
    return;
  }
  const data = new FormData();
  data.set("file", file);
  await changeAvatar({ method: "POST", body: data }, "头像已更新");
}

async function changeAvatar(options: RequestInit, message: string) {
  avatarBusy.value = true;
  try {
    const result = await api("/profile/avatar", options);
    emit("avatar-changed", result.has_avatar);
    ElMessage.success(message);
  } catch (error) {
    notify(error);
  } finally {
    avatarBusy.value = false;
  }
}
</script>

<template>
  <section>
    <div class="page-heading">
      <h1>个人主页</h1>
    </div>
    <div class="profile-grid">
      <aside class="panel profile-card">
        <div class="profile-identity">
          <div class="avatar profile-avatar">
            <img v-if="avatarUrl" :src="avatarUrl" alt="我的头像" />
            <span v-else>{{ avatarInitial }}</span>
          </div>
          <h2>{{ shownName }}</h2>
          <p v-if="profile.display_name" class="muted account-handle">@{{ profile.username }}</p>
          <p v-if="profile.signature" class="profile-signature">{{ profile.signature }}</p>
        </div>
        <div class="avatar-actions">
          <input ref="avatarInput" type="file" accept="image/jpeg,image/png" hidden @change="uploadAvatar" />
          <el-button :loading="avatarBusy" @click="avatarInput?.click()">上传头像</el-button>
          <el-button v-if="profile.has_avatar" link :disabled="avatarBusy"
            @click="changeAvatar({ method: 'DELETE' }, '头像已移除')">移除头像</el-button>
        </div>
        <p class="muted small upload-formats">JPEG / PNG · 5 MB 以内</p>
        <dl v-if="stats" class="profile-stats" aria-label="社区统计">
          <div><dt>关注</dt><dd>{{ stats.following }}</dd></div>
          <div><dt>粉丝</dt><dd>{{ stats.followers }}</dd></div>
          <div><dt>发布</dt><dd>{{ stats.posts }}</dd></div>
          <div><dt>阅读</dt><dd>{{ stats.views }}</dd></div>
        </dl>
        <div v-else-if="statsError" class="profile-stats-status">
          <span class="muted small" role="status">统计加载失败</span>
          <el-button link type="primary" @click="loadStats">重试</el-button>
        </div>
        <p v-else-if="userId" class="muted small profile-stats-status" role="status">正在加载社区统计…</p>
        <div v-if="profile.bio" class="profile-intro">
          <h3>个人介绍</h3>
          <p>{{ profile.bio }}</p>
        </div>
      </aside>

      <div class="panel">
        <el-tabs v-model="activeTab">
          <el-tab-pane label="编辑资料" name="details">
            <el-form label-position="top" :disabled="saving" @submit.prevent="save">
              <el-form-item label="昵称">
                <el-input v-model="form.display_name" aria-label="昵称" maxlength="60"
                  :placeholder="profile.username" autocomplete="nickname" />
              </el-form-item>
              <el-form-item label="个性签名">
                <el-input v-model="form.signature" aria-label="个性签名" maxlength="160" show-word-limit />
              </el-form-item>
              <el-form-item label="个人介绍">
                <el-input v-model="form.bio" aria-label="个人介绍" type="textarea" :rows="4"
                  maxlength="1000" show-word-limit />
              </el-form-item>
              <div class="profile-contact-heading">
                <h3>联系方式</h3>
                <span class="muted small">仅自己可见</span>
              </div>
              <div class="contact-fields">
                <el-form-item label="手机号">
                  <el-input v-model="form.phone" type="tel" aria-label="手机号" maxlength="32" autocomplete="tel" />
                </el-form-item>
                <el-form-item label="微信号">
                  <el-input v-model="form.wechat" aria-label="微信号" maxlength="40" />
                </el-form-item>
                <el-form-item label="QQ 号">
                  <el-input v-model="form.qq" aria-label="QQ 号" inputmode="numeric" maxlength="20" />
                </el-form-item>
              </div>
              <el-button type="primary" native-type="submit" :loading="saving">保存资料</el-button>
            </el-form>
          </el-tab-pane>
          <el-tab-pane label="我的收藏" name="favorites">
            <ProfilePostList
              v-if="activeTab === 'favorites'"
              kind="favorites"
              @open-post="emit('open-post', $event)"
            />
          </el-tab-pane>
          <el-tab-pane label="我的点赞" name="liked">
            <ProfilePostList
              v-if="activeTab === 'liked'"
              kind="liked"
              @open-post="emit('open-post', $event)"
            />
          </el-tab-pane>
        </el-tabs>
      </div>
    </div>
  </section>
</template>

<style scoped>
.profile-grid {
  display: grid;
  grid-template-columns: minmax(0, 290px) minmax(0, 1fr);
  gap: 22px;
  align-items: start;
}
.profile-card {
  text-align: center;
  overflow: hidden;
}
.profile-identity {
  padding: 14px 0 8px;
}
.profile-avatar {
  width: 96px;
  height: 96px;
  margin: 0 auto 14px;
  border: 3px solid #e2f4f1;
  font-size: 36px;
  font-weight: 650;
}
.profile-identity h2 {
  margin: 0 0 12px;
  overflow-wrap: anywhere;
}
.account-handle,
.profile-signature {
  margin: 0 0 10px;
  overflow-wrap: anywhere;
}
.profile-signature,
.profile-intro p {
  white-space: pre-wrap;
  line-height: 1.6;
}
.avatar-actions,
.profile-contact-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 10px;
}
.avatar-actions {
  justify-content: center;
}
.avatar-actions .el-button + .el-button {
  margin-left: 0;
}
.upload-formats {
  margin: 10px 0 0;
}
.profile-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 6px;
  margin: 18px 0 0;
}
.profile-stats div {
  display: flex;
  flex-direction: column-reverse;
  gap: 4px;
}
.profile-stats dt {
  color: #61727a;
  font-size: 12px;
}
.profile-stats dd {
  margin: 0;
  font-size: 17px;
  font-weight: 650;
  overflow-wrap: anywhere;
}
.profile-stats-status {
  margin: 14px 0 0;
}
.profile-intro,
.profile-contact-heading {
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid #e4ecef;
}
.profile-intro {
  text-align: left;
}
.profile-intro h3,
.profile-contact-heading h3 {
  margin: 0;
  font-size: 15px;
}
.profile-intro p {
  margin: 8px 0 0;
  overflow-wrap: anywhere;
}
.profile-contact-heading {
  margin-bottom: 12px;
}
.contact-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(160px, 100%), 1fr));
  gap: 0 14px;
}
@media (max-width: 980px) {
  .profile-grid {
    grid-template-columns: 1fr;
  }
}
</style>
