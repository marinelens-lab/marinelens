<script setup lang="ts">
import {
  computed,
  onMounted,
  onUnmounted,
  reactive,
  ref,
  watch,
  nextTick,
} from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import * as echarts from "echarts/core";
import { PieChart } from "echarts/charts";
import { TooltipComponent, GraphicComponent } from "echarts/components";
import { CanvasRenderer } from "echarts/renderers";
import { api, expireSession, forgetSession, getSessionToken, notify, post, saveSession, type Profile, type Row } from "./api";
import ProtectedImage from "./components/ProtectedImage.vue";
import BoxEditor from "./components/BoxEditor.vue";
import AdminPanel from "./components/AdminPanel.vue";
import ProfilePanel from "./components/ProfilePanel.vue";
import CommunityPanel from "./components/CommunityPanel.vue";
import NotificationCenter from "./components/NotificationCenter.vue";
import ChatLauncher from "./components/ChatLauncher.vue";
import ChatWindow from "./components/ChatWindow.vue";
import { chatApi, unreadCount } from "./chatApi";
import AppIcon from "./components/AppIcon.vue";
import ModelLibrary from "./components/ModelLibrary.vue";
import EmailVerificationFields from "./components/EmailVerificationFields.vue";
import PasswordResetForm from "./components/PasswordResetForm.vue";

echarts.use([PieChart, TooltipComponent, GraphicComponent, CanvasRenderer]);

const mobileNav = ref(false);
const creditsOpen = ref(false);
const visibleModelIds = ref<string[]>([]);
const navigation = [
  {
    label: "识别工作区",
    items: [
      { key: "surveys", name: "调查工作台" },
      { key: "models", name: "模型库" },
      { key: "rankings", name: "模型排行榜" },
      { key: "records", name: "识别记录" },
    ],
  },
  {
    label: "交流与账户",
    items: [
      { key: "community", name: "社区" },
      { key: "notifications", name: "通知" },
      { key: "profile", name: "个人主页" },
    ],
  },
];
function navigate(key: string) {
  page.value = key;
  mobileNav.value = false;
}
function boardLabel(board: Row) {
  return `${board.dataset_name || "评测版本"} · ${board.member_count ?? ""}个模型 · ${board.id.slice(-6)}`;
}
const comparisonCandidates = ref<Row[]>([]);
const comparisonIds = ref<string[]>([]);
const comparisonLoading = ref(false);
let comparisonGeneration = 0;
let comparisonOpenGeneration = 0;
async function chooseComparison() {
  const generation = ++comparisonGeneration;
  const ids = [...comparisonIds.value];
  comparison.value = [];
  comparisonLoading.value = ids.length === 2;
  if (ids.length !== 2) return;
  try {
    const rows = await Promise.all(ids.map((id) => api("/results/" + id)));
    if (generation === comparisonGeneration) comparison.value = rows;
  } catch (error) {
    if (generation === comparisonGeneration) throw error;
  } finally {
    if (generation === comparisonGeneration) comparisonLoading.value = false;
  }
}

const logged = ref(!!getSessionToken()),
  username = ref(localStorage.getItem("marine-user") || "");
const profile = ref<Profile | null>(null);
const profileLoading = ref(false);
const avatarUrl = ref("");
const displayName = computed(() => profile.value?.display_name || username.value);
const avatarInitial = computed(() => Array.from(displayName.value)[0]?.toUpperCase() || "?");
let avatarRequest = 0;
type AuthMode = "login" | "register" | "reset";
const loginForm = ref({ username: "", password: "" }),
  authMode = ref<AuthMode>("login"),
  busy = ref(false);
const waitingForLogin = ref(false);
const incomingLogin = ref<string | null>(null);
const decidingLogin = ref(false);
let loginCheckToken: string | null = null;
const registering = computed(() => authMode.value === "register");
const registrationEmail = reactive({ email: "", code: "" });
const page = ref("surveys"),
  surveys = ref<Row[]>([]),
  selectedSurvey = ref(""),
  images = ref<Row[]>([]),
  models = ref<Row[]>([]),
  classes = ref<Row[]>([]);
const selectedImages = ref<string[]>([]),
  selectedModels = ref<string[]>([]),
  uploads = ref<Row[]>([]),
  confidence = ref(0.25);
const uploading = ref(false);
const deletingImage = ref("");
let imagesRequest = 0;
let statsRequest = 0;
type WeightIdentity = { version: string; sha256: string };
const selectedWeights = ref<Record<string, WeightIdentity>>({});
function weightIdentity(weight: Row | undefined): WeightIdentity | null {
  if (
    typeof weight?.version !== "string" ||
    !weight.version ||
    typeof weight.sha256 !== "string" ||
    !/^[a-f0-9]{64}$/i.test(weight.sha256)
  )
    return null;
  return { version: weight.version, sha256: weight.sha256.toLowerCase() };
}
function sameWeight(
  a: WeightIdentity | null | undefined,
  b: WeightIdentity | null | undefined,
) {
  return !!a && !!b && a.version === b.version && a.sha256 === b.sha256;
}
function changeSelectedModels(ids: string[]) {
  const snapshots: Record<string, WeightIdentity> = {};
  for (const id of ids) {
    const identity =
      selectedWeights.value[id] ||
      weightIdentity(models.value.find((m) => m.id === id)?.active_weight);
    if (identity) snapshots[id] = { ...identity };
  }
  selectedModels.value = ids;
  selectedWeights.value = snapshots;
}
const selectedWeightChanged = computed(() =>
  selectedModels.value.some(
    (id) =>
      !sameWeight(
        selectedWeights.value[id],
        weightIdentity(models.value.find((m) => m.id === id)?.active_weight),
      ),
  ),
);
function rankingSelectionReason(row: Row) {
  const model = models.value.find((m) => m.id === row.model_id);
  if (!model?.can_infer) return "当前权重未就绪";
  const registered = model.weights?.find(
    (w: Row) => w.id === row.weight_id && w.version === row.weight_version,
  );
  const evaluated = weightIdentity(registered);
  const active = weightIdentity(model.active_weight);
  if (!evaluated || !active) return "评测权重身份不完整";
  return sameWeight(evaluated, active) ? "" : "评测权重与当前版本不同";
}
function useRankedModel(row: Row) {
  const reason = rankingSelectionReason(row);
  if (reason) {
    ElMessage.warning(reason);
    return;
  }
  const model = models.value.find((m) => m.id === row.model_id);
  const registered = model?.weights?.find(
    (w: Row) => w.id === row.weight_id && w.version === row.weight_version,
  );
  useModel(row.model_id, weightIdentity(registered) || undefined);
}
const surveyDialog = ref(false),
  editingSurvey = ref(""),
  surveyForm = ref<Row>({
    name: "",
    survey_date: null,
    location: "",
    description: "",
  });
const emptyTaskFilters = () => ({
  survey_id: "",
  model_id: "",
  class_id: "",
  status: "",
  review: "",
  from: "",
  to: "",
  page: 1,
  size: 10,
});
const records = ref<Row[]>([]),
  total = ref(0),
  filters = ref<Row>(emptyTaskFilters());
const stats = ref<Row | null>(null),
  statScope = ref("original"),
  includeDiver = ref(false),
  chartEl = ref<HTMLDivElement>(),
  chart = ref<echarts.ECharts>();
const resultDialog = ref(false),
  result = ref<Row | null>(null),
  editBoxes = ref<Row[]>([]),
  editing = ref(false),
  boxFilter = ref<number | null>(null),
  showBoxes = ref(true);
const compareDialog = ref(false),
  comparison = ref<Row[]>([]),
  detailModel = ref<Row | null>(null);
const boardList = ref<Row[]>([]),
  boardId = ref(""),
  ranking = ref<Row | null>(null),
  rankingMode = ref("single"),
  singleMetric = ref("map50_95"),
  classAP = ref(4);
const metricChoices = ref<string[]>(["map50_95", "latency_ms"]),
  metricWeights = ref<Row>({
    map50: 1,
    map50_95: 1,
    precision: 1,
    recall: 1,
    latency_ms: 1,
    class_ap: 1,
  });
