<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from "vue";
import { ElMessage } from "element-plus";
import {
  api, notify, post, setCommunityFollowing,
  type Profile, type ProfileDetails, type ProfileGender, type PublicProfile,
} from "../api";
import { findProfileRegion, profileRegionOptions } from "../profileRegions";
import EmailVerificationFields from "./EmailVerificationFields.vue";
import FollowListDialog from "./FollowListDialog.vue";
import PasswordResetForm from "./PasswordResetForm.vue";
import ProfilePostList from "./ProfilePostList.vue";
import ProtectedImage from "./ProtectedImage.vue";

const props = defineProps<{
  ownerProfile?: Profile;
  avatarUrl?: string;
  userId?: string;
  fromCommunity?: boolean;
  canCloseAccount?: boolean;
}>();
const emit = defineEmits<{
  saved: [profile: Profile, avatarChanged: boolean];
  "open-post": [postId: string];
  "open-profile": [userId: string];
  "account-closed": [];
  "password-recovered": [];
  back: [];
}>();
const genderLabels: Record<ProfileGender, string> = {
  "": "不填写",
  male: "男",
  female: "女",
  other: "其他",
};
const editing = ref(false);
const avatarInput = ref<HTMLInputElement>();
const avatarChange = ref<File | null>();
const previewUrl = ref("");
const saving = ref(false);
const editingEmail = ref(false);
const bindingEmail = ref(false);
const emailForm = reactive({ email: "", code: "" });
const editingPassword = ref(false);
const changingPassword = ref(false);
const passwordByEmail = ref(false);
const passwordForm = reactive({ current: "", password: "", confirmation: "" });
const closeDialog = ref(false);
const closingAccount = ref(false);
const closePassword = ref("");
const publishedTabs = [
  { name: "all", label: "全部发布" },
  { name: "moment", label: "动态" },
  { name: "blog", label: "博客" },
] as const;
const activeTab = ref("all");
const visitorProfile = ref<PublicProfile | null>(null);
const visitorError = ref("");
const profile = computed(() => props.ownerProfile ?? visitorProfile.value);
const shownName = computed(() => profile.value?.display_name || profile.value?.username || "");
const avatarInitial = computed(() => Array.from(shownName.value)[0]?.toUpperCase() || "?");
const editorAvatar = computed(() => avatarChange.value === undefined ? props.avatarUrl : previewUrl.value);
const canRemoveAvatar = computed(() =>
  avatarChange.value === undefined ? props.ownerProfile?.has_avatar : avatarChange.value !== null,
);
let visitorRequest: AbortController | undefined;

async function loadVisitor() {
  visitorRequest?.abort();
  visitorProfile.value = null;
  visitorError.value = "";
  if (props.ownerProfile || !props.userId) return;
  const request = new AbortController();
  visitorRequest = request;
  try {
    const result: PublicProfile = await api(`/profile/users/${encodeURIComponent(props.userId)}`, { signal: request.signal });
    if (!request.signal.aborted) visitorProfile.value = result;
  } catch (error) {
    if (!request.signal.aborted) visitorError.value = error instanceof Error ? error.message : "主页加载失败";
  }
}

type CommunityStats = {
  following: number;
  followers: number;
  viewer_follows: boolean;
  posts: number;
  views: number;
  likes_received: number;
};
const stats = ref<CommunityStats | null>(null);
const statsError = ref(false);
const followRequest = shallowRef<AbortController>();
let statsRequest: AbortController | undefined;
const followDialogOpen = ref(false);
const followDialogMode = ref<"followers" | "following">("followers");

function openFollowList(mode: "followers" | "following") {
  if (!props.userId) return;
  followDialogMode.value = mode;
  followDialogOpen.value = true;
}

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

async function toggleFollow() {
  const { userId, ownerProfile } = props;
  const current = stats.value;
  if (!userId || ownerProfile || !current || followRequest.value) return;
  const request = new AbortController();
  followRequest.value = request;
  try {
    const result = await setCommunityFollowing(userId, !current.viewer_follows, request.signal);
    if (request.signal.aborted || userId !== props.userId || !stats.value) return;
    stats.value = { ...stats.value, viewer_follows: result.following, followers: result.followers };
    ElMessage.success(result.following ? "已关注" : "已取消关注");
  } catch (error) {
    if (!request.signal.aborted) notify(error);
  } finally {
    followRequest.value = undefined;
  }
}