const metricNames: Row = {
  map50: "mAP50",
  map50_95: "mAP50–95",
  precision: "Precision",
  recall: "Recall",
  latency_ms: "单图处理耗时",
  class_ap: "指定类别 AP50–95",
};
const pageNames: Row = {
  surveys: "调查工作台",
  models: "模型库",
  rankings: "模型排行榜",
  records: "识别记录",
  community: "社区",
  notifications: "通知",
};
const accountRole = ref<"ADMIN" | "USER">();
const accountId = ref<string>();
const notificationUnread = ref(0);
const communityFocusPost = ref<string>();
const communityProfileId = ref<string>();
const visitingProfileId = computed(() =>
  communityProfileId.value !== accountId.value ? communityProfileId.value : undefined,
);
const isAdmin = computed(() => accountRole.value === "ADMIN");
const canUsePersonalChat = computed(() => accountRole.value === "USER");
const chatOpen = ref(false);
const chatUnread = ref(0);
const supportUnread = ref(0);
const survey = computed(() =>
  surveys.value.find((s) => s.id === selectedSurvey.value),
);
const readyModels = computed(() => models.value.filter((m) => m.can_infer));
const isFixture = computed(() =>
  models.value.some((m) => m.family === "fixture"),
);
const resultCounts = computed<Row[]>(() =>
  classes.value
    .map((c) => ({
      ...c,
      count: editBoxes.value.filter((b) => b.class_id === c.id).length,
    }))
    .filter((c) => c.count),
);
const completed = computed(
  () =>
    stats.value?.tasks?.find((t: Row) => t.status === "COMPLETED")?.count || 0,
);
const fmt = (n: any, percent = true) =>
  n == null
    ? "待评测"
    : percent
      ? `${(n * 100).toFixed(2)}%`
      : `${Number(n).toFixed(2)} ms`;
const className = (id: number) =>
  classes.value.find((c) => c.id === id)?.chinese || String(id);
const clone = (v: any) => JSON.parse(JSON.stringify(v));
const taskName: Row = {
  QUEUED: "排队中",
  RUNNING: "处理中",
  COMPLETED: "已完成",
  FAILED: "失败",
};
const taskType = (s: string) =>
  s === "COMPLETED"
    ? "success"
    : s === "FAILED"
      ? "danger"
      : s === "RUNNING"
        ? "warning"
        : "info";
let timer: ReturnType<typeof setInterval>;
let badgeTimer: ReturnType<typeof setInterval>;
let pollBusy = false;
let badgePollToken: string | null = null;
let notificationRequest = 0;
async function run(action: () => Promise<any>) {
  try {
    return await action();
  } catch (e) {
    notify(e);
  }
}
function showAuthentication(mode: AuthMode) {
  if (mode === "reset") loginForm.value.password = "";
  authMode.value = mode;
  registrationEmail.email = "";
  registrationEmail.code = "";
}
async function waitForLogin(requestToken: string): Promise<Row> {
  waitingForLogin.value = true;
  const deadline = Date.now() + 95_000;
  while (Date.now() < deadline) {
    await new Promise((resolve) => window.setTimeout(resolve, 1500));
    const result = await post("/auth/login-request-status", { request_token: requestToken });
    if (result.token) return result;
  }
  throw new Error("登录失败：对方未确认，或申请已超时");
}
async function authenticate() {
  if (busy.value) return;
  busy.value = true;
  await run(async () => {
    if (registering.value) {
      await post("/auth/register", { ...loginForm.value, ...registrationEmail });
      ElMessage.success("注册成功，请登录");
      showAuthentication("login");
      return;
    }
    let user = await post("/auth/login", loginForm.value);
    if (user.request_token) user = await waitForLogin(user.request_token);
    saveSession(user.token, user.username);
    username.value = user.username;
    accountRole.value = user.role;
    accountId.value = user.user_id;
    logged.value = true;
    loginForm.value.password = "";
    await initialize();
  });
  waitingForLogin.value = false;
  busy.value = false;
}
async function checkIncomingLogin() {
  const token = getSessionToken();
  if (!logged.value || !token || document.hidden || loginCheckToken === token) return;
  loginCheckToken = token;
  try {
    const request = await api("/auth/login-request");
    if (getSessionToken() === token) incomingLogin.value = request.request_id || null;
  } catch {
    // Try again on the next poll.
  } finally {
    if (loginCheckToken === token) loginCheckToken = null;
  }
}
async function decideIncomingLogin(allow: boolean) {
  const requestId = incomingLogin.value;
  const token = getSessionToken();
  if (!requestId || decidingLogin.value) return;
  decidingLogin.value = true;
  await run(async () => {
    await post("/auth/login-request/decision", { request_id: requestId, allow });
    if (getSessionToken() !== token) return;
    incomingLogin.value = null;
    if (allow) {
      clearSession();
      showAuthentication("login");
    }
  });
  decidingLogin.value = false;
  void checkIncomingLogin();
}
function clearSession() {
  mobileNav.value = false;
  comparisonGeneration++;
  comparisonOpenGeneration++;
  comparisonLoading.value = false;
  comparisonCandidates.value = [];
  comparisonIds.value = [];
  selectedModels.value = [];
  selectedWeights.value = {};
  selectedSurvey.value = "";
  filters.value = emptyTaskFilters();
  total.value = 0;
  logged.value = false;
  accountRole.value = undefined;
  accountId.value = undefined;
  incomingLogin.value = null;
  notificationUnread.value = 0;
  communityFocusPost.value = undefined;
  communityProfileId.value = undefined;
  chatOpen.value = false;
  chatUnread.value = 0;
  supportUnread.value = 0;
  page.value = "surveys";
  profile.value = null;
  profileLoading.value = false;
  avatarRequest++;
  replaceAvatar("");
  forgetSession();
  images.value = [];
  surveys.value = [];
  records.value = [];
  result.value = null;
  resultDialog.value = false;
  comparison.value = [];
  compareDialog.value = false;
  stats.value = null;
}
function handleSessionExpired() {
  if (!logged.value) return;
  clearSession();
  showAuthentication("login");
  ElMessage.warning("登录已失效，请重新登录");
}
function handleSessionStorage(event: StorageEvent) {
  if (
    event.storageArea === localStorage &&
    (event.key === "marine-token" || event.key === null) &&
    getSessionToken() !== localStorage.getItem("marine-token")
  ) {
    handleSessionExpired();
  }
}
async function logout() {
  const token = getSessionToken();
  await run(async () => {
    await post("/auth/logout", {});
    if (getSessionToken() === token) clearSession();
  });
}
async function initialize() {
  const token = getSessionToken();
  await Promise.all([
    api("/auth/me").then((account) => {
      if (token === getSessionToken()) {
        username.value = account.username;
        accountRole.value = account.role;
        accountId.value = account.user_id;
      }
    }),
    run(loadProfile),
    refreshNotificationBadge(),
    loadSurveys(),
    loadModels(),
    api("/classes").then((v) => (classes.value = v)),
    loadBoards(),
  ]);
  await loadRecords();
}
function openProfile() {
  communityProfileId.value = undefined;
  navigate("profile");
  window.scrollTo(0, 0);
  if (!profile.value) void run(loadProfile);
}
function openCommunityProfile(userId: string) {
  communityProfileId.value = userId;
  navigate("profile");
  window.scrollTo(0, 0);
  if (userId === accountId.value && !profile.value) void run(loadProfile);
}
function openWorkspacePage(destination: string) {
  if (destination === "profile") {
    openProfile();
    return;
  }
  communityFocusPost.value = undefined;
  communityProfileId.value = undefined;
  navigate(destination);
}
function openCommunityPost(postId: string) {
  communityFocusPost.value = postId;
  navigate("community");
}
function returnToCommunity() {
  navigate("community");
  window.scrollTo(0, 0);
}
async function refreshNotificationBadge() {
  const token = getSessionToken();
  if (!logged.value || !token || document.hidden) return;
  const request = ++notificationRequest;
  try {
    const { unread } = await api("/notifications/unread-count");
    if (request === notificationRequest && token === getSessionToken()) {
      notificationUnread.value = unread;
    }
  } catch {
    // Retry on the next badge refresh.
  }
}
function checkVisibleSession() {
  void refreshNotificationBadge();
  void checkIncomingLogin();
}
async function refreshChatBadges() {
  const token = getSessionToken();
  if (!logged.value || !token || document.hidden || badgePollToken === token) return;
  if (!isAdmin.value && (!canUsePersonalChat.value || chatOpen.value)) return;
  const mode = isAdmin.value ? "support" : "chat";
  badgePollToken = token;
  try {
    const overview = await chatApi.overview(mode);
    if (token !== getSessionToken()) return;
    if (mode === "chat" && canUsePersonalChat.value && !chatOpen.value)
      chatUnread.value = unreadCount(overview);
    if (mode === "support" && isAdmin.value) supportUnread.value = unreadCount(overview);
  } catch {
    // The next poll can retry a failed unread count request.
  } finally {
    if (badgePollToken === token) badgePollToken = null;
  }
}
async function loadProfile() {
  if (profileLoading.value) return;
  const token = getSessionToken();
  profileLoading.value = true;
  try {
    const current: Profile = await api("/profile");
    if (token !== getSessionToken()) return;
    profile.value = current;
    await loadAvatar();
  } finally {
    if (token === getSessionToken()) profileLoading.value = false;
  }
}
async function loadAvatar() {
  const request = ++avatarRequest;
  if (!profile.value?.has_avatar) {
    replaceAvatar("");
    return;
  }
  const blob: Blob = await api("/profile/avatar", {
    headers: { Accept: "application/octet-stream" },
  });
  if (request === avatarRequest) replaceAvatar(URL.createObjectURL(blob));
}
function replaceAvatar(url: string) {
  if (avatarUrl.value) URL.revokeObjectURL(avatarUrl.value);
  avatarUrl.value = url;
}
function updateProfile(updated: Profile, avatarChanged: boolean) {
  if (updated.username !== profile.value?.username) return;
  profile.value = updated;
  if (avatarChanged) void run(loadAvatar);
}
async function loadSurveys() {
  surveys.value = await api("/surveys");
  if (!surveys.value.some((s) => s.id === selectedSurvey.value))
    selectedSurvey.value = surveys.value[0]?.id || "";
}
async function loadModels() {
  models.value = await api("/models");
  changeSelectedModels(
    selectedModels.value.filter((id) =>
      models.value.some((model) => model.id === id && model.can_infer),
    ),
  );
}
async function loadImages(preserveSelection = false) {
  const request = ++imagesRequest;
  const surveyId = selectedSurvey.value;
  const current: Row[] = surveyId ? await api(`/surveys/${surveyId}/images`) : [];
  if (request !== imagesRequest || surveyId !== selectedSurvey.value) return;
  images.value = current;
  selectedImages.value = preserveSelection
    ? selectedImages.value.filter((id) => current.some((image) => image.id === id))
    : [];
}
function newSurvey(item?: Row) {
  editingSurvey.value = item?.id || "";
  surveyForm.value = item
    ? clone(item)
    : { name: "", survey_date: null, location: "", description: "" };
  surveyDialog.value = true;
}
async function saveSurvey() {
  await run(async () => {
    const created = await api(
      "/surveys" + (editingSurvey.value ? "/" + editingSurvey.value : ""),
      {
        method: editingSurvey.value ? "PUT" : "POST",
        body: JSON.stringify(surveyForm.value),
      },
    );
    surveyDialog.value = false;
    await loadSurveys();
    selectedSurvey.value = created.id;
    ElMessage.success("调查已保存");
  });
}
async function deleteSurvey() {
  await run(async () => {
    await ElMessageBox.confirm(
      "删除调查会同时删除关联图片、任务、结果和复核记录。确认删除？",
      "删除调查",
      { type: "warning" },
    );
    await api(`/surveys/${selectedSurvey.value}`, { method: "DELETE" });
    await loadSurveys();
  });
}
async function deleteImage(image: Row) {
  if (deletingImage.value) return;
  const surveyId = selectedSurvey.value;
  deletingImage.value = image.id;
  try {
    const confirmed = await ElMessageBox.confirm(
      `删除「${image.original_name}」会一并删除这张图片的识别和复核记录。`,
      "删除图片",
      {
        type: "warning",
        confirmButtonText: "删除图片",
        cancelButtonText: "取消",
        confirmButtonClass: "el-button--danger",
      },
    ).catch(() => false);
    if (!confirmed) return;
    await run(async () => {
      await api(`/images/${encodeURIComponent(image.id)}`, { method: "DELETE" });
      ElMessage.success("图片已删除");
      if (selectedSurvey.value === surveyId) {
        images.value = images.value.filter((item) => item.id !== image.id);
        selectedImages.value = selectedImages.value.filter((id) => id !== image.id);
        await Promise.all([loadImages(true), loadStats()]);
      }
      if (page.value === "records") await loadRecords();
    });
  } finally {
    deletingImage.value = "";
  }
}
function uploadFile(surveyId: string, token: string, file: File, row: Row) {
  const data = new FormData();
  data.append("files", file);
  row.status = "上传中";
  return new Promise<Row | null>((resolve) => {
    const xhr = new XMLHttpRequest();
    const fail = (message: string) => {
      row.status = `失败：${message}`;
      resolve(null);
    };
    const unconfirmed = "服务器未确认，请刷新调查后再决定是否重试";
    xhr.open("POST", `/api/surveys/${encodeURIComponent(surveyId)}/images`);
    xhr.setRequestHeader("Authorization", `Bearer ${token}`);
    xhr.responseType = "json";
    xhr.timeout = 240_000;
    xhr.upload.onprogress = (event) => {
      if (event.lengthComputable && event.total)
        row.progress = Math.min(99, Math.round((event.loaded / event.total) * 100));
    };
    xhr.upload.onload = () => {
      row.progress = 100;
    };
    xhr.onload = () => {
      const response = xhr.response;
      if (xhr.status === 401) {
        expireSession(token);
        return fail("登录已失效，请重新登录");
      }
      if (xhr.status !== 200)
        return fail(typeof response?.error === "string" ? response.error : unconfirmed);
      const item = Array.isArray(response) ? response[0] : null;
      if (!item?.ok || !item.image?.id)
        return fail(typeof item?.error === "string" ? item.error : unconfirmed);
      row.progress = 100;
      row.status = "已完成";
      resolve(item.image);
    };
    xhr.onerror = () => fail(`网络连接中断，${unconfirmed}`);
    xhr.ontimeout = () => fail(`响应超时，${unconfirmed}`);
    xhr.onabort = () => fail(unconfirmed);
    xhr.send(data);
  });
}
async function chooseFiles(event: Event) {
  const surveyId = selectedSurvey.value;
  const token = getSessionToken();
  const input = event.target as HTMLInputElement;
  const files = Array.from(input.files || []);
  input.value = "";
  if (!files.length || uploading.value || !surveyId || !token) return;
  const entries = files.map((file) => {
    const valid = ["image/jpeg", "image/png"].includes(file.type)
      && file.size > 0 && file.size <= 10 * 1024 * 1024;
    const row = reactive({
      name: file.name,
      progress: 0,
      status: valid ? "等待上传" : "失败：请选择 10 MB 以内的 JPEG 或 PNG",
    });
    return { file, row, valid };
  });
  uploads.value.push(...entries.map(({ row }) => row));
  const pending = entries.filter(({ valid }) => valid);
  if (!pending.length) return;
  uploading.value = true;
  try {
    for (const { file, row } of pending) {
      if (getSessionToken() !== token) {
        row.status = "失败：登录状态已变化";
        continue;
      }
      const image = await uploadFile(surveyId, token, file, row);
      if (image && selectedSurvey.value === surveyId && getSessionToken() === token) {
        images.value = [image, ...images.value.filter((item) => item.id !== image.id)];
      }
    }
    if (selectedSurvey.value === surveyId && getSessionToken() === token) {
      await run(async () => {
        await loadImages(true);
        await loadStats();
      });
    }
  } finally {
    uploading.value = false;
  }
}
async function createTasks() {
  await run(async () => {
    if (selectedWeightChanged.value)
      throw new Error("模型权重已变化，请重新选择模型后开始识别");
    const expectedWeights = Object.fromEntries(
      selectedModels.value.map((id) => [id, { ...selectedWeights.value[id] }]),
    );
    const response = await post("/tasks", {
      image_ids: selectedImages.value,
      model_ids: selectedModels.value,
      confidence: confidence.value,
      expected_weights: expectedWeights,
    });
    const failures = response.children.filter(
      (c: Row) => !c.ok || c.task.status === "FAILED",
    );
    ElMessage({
      type: failures.length ? "warning" : "success",
      message: `已创建 ${response.children.filter((c: Row) => c.task?.id).length} 个子任务，${failures.length} 个未就绪或失败${failures.length ? "；" + (failures[0].error || failures[0].task?.error || "请检查模型运行状态") : ""}`,
    });
    if (failures.length) await loadModels();
    if (!response.children.some((c: Row) => c.task?.id)) return;
    page.value = "records";
    filters.value.survey_id = selectedSurvey.value;
    filters.value.page = 1;
    await loadRecords();
  });
}
async function loadRecords() {
  const params = new URLSearchParams();
  Object.entries(filters.value).forEach(([k, v]) => {
    if (v !== "" && v != null) params.set(k, String(v));
  });
  const response = await api("/tasks?" + params);
  records.value = response.items;
  total.value = response.total;
}
async function retry(task: Row) {
  await run(async () => {
    await post(`/tasks/${task.id}/retry`, {});
    await loadRecords();
    ElMessage.success("已重新排队");
  });
}
async function loadStats() {
  const request = ++statsRequest;
  const surveyId = selectedSurvey.value;
  if (!surveyId) {
    stats.value = null;
    return;
  }
  const current = await api(
    `/surveys/${surveyId}/stats?scope=${statScope.value}&include_diver=${includeDiver.value}`,
  );
  if (request !== statsRequest || surveyId !== selectedSurvey.value) return;
  stats.value = current;
  await nextTick();
  renderChart();
}
function renderChart() {
  if (!chartEl.value || !stats.value) return;
  if (!chart.value || chart.value.isDisposed())
    chart.value = echarts.init(chartEl.value);
  chart.value.setOption({
    tooltip: { trigger: "item" },
    color: [
      "#0f9e91",
      "#1e80a0",
      "#45b8b0",
      "#6599cf",
      "#96cfac",
      "#f1bf68",
      "#899cb1",
      "#e5977f",
      "#85ad55",
      "#b49ad5",
    ],
    series: [
      {
        type: "pie",
        radius: ["48%", "72%"],
        center: ["50%", "50%"],
        label: { show: false },
        data: stats.value.classes
          .filter((c: Row) => c.count > 0)
          .map((c: Row) => ({ name: c.name, value: c.count })),
      },
    ],
    graphic: [
      {
        type: "text",
        left: "center",
        top: "center",
        style: {
          text: String(
            stats.value.classes.reduce((a: number, c: Row) => a + c.count, 0),
          ),
          fill: "#163c4c",
          fontSize: 26,
          fontWeight: 700,
        },
      },
    ],
  });
}
async function openResult(id: string) {
  await run(async () => {
    result.value = await api("/results/" + id);
    editBoxes.value = clone(
      result.value!.review?.detections || result.value!.detections,
    );
    resultDialog.value = true;
    editing.value = false;
    boxFilter.value = null;
    showBoxes.value = true;
  });
}
async function saveReview(confirmed: boolean) {
  await run(async () => {
    if (!result.value) return;
    const saved: Row = await post(`/results/${result.value.id}/reviews`, {
      base_revision: result.value.review?.revision || 0,
      detections: editBoxes.value,
      confirmed,
    });
    result.value = saved;
    editBoxes.value = clone(saved.review.detections);
    editing.value = false;
    ElMessage.success(confirmed ? "已确认复核，统计已更新" : "复核草稿已保存");
    await Promise.all([loadRecords(), loadStats()]);
  });
}
async function compare(imageId: string) {
  const generation = ++comparisonOpenGeneration;
  await run(async () => {
    const response = await api(
      `/tasks?image_id=${imageId}&status=COMPLETED&size=100`,
    );
    if (generation !== comparisonOpenGeneration) return;
    const distinct: Row[] = [];
    for (const t of response.items)
      if (!distinct.some((v) => v.model_id === t.model_id)) distinct.push(t);
    if (distinct.length < 2) {
      ElMessage.info(
        "这张图片尚无两个不同模型的完成结果。请先选择两个已就绪模型创建任务。",
      );
      return;
    }
    comparisonCandidates.value = distinct;
    comparisonIds.value = distinct.slice(0, 2).map((v) => v.result_id);
    await chooseComparison();
    if (generation === comparisonOpenGeneration) compareDialog.value = true;
  });
}
async function exportSurvey() {
  await run(async () => {
    const blob = await api(
      `/surveys/${selectedSurvey.value}/export?scope=${statScope.value}`,
      { headers: { Accept: "application/octet-stream" } },
    );
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = `调查结果-${selectedSurvey.value}.zip`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  });
}
async function exportResult() {
  await run(async () => {
    if (!result.value) return;
    const blob = await api(
      `/surveys/${result.value.survey_id}/export?scope=${result.value.review ? "reviewed" : "original"}&result_id=${result.value.id}`,
      { headers: { Accept: "application/octet-stream" } },
    );
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = `识别结果-${result.value.id}.zip`;
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  });
}
async function modelDetail(id: string) {
  await run(async () => {
    detailModel.value = await api("/models/" + id);
  });
}
async function loadBoards() {
  boardList.value = await api("/leaderboards");
  if (!boardId.value) boardId.value = boardList.value[0]?.id || "";
  if (boardId.value) await rank();
}
async function rank() {
  if (!boardId.value) {
    ranking.value = null;
    return;
  }
  const weights: Row = {};
  if (rankingMode.value === "single")
    weights[
      singleMetric.value === "class_ap"
        ? `ap_${classAP.value}`
        : singleMetric.value
    ] = 1;
  else
    metricChoices.value.forEach(
      (key) =>
        (weights[key === "class_ap" ? `ap_${classAP.value}` : key] =
          metricWeights.value[key]),
    );
  if (!Object.values(weights).some((v) => Number(v) > 0)) {
    ElMessage.warning("请至少选择一个指标并设置正权重");
    return;
  }
  ranking.value = await post(`/leaderboards/${boardId.value}/rank`, {
    weights,
    visible_model_ids: visibleModelIds.value,
  });
}
function useModel(id: string, expected?: WeightIdentity) {
  const model = models.value.find((m) => m.id === id);
  const active = weightIdentity(model?.active_weight);
  if (
    !model?.can_infer ||
    !active ||
    (expected && !sameWeight(expected, active))
  ) {
    ElMessage.warning("此权重当前不可用于识别，请刷新状态后重新选择");
    return;
  }
  selectedModels.value = [id];
  selectedWeights.value = { [id]: { ...(expected || active) } };
  navigate("surveys");
  ElMessage.info(
    selectedImages.value.length
      ? `模型已选好，保留了 ${selectedImages.value.length} 张已选图片`
      : "模型已选好，勾选图片即可开始识别",
  );
}
function resized() {
  chart.value?.resize();
}
watch(selectedSurvey, () =>
  run(async () => {
    uploads.value = [];
    await Promise.all([loadImages(), loadStats()]);
  }),
);
watch([statScope, includeDiver], () => run(loadStats));
watch([logged, accountRole, chatOpen], refreshChatBadges);
watch(compareDialog, (open) => {
  if (!open) {
    comparisonGeneration++;
    comparisonOpenGeneration++;
    comparisonLoading.value = false;
    comparison.value = [];
  }
});
watch(page, async (p) => {
  if (p === "surveys") {
    await nextTick();
    chart.value?.dispose();
    chart.value = undefined;
    renderChart();
  }
  if (p === "records") await run(loadRecords);
  if (p === "models") await run(loadModels);
  if (p === "rankings") await run(loadBoards);
});
onMounted(() => {
  window.addEventListener("marine-unauthorized", handleSessionExpired);
  window.addEventListener("storage", handleSessionStorage);
  document.addEventListener("visibilitychange", checkVisibleSession);
  window.addEventListener("resize", resized);
  if (logged.value) run(initialize);
  void refreshChatBadges();
  void checkIncomingLogin();
  badgeTimer = setInterval(() => {
    void refreshChatBadges();
    void refreshNotificationBadge();
  }, 12000);
  timer = setInterval(async () => {
    void checkIncomingLogin();
    if (!logged.value || pollBusy) return;
    pollBusy = true;
    try {
      if (page.value === "records") await loadRecords();
      if (page.value === "surveys" && selectedSurvey.value) await loadStats();
    } catch {
    } finally {
      pollBusy = false;
    }
  }, 3000);
});
onUnmounted(() => {
  comparisonGeneration++;
  comparisonOpenGeneration++;
  clearInterval(timer);
  clearInterval(badgeTimer);
  chart.value?.dispose();
  avatarRequest++;
  replaceAvatar("");
  window.removeEventListener("marine-unauthorized", handleSessionExpired);
  window.removeEventListener("storage", handleSessionStorage);
  document.removeEventListener("visibilitychange", checkVisibleSession);
  window.removeEventListener("resize", resized);
});
</script>