watch(() => props.userId, () => {
  void loadStats();
  void loadVisitor();
}, { immediate: true });
onBeforeUnmount(() => {
  statsRequest?.abort();
  visitorRequest?.abort();
  followRequest.value?.abort();
  URL.revokeObjectURL(previewUrl.value);
});

function editableDetails(profile: Profile): ProfileDetails {
  const { display_name, signature, bio, phone, wechat, qq } = profile;
  return {
    display_name, signature, bio, phone, wechat, qq,
    gender: profile.gender ?? "",
    region: profile.region ?? "",
  };
}

const form = ref<ProfileDetails>();
const regionCascaderProps = { emitPath: false };
const legacyRegionValue = "saved-region";
const matchedRegion = computed(() => findProfileRegion(form.value?.region ?? ""));
const legacyRegion = computed(() => matchedRegion.value ? "" : form.value?.region ?? "");
const selectedRegion = computed(() => matchedRegion.value ?? (legacyRegion.value ? legacyRegionValue : undefined));
const regionOptions = computed(() => legacyRegion.value
  ? [...profileRegionOptions, { label: legacyRegion.value, value: legacyRegionValue, disabled: true }]
  : profileRegionOptions,
);

function chooseRegion(value: unknown) {
  if (!form.value || value === legacyRegionValue) return;
  form.value.region = typeof value === "string" ? value : "";
}

function openEditor() {
  if (!props.ownerProfile) return;
  form.value = editableDetails(props.ownerProfile);
  setAvatarChange(undefined);
  editing.value = true;
}

function clearPasswordForm() {
  passwordForm.current = "";
  passwordForm.password = "";
  passwordForm.confirmation = "";
  passwordByEmail.value = false;
}

function useEmailPasswordReset() {
  if (!props.ownerProfile?.email) {
    ElMessage.warning("请先绑定邮箱，再用邮箱找回密码");
    return;
  }
  clearPasswordForm();
  passwordByEmail.value = true;
}

function finishEmailPasswordReset() {
  editingPassword.value = false;
  clearPasswordForm();
  emit("password-recovered");
}

async function applyPasswordChange() {
  if (!props.ownerProfile || changingPassword.value) return;
  if (!passwordForm.current) {
    ElMessage.warning("请输入原密码");
    return;
  }
  if (passwordForm.password.length < 8 || passwordForm.password.length > 128) {
    ElMessage.warning("新密码需 8–128 字");
    return;
  }
  if (passwordForm.password !== passwordForm.confirmation) {
    ElMessage.warning("两次输入的新密码不一致");
    return;
  }

  changingPassword.value = true;
  try {
    await post("/auth/change-password", {
      current_password: passwordForm.current,
      password: passwordForm.password,
    });
    editingPassword.value = false;
    ElMessage.success("密码修改成功");
  } catch (error) {
    notify(error);
  } finally {
    changingPassword.value = false;
  }
}

function openCloseDialog() {
  closePassword.value = "";
  closeDialog.value = true;
}

async function closeAccount() {
  if (!props.canCloseAccount || !props.ownerProfile || closingAccount.value || !closePassword.value) return;
  closingAccount.value = true;
  try {
    await post("/auth/close-account", { password: closePassword.value });
    closePassword.value = "";
    closeDialog.value = false;
    emit("account-closed");
    ElMessage.success("账户已注销");
  } catch (error) {
    notify(error);
  } finally {
    closingAccount.value = false;
  }
}

function openEmailEditor() {
  emailForm.email = "";
  emailForm.code = "";
  editingEmail.value = true;
}

async function bindEmail() {
  if (!props.ownerProfile || bindingEmail.value) return;
  const changing = !!props.ownerProfile.email;
  bindingEmail.value = true;
  try {
    const profile: Profile = await api("/profile/email", {
      method: "PUT",
      body: JSON.stringify(emailForm),
    });
    emit("saved", profile, false);
    editingEmail.value = false;
    ElMessage.success(changing ? "邮箱已更换" : "邮箱已绑定");
  } catch (error) {
    notify(error);
  } finally {
    bindingEmail.value = false;
  }
}

function setAvatarChange(file: File | null | undefined) {
  URL.revokeObjectURL(previewUrl.value);
  avatarChange.value = file;
  previewUrl.value = file ? URL.createObjectURL(file) : "";
}