<template>
  <main v-if="!logged" class="auth-layout">
    <section class="auth-story">
      <div class="brand">
        <span class="brand-symbol"><AppIcon name="waves" :size="29" /></span
        ><span>MarineLens</span>
      </div>
      <div class="auth-statement">
        <h1>看见海洋，<br />记录每一次发现。</h1>
      </div>
      <div class="auth-story-bottom">
        <el-button link @click="creditsOpen = true">素材来源</el-button>
      </div>
    </section>
    <section class="auth-card" :class="{ 'auth-card-verification': authMode !== 'login' }">
      <h2>{{ authMode === "reset" ? "找回密码" : registering ? "创建账户" : "登录工作台" }}</h2>
      <PasswordResetForm v-if="authMode === 'reset'" @back="showAuthentication('login')"
        @completed="showAuthentication('login')" />
      <el-form v-else @submit.prevent="authenticate" label-position="top" :disabled="busy">
        <el-form-item label="用户名">
          <el-input
            v-model="loginForm.username"
            autocomplete="username"
            :placeholder="registering ? '3–40 字：中文、字母、数字或下划线' : undefined"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="loginForm.password"
            type="password"
            show-password
            :autocomplete="registering ? 'new-password' : 'current-password'"
            :placeholder="registering ? '至少 8 个字符' : undefined"
          />
        </el-form-item>
        <EmailVerificationFields
          v-if="registering"
          v-model:email="registrationEmail.email"
          v-model:code="registrationEmail.code"
          code-endpoint="/auth/registration-code"
        />
        <el-button
          type="primary"
          class="full"
          native-type="submit"
          :loading="busy"
        >{{ registering ? "注册账户" : waitingForLogin ? "等待另一处确认" : "登录" }}</el-button>
      </el-form>
      <el-button
        v-if="authMode !== 'reset'"
        link
        class="auth-toggle"
        :disabled="busy"
        @click="showAuthentication(registering ? 'login' : 'register')"
      >
        {{ registering ? "已有账户，返回登录" : "还没有账户？注册" }}
      </el-button>
      <el-button
        v-if="authMode === 'login'"
        link
        class="auth-toggle"
        :disabled="busy"
        @click="showAuthentication('reset')"
      >忘记密码？</el-button>
    </section>
  </main>
  <div v-else class="app-layout" @keydown.esc="mobileNav = false">
    <button
      v-if="mobileNav"
      class="sidebar-backdrop"
      aria-label="收起导航"
      @click="mobileNav = false"
    ></button>
    <aside class="sidebar" :class="{ open: mobileNav }">
      <div class="brand">
        <span class="brand-symbol"><AppIcon name="waves" :size="28" /></span
        ><span>MarineLens</span>
      </div>
      <nav aria-label="主导航">
        <div v-for="group in navigation" :key="group.label" class="nav-group">
          <div class="sidebar-label">{{ group.label }}</div>
          <button
            v-for="item in group.items"
            :key="item.key"
            type="button"
            :class="{ active: page === item.key }"
            :aria-current="page === item.key ? 'page' : undefined"
            @click="openWorkspacePage(item.key)"
          >
            <AppIcon :name="item.key" /><span>{{ item.name }}</span
            ><span v-if="item.key === 'models'" class="nav-count">{{
              models.length
            }}</span>
            <span v-if="item.key === 'notifications' && notificationUnread" class="nav-count nav-unread"
              :aria-label="notificationUnread + ' 条未读通知'">{{ notificationUnread > 99 ? "99+" : notificationUnread }}</span>
          </button>
        </div>
        <div v-if="isAdmin" class="nav-group">
          <div class="sidebar-label">管理与维护</div>
          <button
            type="button"
            :class="{ active: page === 'admin' }"
            :aria-current="page === 'admin' ? 'page' : undefined"
            @click="openWorkspacePage('admin')"
          >
            <AppIcon name="admin" /><span>管理后台</span>
            <span v-if="supportUnread" class="nav-count nav-unread"
              :aria-label="supportUnread + ' 条未读消息'">{{ supportUnread > 99 ? "99+" : supportUnread }}</span>
          </button>
        </div>
      </nav>
      <div class="sidebar-foot">
        <div class="account">
          <button
            type="button"
            class="account-profile"
            aria-label="个人主页"
            @click="openProfile"
          >
            <span class="avatar">
              <img v-if="avatarUrl" :src="avatarUrl" alt="" />
              <template v-else>{{ avatarInitial }}</template>
            </span>
            <span class="account-name" :title="displayName">{{ displayName }}</span>
          </button>
          <el-button link @click="logout">退出</el-button>
        </div>
      </div>
    </aside>
    <div class="main-shell">
      <header class="topbar">
        <div class="topbar-breadcrumb">
          <button
            class="mobile-nav-button"
            aria-label="展开导航"
            :aria-expanded="mobileNav"
            @click="mobileNav = !mobileNav"
          >
            <AppIcon name="menu" /></button
          ><span>工作空间</span><span class="breadcrumb-slash">/</span
          ><strong>{{
            page === "profile"
              ? "个人主页"
              : page === "admin"
                ? "管理后台"
                : pageNames[page]
          }}</strong>
        </div>
        <div class="topbar-tools">
          <el-button v-if="page !== 'surveys'" @click="openWorkspacePage('surveys')"
            >返回工作台</el-button
          >
        </div>
        <div class="mobile-account">
          <button
            type="button"
            class="account-profile"
            aria-label="个人主页"
            @click="openProfile"
          >
            <span class="avatar">
              <img v-if="avatarUrl" :src="avatarUrl" alt="" />
              <template v-else>{{ avatarInitial }}</template>
            </span>
          </button>
          <el-button link @click="logout">退出</el-button>
        </div>
      </header>
      <div class="workspace">
        <div v-if="isFixture" class="fixture-banner">
          接口测试环境：名称含“接口夹具”的模型、固定框和示例指标仅验证软件流程，不代表实际识别或
          RUOD 实测效果。
        </div>
        <section v-if="page === 'surveys'">
          <div class="page-heading workspace-hero">
            <h1>调查工作台</h1>
            <el-button type="primary" @click="newSurvey()">新建调查</el-button>
          </div>
          <div v-if="!surveys.length" class="panel empty-state">
            <div class="empty-symbol">
              <AppIcon name="surveys" :size="38" />
            </div>
            <h2>建立你的第一次调查</h2>
            <el-button type="primary" @click="newSurvey()">创建调查</el-button>
          </div>
          <template v-else>
            <div class="workflow-steps" aria-label="识别操作流程">
              <span :class="{ done: images.length > 0 }"
                ><AppIcon name="upload" :size="18" />上传调查图片</span
              ><span :class="{ done: selectedModels.length > 0 }"
                ><AppIcon name="models" :size="18" />参考指标选择模型</span
              ><span :class="{ done: completed > 0 }"
                ><AppIcon name="records" :size="18" />识别与人工复核</span
              ><span :class="{ done: (stats?.confirmed || 0) > 0 }"
                ><AppIcon name="check" :size="18" />统计与导出</span
              >
            </div>
            <div class="survey-toolbar panel">
              <el-select
                v-model="selectedSurvey"
                aria-label="选择调查"
                style="width: 300px"
                ><el-option
                  v-for="s in surveys"
                  :key="s.id"
                  :label="s.name"
                  :value="s.id" /></el-select
              ><span class="muted"
                >{{ survey?.survey_date || "未填写日期" }} ·
                {{ survey?.location || "未填写地点" }}</span
              >
              <div class="spacer" />
              <el-button text @click="newSurvey(survey)">编辑调查</el-button
              ><el-button text type="danger" @click="deleteSurvey"
                >删除调查</el-button
              >
            </div>
            <div class="summary-grid">
              <article class="summary-card">
                <span>调查图片</span
                ><strong>{{ images.length }}<small> 张</small></strong>
              </article>
              <article class="summary-card">
                <span>已完成识别</span
                ><strong>{{ completed }}<small> 个任务</small></strong>
              </article>
              <article class="summary-card">
                <span>确认复核</span
                ><strong
                  >{{ stats?.confirmed || 0 }}<small> 个结果</small></strong
                >
              </article>
              <article class="summary-card teal">
                <span>可推理模型</span
                ><strong
                  >{{ readyModels.length
                  }}<small> / {{ models.length }}</small></strong
                >
              </article>
            </div>
            <div class="work-grid">
              <div class="panel image-work">
                <div class="panel-heading">
                  <div>
                    <h2>调查图片</h2>
                    <span class="muted">JPEG / PNG · 单张不超过 10 MB</span>
                  </div>
                  <label
                    class="el-button el-button--primary upload-label"
                    :class="{ 'is-disabled': uploading }"
                    >上传图片<input
                      type="file"
                      multiple
                      accept="image/jpeg,image/png"
                      :disabled="uploading"
                      @change="chooseFiles"
                  /></label>
                </div>
                <div v-if="uploads.length" class="upload-progress">
                  <div v-for="(u, i) in uploads" :key="i">
                    <span>{{ u.name }}</span
                    ><el-progress
                      :percentage="u.progress"
                      :status="
                        u.status.startsWith('失败')
                          ? 'exception'
                          : u.status === '已完成'
                            ? 'success'
                            : undefined
                      "
                    /><small>{{ u.status }}</small>
                  </div>
                  <el-button link :disabled="uploading" @click="uploads = []">收起上传记录</el-button>
                </div>
                <div v-if="!images.length" class="upload-empty">
                  <span class="upload-icon"
                    ><AppIcon name="upload" :size="32"
                  /></span>
                  <h3>暂无调查图片</h3>
                </div>
                <div v-else class="image-grid">
                  <article
                    v-for="im in images"
                    :key="im.id"
                    class="image-card"
                    :class="{ chosen: selectedImages.includes(im.id) }"
                  >
                    <div class="thumbnail">
                      <ProtectedImage :id="im.id" /><el-checkbox
                        v-model="selectedImages"
                        :value="im.id"
                        :aria-label="'选择 ' + im.original_name"
                      />
                      <el-button
                        class="image-delete-button"
                        type="danger"
                        plain
                        size="small"
                        :aria-label="'删除图片 ' + im.original_name"
                        :disabled="!!deletingImage"
                        @click="deleteImage(im)"
                      >删除图片</el-button>
                      <button class="compare-button" @click="compare(im.id)">
                        对比结果
                      </button>
                    </div>
                    <strong :title="im.original_name">{{
                      im.original_name
                    }}</strong
                    ><small
                      >{{ im.width }} × {{ im.height }} px</small
                    >
                  </article>
                </div>
                <div
                  class="inference-bar"
                  :class="{ 'has-selection': selectedImages.length > 0 }"
                >
                  <span class="selection-count"
                    >已选 <b>{{ selectedImages.length }}</b> 张</span
                  ><el-select
                    v-model="selectedModels"
                    @change="changeSelectedModels"
                    multiple
                    :multiple-limit="2"
                    placeholder="选择 1–2 个模型"
                    style="min-width: 220px; flex: 1"
                    aria-label="识别模型"
                    ><el-option
                      v-for="m in models"
                      :key="m.id"
                      :label="`${m.name} · ${m.state}`"
                      :value="m.id"
                      :disabled="!m.can_infer" /></el-select
                  >
                  <div class="inference-confidence">
                    <label for="confidence-threshold">置信度</label>
                    <el-input-number
                      id="confidence-threshold"
                      v-model="confidence"
                      :min="0"
                      :max="1"
                      :step="0.05"
                      :precision="2"
                      controls-position="right"
                      aria-label="置信度阈值"
                      style="width: 100px"
                    />
                  </div>
                  <el-button
                    type="primary"
                    :disabled="
                      !selectedImages.length ||
                      !selectedModels.length ||
                      selectedWeightChanged
                    "
                    @click="createTasks"
                    >开始识别</el-button
                  >
                </div>
                <div class="inference-help">
                  <el-button link @click="navigate('rankings')"
                    >查看模型评测</el-button
                  >
                </div>
                <p
                  v-if="selectedWeightChanged"
                  class="error-text small"
                  role="status"
                >
                  模型权重已变化。请移除并重新选择模型，确认当前版本后再识别。
                </p>
              </div>
              <aside class="panel stats-panel">
                <div class="panel-heading">
                  <h2>观察统计</h2>
                  <el-button
                    link
                    :disabled="!stats?.results"
                    @click="exportSurvey"
                    >导出 ZIP</el-button
                  >
                </div>
                <el-segmented
                  v-model="statScope"
                  :options="[
                    { label: '原始预测', value: 'original' },
                    { label: '复核版本', value: 'reviewed' },
                  ]"
                  block
                />
                <div ref="chartEl" class="chart" />
                <div class="class-counts">
                  <div
                    v-for="c in stats?.classes.filter((c: Row) => c.count > 0)"
                    :key="c.class_id"
                  >
                    <span>{{ c.name }}</span
                    ><strong>{{ c.count }}</strong>
                  </div>
                  <p
                    v-if="!stats?.classes.some((c: Row) => c.count)"
                    class="muted"
                  >
                    暂无目标记录
                  </p>
                </div>
                <el-checkbox v-model="includeDiver"
                  >包含潜水员（其他目标）</el-checkbox
                >
                <details v-if="stats?.note" class="per-image">
                  <summary>统计口径</summary>
                  <p class="muted small">{{ stats.note }}</p>
                  <p v-if="statScope === 'reviewed'" class="muted small">
                    复核版本含已保存草稿，已确认结果单独统计。
                  </p>
                </details>
                <p v-if="stats?.fixture_results" class="fixture-note">
                  含 {{ stats.fixture_results }} 份接口夹具结果。
                </p>
                <details class="per-image">
                  <summary>查看每张图片目标数量</summary>
                  <div v-for="(count, id) in stats?.per_image" :key="id">
                    {{
                      images.find((i) => i.id === id)?.original_name || id
                    }}：{{ count }}
                  </div>
                </details>
              </aside>
            </div>
          </template>
        </section>
        <ModelLibrary
          v-else-if="page === 'models'"
          :models="models"
          :classes="classes"
          @refresh="run(loadModels)"
          @detail="modelDetail"
          @use="useModel"
        />
        <section v-else-if="page === 'rankings'">
          <div class="page-heading">
            <h1>模型排行榜</h1>
          </div>
          <div v-if="!boardList.length" class="panel empty-state">
            <div class="empty-symbol">▥</div>
            <h2>暂无评测榜单</h2>
            <el-button @click="page = 'models'">查看模型准备状态</el-button>
          </div>
          <template v-else
            ><div class="panel ranking-controls">
              <label>榜单评测版本</label
              ><el-select
                v-model="boardId"
                @change="run(rank)"
                style="width: 100%"
                ><el-option
                  v-for="b in boardList"
                  :key="b.id"
                  :value="b.id"
                  :label="boardLabel(b)"
              /></el-select>
              <div class="ranking-display-filter">
                <span>展示模型</span
                ><el-select
                  v-model="visibleModelIds"
                  multiple
                  collapse-tags
                  clearable
                  placeholder="全部模型（筛选不改变评分参照）"
                  aria-label="筛选榜单模型"
                  @change="run(rank)"
                  ><el-option
                    v-for="m in models"
                    :key="m.id"
                    :value="m.id"
                    :label="m.name"
                /></el-select>
              </div>
              <div v-if="ranking?.context" class="benchmark-context">
                <el-tag
                  v-if="ranking.context.provenance === 'fixture'"
                  type="warning"
                  >接口测试指标</el-tag
                ><strong>{{ ranking.context.dataset.name }}</strong
                ><span
                  >数据版本 {{ ranking.context.dataset.id }} ·
                  {{ ranking.context.protocol.id }}</span
                ><span
                  >输入 {{ ranking.context.timing_conditions.imgsz }} / FP32 /
                  batch 1 ·
                  {{ ranking.context.timing_conditions.hardware }}</span
                >
              </div>
              <el-radio-group v-model="rankingMode" @change="run(rank)"
                ><el-radio-button value="single">单指标排名</el-radio-button
                ><el-radio-button value="composite"
                  >自选综合排名</el-radio-button
                ></el-radio-group
              >
              <div v-if="rankingMode === 'single'" class="metric-line">
                <el-select
                  v-model="singleMetric"
                  @change="run(rank)"
                  style="width: 240px"
                  ><el-option
                    v-for="(name, key) in metricNames"
                    :key="key"
                    :value="key"
                    :label="name" /></el-select
                ><span class="muted">{{
                  singleMetric === "latency_ms"
                    ? "耗时越低越好"
                    : "指标越高越好"
                }}</span>
              </div>
              <div v-else class="weight-grid">
                <div v-for="(name, key) in metricNames" :key="key">
                  <el-checkbox v-model="metricChoices" :value="key"
                    >{{ name
                    }}{{ key === "latency_ms" ? " ↓" : " ↑" }}</el-checkbox
                  ><el-input-number
                    v-model="metricWeights[key]"
                    :min="0"
                    :max="100"
                    :step="0.5"
                    :disabled="!metricChoices.includes(String(key))"
                    aria-label="指标权重"
                  />
                </div>
                <el-button type="primary" @click="run(rank)"
                  >应用权重</el-button
                >
              </div>
              <el-select
                v-if="
                  singleMetric === 'class_ap' ||
                  metricChoices.includes('class_ap')
                "
                v-model="classAP"
                @change="run(rank)"
                style="width: 200px"
                ><el-option
                  v-for="c in classes"
                  :key="c.id"
                  :value="c.id"
                  :label="c.chinese + ' AP50–95'"
              /></el-select>
            </div>
            <div class="panel">
              <el-table :data="ranking?.items"
                ><el-table-column
                  prop="rank"
                  label="排名"
                  width="70"
                /><el-table-column label="模型 / 权重" min-width="170"
                  ><template #default="{ row }"
                    ><strong>{{
                      models.find((m) => m.id === row.model_id)?.name ||
                      row.model_id
                    }}</strong>
                    <div class="muted small">
                      {{ row.weight_version }}
                    </div></template
                  ></el-table-column
                ><el-table-column label="mAP50"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.map50)
                  }}</template></el-table-column
                ><el-table-column label="mAP50–95"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.map50_95)
                  }}</template></el-table-column
                ><el-table-column label="Precision"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.precision)
                  }}</template></el-table-column
                ><el-table-column label="Recall"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.recall)
                  }}</template></el-table-column
                ><el-table-column label="处理耗时"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.latency_ms, false)
                  }}</template></el-table-column
                ><el-table-column label="得分"
                  ><template #default="{ row }"
                    ><strong class="score">{{
                      row.score.toFixed(2)
                    }}</strong></template
                  ></el-table-column
                ><el-table-column
                  :label="className(classAP) + ' AP50–95'"
                  min-width="115"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.per_class_ap?.[classAP])
                  }}</template></el-table-column
                ><el-table-column label="操作" min-width="100" fixed="right"
                  ><template #default="{ row }"
                    ><el-button
                      link
                      type="primary"
                      :disabled="!!rankingSelectionReason(row)"
                      :title="
                        rankingSelectionReason(row) || '使用此评测对应的权重'
                      "
                      @click="useRankedModel(row)"
                      >用于识别</el-button
                    ><small v-if="rankingSelectionReason(row)" class="muted">{{
                      rankingSelectionReason(row)
                    }}</small></template
                  ></el-table-column
                ></el-table
              >
              <p v-if="ranking?.excluded.length" class="fixture-note">
                缺失所选指标而未参与排名：{{
                  ranking.excluded
                    .map(
                      (r: Row) =>
                        r.model_id + "（" + r.missing.join("、") + "）",
                    )
                    .join("；")
                }}
              </p>
              <details v-if="ranking" class="ranking-details">
                <summary>排名依据</summary>
                <p class="muted">同一榜单采用相同的数据版本、协议和计时条件。</p>
                <p class="muted">{{ ranking.explanation }}</p>
                <div class="bounds">
                  <div v-for="(b, key) in ranking.bounds" :key="key">
                    <strong>{{ key }}</strong>
                    <span>{{ b.direction === "lower" ? "越低越好" : "越高越好" }}</span>
                    <span>参照 {{ b.min }} – {{ b.max }}</span>
                    <span>权重 {{ (ranking.weights[key] * 100).toFixed(1) }}%</span>
                  </div>
                </div>
              </details>
            </div></template
          >
        </section>
        <AdminPanel
          v-else-if="page === 'admin' && isAdmin"
          :support-unread="supportUnread"
          @support-unread-change="supportUnread = $event"
          @models-changed="run(loadModels)"
        />
        <CommunityPanel v-else-if="page === 'community'" :focus-post="communityFocusPost"
          @open-profile="openCommunityProfile" />
        <NotificationCenter
          v-else-if="page === 'notifications'"
          @open-post="openCommunityPost"
          @changed="refreshNotificationBadge"
        />
        <template v-else-if="page === 'profile'">
          <ProfilePanel
            v-if="visitingProfileId || profile"
            :key="visitingProfileId ?? 'self'"
            :owner-profile="visitingProfileId ? undefined : (profile ?? undefined)"
            :avatar-url="visitingProfileId ? undefined : avatarUrl"
            :user-id="visitingProfileId ?? accountId"
            :from-community="!!communityProfileId"
            :can-close-account="!visitingProfileId && accountRole === 'USER'"
            @saved="updateProfile"
            @open-post="openCommunityPost"
            @open-profile="openCommunityProfile"
            @account-closed="clearSession"
            @password-recovered="clearSession"
            @back="returnToCommunity"
          />
          <div v-else class="panel">
            <span v-if="profileLoading">正在加载个人资料…</span>
            <el-button v-else @click="run(loadProfile)">重新加载资料</el-button>
          </div>
        </template>
        <section v-else>
          <div class="page-heading">
            <h1>识别记录</h1>
            <el-button @click="run(loadRecords)">刷新</el-button>
          </div>
          <div class="panel">
            <div class="filter-grid">
              <el-select
                v-model="filters.survey_id"
                clearable
                placeholder="全部调查"
                ><el-option
                  v-for="s in surveys"
                  :key="s.id"
                  :value="s.id"
                  :label="s.name" /></el-select
              ><el-select
                v-model="filters.model_id"
                clearable
                placeholder="全部模型"
                ><el-option
                  v-for="m in models"
                  :key="m.id"
                  :value="m.id"
                  :label="m.name" /></el-select
              ><el-select
                v-model="filters.class_id"
                clearable
                placeholder="全部类别"
                ><el-option
                  v-for="c in classes"
                  :key="c.id"
                  :value="String(c.id)"
                  :label="c.chinese" /></el-select
              ><el-select
                v-model="filters.status"
                clearable
                placeholder="全部任务状态"
                ><el-option
                  v-for="(name, key) in taskName"
                  :key="key"
                  :value="key"
                  :label="name" /></el-select
              ><el-select
                v-model="filters.review"
                clearable
                placeholder="全部复核状态"
                ><el-option label="已确认复核" value="confirmed" /><el-option
                  label="未确认复核"
                  value="unconfirmed" /></el-select
              ><el-date-picker
                v-model="filters.from"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                placeholder="开始时间"
              /><el-date-picker
                v-model="filters.to"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                placeholder="结束时间"
              /><el-button
                type="primary"
                @click="
                  filters.page = 1;
                  run(loadRecords);
                "
                >筛选</el-button
              >
            </div>
            <el-table :data="records" row-key="id"
              ><el-table-column label="图片" min-width="180"
                ><template #default="{ row }"
                  ><strong>{{ row.original_name }}</strong>
                  <div class="muted small">
                    {{ row.id.slice(0, 8) }} · 尝试 {{ row.attempts }} 次
                  </div></template
                ></el-table-column
              ><el-table-column label="模型" min-width="120"
                ><template #default="{ row }"
                  >{{
                    models.find((m) => m.id === row.model_id)?.name ||
                    row.model_id
                  }}
                  <div class="muted small">
                    {{ row.weight_version || "权重未就绪" }}
                  </div></template
                ></el-table-column
              ><el-table-column label="状态" width="105"
                ><template #default="{ row }"
                  ><el-tag :type="taskType(row.status)">{{
                    taskName[row.status]
                  }}</el-tag></template
                ></el-table-column
              ><el-table-column label="复核 / 来源" min-width="130"
                ><template #default="{ row }"
                  >{{
                    row.confirmed
                      ? "已确认 · v" + row.revision
                      : row.revision
                        ? "草稿 · v" + row.revision
                        : "未复核"
                  }}
                  <div v-if="row.provenance === 'fixture'" class="fixture-note">
                    人工接口夹具
                  </div></template
                ></el-table-column
              ><el-table-column label="错误 / 创建时间" min-width="190"
                ><template #default="{ row }"
                  ><span v-if="row.error" class="error-text">{{
                    row.error
                  }}</span>
                  <div class="muted small">
                    {{ new Date(row.created_at).toLocaleString("zh-CN") }}
                  </div></template
                ></el-table-column
              ><el-table-column label="操作" width="180"
                ><template #default="{ row }"
                  ><el-button
                    v-if="row.result_id"
                    link
                    type="primary"
                    @click="openResult(row.result_id)"
                    >查看与复核</el-button
                  ><el-button
                    v-if="row.result_id"
                    link
                    @click="compare(row.image_id)"
                    >对比</el-button
                  ><el-button
                    v-if="row.status === 'FAILED'"
                    link
                    type="primary"
                    @click="retry(row)"
                    >重试</el-button
                  ></template
                ></el-table-column
              ></el-table
            ><el-pagination
              v-model:current-page="filters.page"
              :page-size="filters.size"
              :total="total"
              layout="total, prev, pager, next"
              @current-change="run(loadRecords)"
            />
          </div>
        </section>
      </div>
    </div>
    <template v-if="canUsePersonalChat">
      <ChatLauncher v-show="!chatOpen" :unread="chatUnread" @open="chatOpen = true" />
      <ChatWindow
        :open="chatOpen"
        :page="page"
        initial-contact="admin"
        @close="chatOpen = false"
        @unread-change="chatUnread = $event"
      />
    </template>
    <el-dialog
      v-model="surveyDialog"
      :title="editingSurvey ? '编辑调查' : '新建调查'"
      width="520px"
      ><el-form label-position="top"
        ><el-form-item label="调查名称（必填）"
          ><el-input v-model="surveyForm.name" maxlength="120" /></el-form-item
        ><el-form-item label="调查日期"
          ><el-date-picker
            v-model="surveyForm.survey_date"
            value-format="YYYY-MM-DD"
            placeholder="可留空" /></el-form-item
        ><el-form-item label="地点"
          ><el-input
            v-model="surveyForm.location"
            maxlength="255"
            placeholder="可留空" /></el-form-item
        ><el-form-item label="调查说明"
          ><el-input
            v-model="surveyForm.description"
            type="textarea"
            :rows="3"
            maxlength="10000" /></el-form-item></el-form
      ><template #footer
        ><el-button @click="surveyDialog = false">取消</el-button
        ><el-button type="primary" @click="saveSurvey"
          >保存调查</el-button
        ></template
      ></el-dialog
    >
    <el-dialog
      v-model="resultDialog"
      title="识别结果与人工复核"
      width="min(1360px,96vw)"
      :close-on-click-modal="false"
      ><template v-if="result"
        ><div v-if="result.provenance === 'fixture'" class="fixture-banner">
          此结果来自人工接口夹具，仅用于验证页面、编辑和持久化。
        </div>
        <div class="result-meta">
          <strong>{{ result.original_name }}</strong
          ><span>{{ result.model_id }} · {{ result.weight_version }}</span
          ><span>{{ result.width }} × {{ result.height }} px</span
          ><span>本次处理 {{ fmt(result.elapsed_ms, false) }}</span
          ><el-tag :type="result.review?.confirmed ? 'success' : 'info'">{{
            result.review
              ? `复核 v${result.review.revision}${result.review.confirmed ? " 已确认" : " 草稿"}`
              : "原始预测"
          }}</el-tag>
        </div>
        <div class="result-tools">
          <el-switch v-model="showBoxes" active-text="显示框" /><el-select
            v-model="boxFilter"
            @clear="boxFilter = null"
            clearable
            placeholder="全部类别"
            style="width: 160px"
            ><el-option
              v-for="c in classes"
              :key="c.id"
              :value="c.id"
              :label="c.chinese" /></el-select
          ><span class="muted">共 {{ editBoxes.length }} 个目标</span
          ><el-tag
            v-for="c in resultCounts"
            :key="c.id"
            size="small"
            type="info"
            >{{ c.chinese }} {{ c.count }}</el-tag
          >
          <div class="spacer" />
          <el-button @click="editing = !editing">{{
            editing ? "结束编辑" : "编辑复核"
          }}</el-button
          ><el-button
            @click="
              editBoxes = clone(result.detections);
              editing = true;
            "
            >从原始预测重新复核</el-button
          >
        </div>
        <div class="result-grid">
          <BoxEditor
            :result="result"
            v-model="editBoxes"
            :editable="editing"
            :show-boxes="showBoxes"
            :filter-class="boxFilter"
          />
          <div class="box-list">
            <article v-for="(b, index) in editBoxes" :key="b.id">
              <div class="box-heading">
                <strong>{{ index + 1 }} · {{ className(b.class_id) }}</strong
                ><el-button
                  v-if="editing"
                  link
                  type="danger"
                  @click="editBoxes.splice(index, 1)"
                  >删除误检</el-button
                >
              </div>
              <el-select
                v-if="editing"
                v-model="b.class_id"
                aria-label="目标类别"
                ><el-option
                  v-for="c in classes"
                  :key="c.id"
                  :value="c.id"
                  :label="c.chinese"
              /></el-select>
              <p>
                {{
                  b.confidence == null
                    ? "人工新增 · 无置信度"
                    : `模型置信度 ${(b.confidence * 100).toFixed(2)}%`
                }}
              </p>
              <div v-if="editing" class="coordinate-inputs">
                <label v-for="(name, n) in ['x1', 'y1', 'x2', 'y2']" :key="name"
                  >{{ name
                  }}<el-input-number
                    v-model="b.xyxy[n]"
                    :controls="false"
                    :precision="1"
                    :min="0"
                    :max="n % 2 === 0 ? result.width : result.height"
                /></label>
              </div>
              <small v-else class="muted"
                >xyxy：{{
                  b.xyxy.map((n: number) => n.toFixed(1)).join(", ")
                }}</small
              >
            </article>
            <p v-if="!editBoxes.length" class="muted">
              暂无目标。可进入编辑并补充漏检框。
            </p>
          </div>
        </div>
        <details class="review-history">
          <summary>
            原始与复核历史（{{ result.reviews.length }} 个版本）
          </summary>
          <p>原始预测 {{ result.detections.length }} 个目标，始终保留。</p>
          <p v-for="rev in result.reviews" :key="rev.id">
            v{{ rev.revision }} · {{ rev.reviewer_name }} ·
            {{ new Date(rev.created_at).toLocaleString("zh-CN") }} ·
            {{ rev.confirmed ? "已确认" : "草稿" }} ·
            {{ rev.detections.length }} 个目标
          </p>
        </details></template
      ><template #footer
        ><el-button @click="resultDialog = false">关闭</el-button
        ><el-button v-if="result" @click="exportResult">导出本结果</el-button
        ><el-button v-if="result" @click="saveReview(false)"
          >保存复核草稿</el-button
        ><el-button v-if="result" type="primary" @click="saveReview(true)"
          >确认复核</el-button
        ></template
      ></el-dialog
    >
    <el-dialog
      v-model="compareDialog"
      title="同图双模型对比"
      width="min(1440px,96vw)"
      ><div class="comparison-toolbar">
        <span>选择同一张图的两份模型结果</span
        ><el-select
          v-model="comparisonIds"
          multiple
          :multiple-limit="2"
          aria-label="对比模型结果"
          @change="run(chooseComparison)"
          ><el-option
            v-for="item in comparisonCandidates"
            :key="item.result_id"
            :value="item.result_id"
            :label="
              (models.find((m) => m.id === item.model_id)?.name ||
                item.model_id) +
              ' · ' +
              item.weight_version
            "
        /></el-select>
      </div>
      <div v-if="comparison.length === 2" class="compare-grid">
        <article v-for="r in comparison" :key="r.id">
          <h2>
            {{ r.model_id }} <small>{{ r.weight_version }}</small>
          </h2>
          <el-tag v-if="r.provenance === 'fixture'" type="warning"
            >人工接口夹具</el-tag
          ><BoxEditor :result="r" :model-value="r.detections" />
          <p>
            原始预测 {{ r.detections.length }} 个目标 · 本次处理
            {{ fmt(r.elapsed_ms, false) }}
          </p>
          <el-button
            @click="
              compareDialog = false;
              openResult(r.id);
            "
            >打开结果与复核</el-button
          >
        </article>
      </div>
      <p v-else-if="comparisonLoading" class="muted" role="status">
        正在加载对比结果…
      </p>
      <el-empty v-else description="请选择两份不同模型的结果进行对比"
    /></el-dialog>
    <el-drawer
      :model-value="!!detailModel"
      @close="detailModel = null"
      title="模型与评测来源"
      size="min(700px,95vw)"
      ><template v-if="detailModel"
        ><h2>{{ detailModel.name }}</h2>
        <p>{{ detailModel.description }}</p>
        <el-descriptions :column="1" border
          ><el-descriptions-item label="家族 / 规模"
            >{{ detailModel.family }} /
            {{ detailModel.scale }}</el-descriptions-item
          ><el-descriptions-item label="状态">{{
            detailModel.state
          }}</el-descriptions-item
          ><el-descriptions-item label="初始化权重"
            >{{ detailModel.init_weight ? `${detailModel.init_weight}（非 RUOD 权重）` : '未填写' }}</el-descriptions-item
          ><el-descriptions-item label="实现来源"
            ><a
              v-if="detailModel.source_url"
              :href="detailModel.source_url"
              target="_blank"
              rel="noopener noreferrer"
              >官方说明</a
            ><span v-else>未填写</span></el-descriptions-item
          ></el-descriptions
        >
        <h3>权重版本</h3>
        <p v-if="!detailModel.weights.length" class="muted">
          尚无已登记 RUOD 权重。
        </p>
        <details v-for="w in detailModel.weights" :key="w.id">
          <summary>{{ w.version }} · {{ w.sha256?.slice(0, 12) }}</summary>
          <pre>{{ JSON.stringify(w.metadata, null, 2) }}</pre>
        </details>
        <h3>统一评测记录</h3>
        <p v-if="!detailModel.evaluations.length" class="muted">
          暂无评测记录。
        </p>
        <article
          v-for="e in detailModel.evaluations"
          :key="e.id"
          class="evaluation"
        >
          <strong>{{ e.dataset_name }} · {{ e.id }}</strong>
          <p>
            mAP50–95 {{ fmt(e.metrics.map50_95) }} · 处理耗时
            {{ fmt(e.metrics.latency_ms, false) }}
          </p>
          <details>
            <summary>数据划分、阈值、计时条件与运行来源</summary>
            <pre>{{
              JSON.stringify(
                {
                  dataset: e.dataset_id,
                  fingerprint: e.fingerprint,
                  protocol: e.definition,
                  metadata: e.metadata,
                },
                null,
                2,
              )
            }}</pre>
          </details>
        </article></template
      ></el-drawer
    >
  </div>
  <el-dialog
    :model-value="logged && !!incomingLogin"
    title="登录确认"
    width="min(460px,94vw)"
    :show-close="false"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
  >
    <p>有人正在尝试登录该账号。是否退出并允许对方登录？</p>
    <template #footer>
      <el-button :disabled="decidingLogin" @click="decideIncomingLogin(false)">拒绝</el-button>
      <el-button type="primary" :loading="decidingLogin" @click="decideIncomingLogin(true)">
        退出并允许登录
      </el-button>
    </template>
  </el-dialog>
  <el-dialog
    v-model="creditsOpen"
    title="设计与素材来源"
    width="min(560px,94vw)"
    ><p>
      界面结构参考海洋科研与生物资料网站的信息组织方式，结合本项目的识别、复核和归档流程重新设计。
    </p>
    <p>
      <a
        href="https://oceancensus.org/"
        target="_blank"
        rel="noopener noreferrer"
        >Ocean Census</a
      >
      ·
      <a
        href="https://www.mbari.org/education/animals-of-the-deep/"
        target="_blank"
        rel="noopener noreferrer"
        >MBARI</a
      >
    </p>
    <p>
      海洋背景摄影：<a
        href="https://unsplash.com/photos/Uu1CtKngEXY"
        target="_blank"
        rel="noopener noreferrer"
        >Naja Bertolt Jensen / Unsplash</a
      >。该摄影仅用于界面背景，不属于识别结果。
    </p></el-dialog
  >
</template>