async function save() {
  if (saving.value || !form.value) return;
  saving.value = true;
  try {
    const details = JSON.stringify(form.value);
    const avatar = avatarChange.value;
    let body: BodyInit = details;
    if (avatar !== undefined) {
      const data = new FormData();
      data.set("details", new Blob([details], { type: "application/json" }));
      if (avatar) data.set("avatar", avatar);
      else data.set("remove_avatar", "true");
      body = data;
    }
    const profile: Profile = await api("/profile", { method: "PUT", body });
    emit("saved", profile, avatar !== undefined);
    editing.value = false;
    ElMessage.success("个人资料已保存");
  } catch (error) {
    notify(error);
  } finally {
    saving.value = false;
  }
}

function chooseAvatar(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file || saving.value) return;
  if (!["image/jpeg", "image/png"].includes(file.type) || !file.size || file.size > 5 * 1024 * 1024) {
    ElMessage.warning("请选择 5 MB 内的 JPEG 或 PNG 图片");
    return;
  }
  setAvatarChange(file);
}
</script>

<template>
  <section class="profile-page">
    <div class="page-heading">
      <h1>个人主页</h1>
      <div class="profile-heading-actions">
        <el-button v-if="fromCommunity" @click="emit('back')">返回社区</el-button>
        <template v-if="ownerProfile">
          <el-button round @click="openEditor">编辑资料</el-button>
          <el-button v-if="canCloseAccount" type="danger" plain round @click="openCloseDialog">
            注销账户
          </el-button>
        </template>
        <el-button
          v-else-if="visitorProfile && stats"
          round
          :type="stats.viewer_follows ? 'default' : 'primary'"
          :loading="!!followRequest"
          :aria-pressed="stats.viewer_follows"
          :title="stats.viewer_follows ? '取消关注' : '关注'"
          @click="toggleFollow"
        >{{ stats.viewer_follows ? "已关注" : "关注" }}</el-button>
      </div>
    </div>

    <section v-if="profile" class="panel profile-overview" aria-label="资料概览">
      <div class="profile-identity">
        <div class="avatar profile-avatar">
          <img v-if="avatarUrl" :src="avatarUrl" alt="我的头像" />
          <ProtectedImage v-else-if="!ownerProfile && profile.has_avatar && userId"
            :path="`/community/users/${encodeURIComponent(userId)}/avatar`" :alt="`${shownName}的头像`">
            <template #placeholder>{{ avatarInitial }}</template>
          </ProtectedImage>
          <span v-else>{{ avatarInitial }}</span>
        </div>
        <div class="profile-identity-text">
          <h2>{{ shownName }}</h2>
          <p v-if="shownName !== profile.username" class="muted account-handle">@{{ profile.username }}</p>
          <p v-if="profile.signature" class="profile-signature">{{ profile.signature }}</p>
          <dl v-if="profile.gender || profile.region" class="profile-meta">
            <div v-if="profile.gender"><dt>性别</dt><dd>{{ genderLabels[profile.gender] }}</dd></div>
            <div v-if="profile.region"><dt>地区</dt><dd>{{ profile.region }}</dd></div>
          </dl>
        </div>
      </div>
      <div v-if="profile.bio" class="profile-intro">
        <h3>个人简介</h3>
        <p class="profile-bio">{{ profile.bio }}</p>
      </div>
      <dl v-if="stats" class="profile-stats" aria-label="社区统计">
        <div><dt>获赞</dt><dd>{{ stats.likes_received ?? "—" }}</dd></div>
        <div class="profile-link-stat">
          <dt>粉丝</dt>
          <dd>
            <button type="button" class="stat-link" aria-label="查看粉丝名单" @click="openFollowList('followers')">
              {{ stats.followers }}
            </button>
          </dd>
        </div>
        <div class="profile-link-stat">
          <dt>关注</dt>
          <dd>
            <button type="button" class="stat-link" aria-label="查看关注名单" @click="openFollowList('following')">
              {{ stats.following }}
            </button>
          </dd>
        </div>
        <div><dt>发布</dt><dd>{{ stats.posts }}</dd></div>
        <div><dt>阅读</dt><dd>{{ stats.views }}</dd></div>
      </dl>
      <div v-else-if="statsError" class="profile-stats-status">
        <span class="muted" role="status">统计加载失败</span>
        <el-button link type="primary" @click="loadStats">重试</el-button>
      </div>
      <p v-else-if="userId" class="muted profile-stats-status" role="status">正在加载社区统计…</p>
    </section>

    <div v-if="profile" class="panel profile-content">
      <el-tabs v-model="activeTab">
        <el-tab-pane v-for="tab in publishedTabs" :key="tab.name" :label="tab.label" :name="tab.name">
          <ProfilePostList v-if="activeTab === tab.name && userId" kind="published" :user-id="userId"
            :post-kind="tab.name" @open-post="emit('open-post', $event)" />
        </el-tab-pane>
        <el-tab-pane v-if="ownerProfile" label="我的收藏" name="favorites">
          <ProfilePostList
            v-if="activeTab === 'favorites'"
            kind="favorites"
            @open-post="emit('open-post', $event)"
          />
        </el-tab-pane>
        <el-tab-pane v-if="ownerProfile" label="我的点赞" name="liked">
          <ProfilePostList
            v-if="activeTab === 'liked'"
            kind="liked"
            @open-post="emit('open-post', $event)"
          />
        </el-tab-pane>
      </el-tabs>
    </div>
    <div v-else class="panel" role="status">
      <template v-if="visitorError">
        {{ visitorError }}
        <el-button link type="primary" @click="loadVisitor">重试</el-button>
      </template>
      <template v-else>正在加载个人主页…</template>
    </div>

    <el-dialog
      v-if="ownerProfile && form"
      v-model="editing"
      title="编辑资料"
      width="min(640px, calc(100vw - 32px))"
      top="6vh"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!saving"
      :show-close="!saving"
      @closed="setAvatarChange(undefined)"
    >
      <el-form id="profile-edit-form" label-position="top" :disabled="saving" @submit.prevent="save">
        <div class="profile-avatar-edit">
          <div class="avatar profile-avatar-preview">
            <img v-if="editorAvatar" :src="editorAvatar" alt="头像预览" />
            <span v-else>{{ avatarInitial }}</span>
          </div>
          <div>
            <div class="avatar-actions">
              <input ref="avatarInput" type="file" accept="image/jpeg,image/png" hidden @change="chooseAvatar" />
              <el-button @click="avatarInput?.click()">上传头像</el-button>
              <el-button v-if="canRemoveAvatar" link
                @click="setAvatarChange(ownerProfile.has_avatar ? null : undefined)">移除头像</el-button>
            </div>
            <p class="muted small upload-formats">JPEG / PNG · 5 MB 以内</p>
          </div>
        </div>
        <el-form-item label="昵称">
          <el-input v-model="form.display_name" aria-label="昵称" maxlength="60"
            :placeholder="ownerProfile.username" autocomplete="nickname" />
        </el-form-item>
        <div class="profile-edit-fields">
          <el-form-item label="性别">
            <el-select v-model="form.gender" aria-label="性别" class="profile-gender" :empty-values="[null, undefined]">
              <el-option v-for="(label, value) in genderLabels" :key="value" :label="label" :value="value" />
            </el-select>
          </el-form-item>
          <el-form-item label="所在地区">
            <el-cascader :model-value="selectedRegion" :options="regionOptions" :props="regionCascaderProps"
              class="profile-region" popper-class="profile-region-menu" placeholder="选择省、市"
              clearable filterable @update:model-value="chooseRegion" />
          </el-form-item>
        </div>
        <el-form-item label="个性签名">
          <el-input v-model="form.signature" aria-label="个性签名" maxlength="160" show-word-limit />
        </el-form-item>
        <el-form-item label="个人介绍">
          <el-input v-model="form.bio" aria-label="个人介绍" type="textarea" :rows="3"
            maxlength="1000" show-word-limit />
        </el-form-item>
        <div class="profile-contact-heading">
          <h3>联系方式</h3>
          <span class="muted small">仅自己可见</span>
        </div>
        <el-form-item label="绑定邮箱">
          <div class="profile-email-binding">
            <span>{{ ownerProfile.email || "未绑定" }}</span>
            <el-button link type="primary" @click="openEmailEditor">
              {{ ownerProfile.email ? "更换邮箱" : "绑定邮箱" }}
            </el-button>
          </div>
        </el-form-item>
        <div class="profile-contact-fields">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" aria-label="手机号" type="tel" autocomplete="tel" maxlength="32" />
          </el-form-item>
          <el-form-item label="QQ 号">
            <el-input v-model="form.qq" aria-label="QQ 号" maxlength="20" inputmode="numeric" />
          </el-form-item>
          <el-form-item label="微信号">
            <el-input v-model="form.wechat" aria-label="微信号" maxlength="40" />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button link type="primary" :disabled="saving" @click="editingPassword = true">
          修改密码
        </el-button>
        <el-button :disabled="saving" @click="editing = false">取消</el-button>
        <el-button form="profile-edit-form" type="primary" native-type="submit" :loading="saving">保存资料</el-button>
      </template>
    </el-dialog>
    <el-dialog
      v-if="ownerProfile"
      v-model="editingPassword"
      :title="passwordByEmail ? '邮箱验证修改密码' : '修改密码'"
      width="min(420px, calc(100vw - 32px))"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!changingPassword"
      :show-close="!changingPassword"
      @closed="clearPasswordForm"
    >
      <PasswordResetForm v-if="passwordByEmail" :bound-email="ownerProfile.email"
        @back="clearPasswordForm" @completed="finishEmailPasswordReset" @busy-change="changingPassword = $event" />
      <el-form v-else id="profile-password-form" label-position="top" :disabled="changingPassword"
        @submit.prevent="applyPasswordChange">
        <el-form-item label="原密码" required>
          <el-input v-model="passwordForm.current" type="password" autocomplete="current-password"
            maxlength="128" show-password required />
        </el-form-item>
        <el-form-item label="新密码" required>
          <el-input v-model="passwordForm.password" type="password" autocomplete="new-password"
            minlength="8" maxlength="128" placeholder="8–128 个字符" show-password required />
        </el-form-item>
        <el-form-item label="确认新密码" required>
          <el-input v-model="passwordForm.confirmation" type="password" autocomplete="new-password"
            maxlength="128" required />
        </el-form-item>
      </el-form>
      <template v-if="!passwordByEmail" #footer>
        <el-button link type="primary" :disabled="changingPassword" @click="useEmailPasswordReset">
          忘记密码？
        </el-button>
        <el-button :disabled="changingPassword" @click="editingPassword = false">取消</el-button>
        <el-button form="profile-password-form" type="primary" native-type="submit" :loading="changingPassword">
          应用新密码
        </el-button>
      </template>
    </el-dialog>
    <el-dialog
      v-if="ownerProfile"
      v-model="editingEmail"
      :title="ownerProfile.email ? '更换邮箱' : '绑定邮箱'"
      width="min(420px, calc(100vw - 32px))"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!bindingEmail"
      :show-close="!bindingEmail"
    >
      <el-form id="profile-email-form" label-position="top" :disabled="bindingEmail" @submit.prevent="bindEmail">
        <EmailVerificationFields
          v-model:email="emailForm.email"
          v-model:code="emailForm.code"
          :email-label="ownerProfile.email ? '新邮箱' : '邮箱'"
          code-endpoint="/profile/email/code"
        />
      </el-form>
      <template #footer>
        <el-button :disabled="bindingEmail" @click="editingEmail = false">取消</el-button>
        <el-button form="profile-email-form" type="primary" native-type="submit" :loading="bindingEmail">
          验证并绑定
        </el-button>
      </template>
    </el-dialog>
    <el-dialog
      v-if="ownerProfile && canCloseAccount"
      v-model="closeDialog"
      title="注销账户"
      width="min(420px, calc(100vw - 32px))"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :close-on-press-escape="!closingAccount"
      :show-close="!closingAccount"
      @closed="closePassword = ''"
    >
      <p class="profile-close-note">注销会永久关闭此账户、解除邮箱绑定并退出所有设备。系统保留既有记录。</p>
      <el-form id="profile-close-form" label-position="top" :disabled="closingAccount" @submit.prevent="closeAccount">
        <el-form-item label="当前密码" required>
          <el-input
            v-model="closePassword"
            type="password"
            autocomplete="current-password"
            maxlength="128"
            show-password
            required
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="closingAccount" @click="closeDialog = false">取消</el-button>
        <el-button form="profile-close-form" type="danger" native-type="submit"
          :disabled="!closePassword" :loading="closingAccount">确认注销</el-button>
      </template>
    </el-dialog>
    <FollowListDialog
      v-model="followDialogOpen"
      :user-id="userId"
      :mode="followDialogMode"
      :own-profile="!!ownerProfile"
      @open-profile="emit('open-profile', $event)"
      @changed="loadStats"
    />
  </section>
</template>

<style scoped>
.profile-page {
  max-width: 1080px;
  margin: 0 auto;
}
.profile-heading-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}
.profile-heading-actions .el-button + .el-button {
  margin-left: 0;
}
.profile-close-note {
  margin: 0 0 16px;
  line-height: 1.65;
}
.profile-overview {
  padding: clamp(18px, 4vw, 36px);
  background: linear-gradient(155deg, #ecf7f6 0%, #fff 62%);
}
.profile-identity {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 16px 24px;
}
.profile-avatar,
.profile-avatar-preview {
  border: 3px solid #dcefeb;
  font-weight: 650;
}
.profile-avatar {
  width: clamp(72px, 12vw, 96px);
  height: clamp(72px, 12vw, 96px);
  font-size: 32px;
}
.profile-identity-text {
  flex: 1 1 150px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.profile-identity h2 {
  margin: 0;
  font-size: clamp(23px, 3vw, 32px);
}
.account-handle,
.profile-signature {
  margin: 6px 0 0;
}
.profile-signature,
.profile-bio {
  white-space: pre-wrap;
  line-height: 1.65;
}
.profile-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 20px;
  margin: 10px 0 0;
  font-size: 13px;
}
.profile-meta div {
  display: flex;
  gap: 6px;
  min-width: 0;
}
.profile-meta dt {
  flex: none;
  color: #526973;
}
.profile-meta dd {
  margin: 0;
}
.profile-stats {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 6px;
  margin: 22px 0 0;
  padding-top: 17px;
  border-top: 1px solid #e1e9eb;
}
.profile-stats div {
  display: flex;
  flex-direction: column-reverse;
  gap: 4px;
  text-align: center;
}
.profile-stats dt {
  color: #526973;
  font-size: 13px;
}
.profile-stats dd {
  margin: 0;
  font-size: clamp(15px, 2.5vw, 22px);
  font-weight: 650;
  overflow-wrap: anywhere;
}
.profile-link-stat {
  position: relative;
}
.stat-link {
  border: 0;
  background: none;
  padding: 0;
  font: inherit;
  color: inherit;
  cursor: pointer;
  border-bottom: 1px dashed currentColor;
}
.stat-link::after {
  position: absolute;
  inset: 0;
  content: "";
}
.stat-link:hover,
.stat-link:focus-visible {
  color: var(--el-color-primary);
}
.profile-stats-status {
  margin: 16px 0 0;
}
.profile-content {
  margin-top: 20px;
}
.profile-intro {
  margin-top: 20px;
}
.profile-intro h3 {
  margin: 0 0 6px;
  font-size: 15px;
}
.profile-bio {
  margin: 0;
  overflow-wrap: anywhere;
}
.profile-avatar-edit,
.avatar-actions,
.profile-contact-heading {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.profile-avatar-edit {
  gap: 14px;
  margin-bottom: 18px;
}
.profile-avatar-preview {
  width: 64px;
  height: 64px;
  font-size: 24px;
}
.avatar-actions .el-button + .el-button {
  margin-left: 0;
}
.upload-formats {
  margin: 6px 0 0;
}
.profile-contact-heading {
  margin-bottom: 12px;
  padding-top: 14px;
  border-top: 1px solid #e4ecef;
}
.profile-contact-heading h3 {
  margin: 0;
  font-size: 15px;
}
.profile-email-binding {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0 8px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.profile-gender,
.profile-region {
  width: 100%;
}
:global(.profile-region-menu .el-cascader-menu) {
  width: min(202px, calc((100vw - 32px) / 2));
  min-width: 0;
}
:global(.profile-region-menu .el-cascader-node) {
  height: auto;
  min-height: 34px;
  padding-block: 6px;
  line-height: 1.4;
}
:global(.profile-region-menu .el-cascader-node__label) {
  white-space: normal;
  overflow-wrap: anywhere;
}
.profile-edit-fields,
.profile-contact-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(160px, 100%), 1fr));
  gap: 0 14px;
}
@media (max-width: 480px) {
  .profile-content {
    padding: 15px;
  }
  .profile-content :deep(.el-tabs__item) {
    padding-inline: 12px;
  }
}
</style>
