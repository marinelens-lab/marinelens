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
import * as echarts from "echarts";
import { api, post, notify, type Profile, type Row } from "./api";
import ProtectedImage from "./components/ProtectedImage.vue";
import BoxEditor from "./components/BoxEditor.vue";
import AdminPanel from "./components/AdminPanel.vue";
import ProfilePanel from "./components/ProfilePanel.vue";
import CommunityPanel from "./components/CommunityPanel.vue";
import NotificationCenter from "./components/NotificationCenter.vue";
import ChatLauncher from "./components/ChatLauncher.vue";
import ChatWindow from "./components/ChatWindow.vue";
import { chatApi, unreadCount } from "./chatApi";

const logged = ref(!!localStorage.getItem("marine-token")),
  username = ref(localStorage.getItem("marine-user") || "");
const profile = ref<Profile | null>(null);
const profileLoading = ref(false);
const avatarUrl = ref("");
const displayName = computed(() => profile.value?.display_name || username.value);
const avatarInitial = computed(() => Array.from(displayName.value)[0]?.toUpperCase() || "?");
let avatarRequest = 0;
const loginForm = ref({ username: "", password: "" }),
  registering = ref(false),
  busy = ref(false);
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
const surveyDialog = ref(false),
  editingSurvey = ref(""),
  surveyForm = ref<Row>({
    name: "",
    survey_date: null,
    location: "",
    description: "",
  });
const records = ref<Row[]>([]),
  total = ref(0),
  filters = ref<Row>({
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
async function authenticate() {
  busy.value = true;
  await run(async () => {
    if (registering.value) {
      await post("/auth/register", loginForm.value);
      ElMessage.success("注册成功，请登录");
      registering.value = false;
      return;
    }
    const user = await post("/auth/login", loginForm.value);
    localStorage.setItem("marine-token", user.token);
    localStorage.setItem("marine-user", user.username);
    username.value = user.username;
    accountRole.value = user.role;
    accountId.value = user.user_id;
    logged.value = true;
    loginForm.value.password = "";
    await initialize();
  });
  busy.value = false;
}
function clearSession() {
  logged.value = false;
  accountRole.value = undefined;
  accountId.value = undefined;
  notificationUnread.value = 0;
  communityFocusPost.value = undefined;
  chatOpen.value = false;
  chatUnread.value = 0;
  supportUnread.value = 0;
  page.value = "surveys";
  profile.value = null;
  profileLoading.value = false;
  avatarRequest++;
  replaceAvatar("");
  localStorage.removeItem("marine-token");
  localStorage.removeItem("marine-user");
  images.value = [];
  surveys.value = [];
  records.value = [];
  result.value = null;
  resultDialog.value = false;
  comparison.value = [];
  compareDialog.value = false;
  stats.value = null;
}
async function logout() {
  await run(async () => {
    await post("/auth/logout", {});
    clearSession();
  });
}
async function initialize() {
  const token = localStorage.getItem("marine-token");
  await Promise.all([
    api("/auth/me").then((account) => {
      if (token === localStorage.getItem("marine-token")) {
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
  page.value = "profile";
  if (!profile.value) void run(loadProfile);
}
function openWorkspacePage(destination: string) {
  communityFocusPost.value = undefined;
  page.value = destination;
}
function openCommunityPost(postId: string) {
  communityFocusPost.value = postId;
  page.value = "community";
}
async function refreshNotificationBadge() {
  const token = localStorage.getItem("marine-token");
  if (!logged.value || !token || document.hidden) return;
  const request = ++notificationRequest;
  try {
    const { unread } = await api("/notifications/unread-count");
    if (request === notificationRequest && token === localStorage.getItem("marine-token")) {
      notificationUnread.value = unread;
    }
  } catch {
    // Retry on the next badge refresh.
  }
}
async function refreshChatBadges() {
  const token = localStorage.getItem("marine-token");
  if (!logged.value || !token || document.hidden || badgePollToken === token) return;
  if (!isAdmin.value && (!canUsePersonalChat.value || chatOpen.value)) return;
  const mode = isAdmin.value ? "support" : "chat";
  badgePollToken = token;
  try {
    const overview = await chatApi.overview(mode);
    if (token !== localStorage.getItem("marine-token")) return;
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
  const token = localStorage.getItem("marine-token");
  profileLoading.value = true;
  try {
    const current: Profile = await api("/profile");
    if (token !== localStorage.getItem("marine-token")) return;
    profile.value = current;
    await loadAvatar();
  } finally {
    if (token === localStorage.getItem("marine-token")) profileLoading.value = false;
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
function updateProfile(updated: Profile) {
  if (profile.value) profile.value = { ...updated, has_avatar: profile.value.has_avatar };
}
function updateAvatar(hasAvatar: boolean) {
  if (!profile.value) return;
  profile.value.has_avatar = hasAvatar;
  void run(loadAvatar);
}
async function loadSurveys() {
  surveys.value = await api("/surveys");
  if (!surveys.value.some((s) => s.id === selectedSurvey.value))
    selectedSurvey.value = surveys.value[0]?.id || "";
}
async function loadModels() {
  models.value = await api("/models");
  selectedModels.value = selectedModels.value.filter((id) =>
    models.value.some((model) => model.id === id && model.can_infer),
  );
}
async function loadImages() {
  images.value = selectedSurvey.value
    ? await api(`/surveys/${selectedSurvey.value}/images`)
    : [];
  selectedImages.value = [];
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
async function chooseFiles(event: Event) {
  const surveyId = selectedSurvey.value;
  const input = event.target as HTMLInputElement,
    files = Array.from(input.files || []);
  input.value = "";
  const accepted: { file: File; row: Row }[] = [];
  for (const file of files) {
    const row: Row = reactive({
      name: file.name,
      progress: 0,
      status: "等待上传",
    });
    uploads.value.push(row);
    if (
      !["image/jpeg", "image/png"].includes(file.type) ||
      !file.size ||
      file.size > 10 * 1024 * 1024
    ) {
      row.status = "失败：仅支持 10MB 以内的 JPEG/PNG";
      continue;
    }
    accepted.push({ file, row });
  }
  for (let i = 0; i < accepted.length; i += 10) {
    const chunk = accepted.slice(i, i + 10),
      data = new FormData();
    chunk.forEach((v) => {
      data.append("files", v.file);
      v.row.status = "上传中";
    });
    await new Promise<void>((resolve) => {
      const xhr = new XMLHttpRequest();
      xhr.open("POST", `/api/surveys/${surveyId}/images`);
      xhr.setRequestHeader(
        "Authorization",
        `Bearer ${localStorage.getItem("marine-token")}`,
      );
      xhr.upload.onprogress = (e) => {
        if (e.lengthComputable)
          chunk.forEach(
            (v) => (v.row.progress = Math.round((e.loaded / e.total) * 100)),
          );
      };
      xhr.onload = () => {
        try {
          const response = JSON.parse(xhr.responseText);
          if (xhr.status !== 200) throw new Error(response.error || "上传失败");
          response.forEach((r: Row, j: number) => {
            chunk[j].row.status = r.ok ? "已完成" : `失败：${r.error}`;
            chunk[j].row.progress = r.ok ? 100 : 0;
          });
        } catch (e) {
          chunk.forEach(
            (v) =>
              (v.row.status = `失败：${e instanceof Error ? e.message : "请求异常"}`),
          );
        }
        resolve();
      };
      xhr.onerror = () => {
        chunk.forEach((v) => (v.row.status = "失败：网络连接中断"));
        resolve();
      };
      xhr.send(data);
    });
  }
  await run(async () => {
    await loadImages();
    await loadStats();
  });
}
async function createTasks() {
  await run(async () => {
    const response = await post("/tasks", {
      image_ids: selectedImages.value,
      model_ids: selectedModels.value,
      confidence: confidence.value,
    });
    const failures = response.children.filter(
      (c: Row) => !c.ok || c.task.status === "FAILED",
    );
    ElMessage({
      type: failures.length ? "warning" : "success",
      message: `已创建 ${response.children.length} 个子任务，${failures.length} 个未就绪或失败`,
    });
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
  if (!selectedSurvey.value) {
    stats.value = null;
    return;
  }
  stats.value = await api(
    `/surveys/${selectedSurvey.value}/stats?scope=${statScope.value}&include_diver=${includeDiver.value}`,
  );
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
  await run(async () => {
    const response = await api(
      `/tasks?image_id=${imageId}&status=COMPLETED&size=100`,
    );
    const distinct: Row[] = [];
    for (const t of response.items)
      if (!distinct.some((v) => v.model_id === t.model_id)) distinct.push(t);
    if (distinct.length < 2) {
      ElMessage.info(
        "这张图片尚无两个不同模型的完成结果。请先选择两个已就绪模型创建任务。",
      );
      return;
    }
    comparison.value = await Promise.all(
      distinct.slice(0, 2).map((v) => api("/results/" + v.result_id)),
    );
    compareDialog.value = true;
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
  ranking.value = await post(`/leaderboards/${boardId.value}/rank`, {
    weights,
  });
}
function useModel(id: string) {
  selectedModels.value = [id];
  page.value = "surveys";
  ElMessage.info("请勾选调查图片，再创建识别任务");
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
  window.addEventListener("marine-unauthorized", clearSession);
  window.addEventListener("resize", resized);
  if (logged.value) run(initialize);
  void refreshChatBadges();
  badgeTimer = setInterval(() => {
    void refreshChatBadges();
    void refreshNotificationBadge();
  }, 12000);
  timer = setInterval(async () => {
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
  clearInterval(timer);
  clearInterval(badgeTimer);
  chart.value?.dispose();
  avatarRequest++;
  replaceAvatar("");
  window.removeEventListener("marine-unauthorized", clearSession);
  window.removeEventListener("resize", resized);
});
</script>

<template>
  <main v-if="!logged" class="auth-layout">
    <section class="auth-story">
      <div class="brand">
        <svg viewBox="0 0 40 40">
          <path d="M4 23C10 6 29 6 35 23M4 28c7-8 12 8 20 0s10 0 12 0" /></svg
        >MarineLens
      </div>
      <span class="eyebrow">海洋调查 · 从图像到记录</span>
      <h1>看见海洋，<br />留下可复核的观察。</h1>
      <p>整理调查图片，比较检测结果，与团队一起建立有据可查的海洋生物资料。</p>
      <div class="auth-sea">
        <svg viewBox="0 0 600 200">
          <path
            d="M0 100Q150 0 300 100T600 100M0 130Q150 30 300 130T600 130M0 160Q150 60 300 160T600 160"
          />
        </svg>
      </div>
      <small>软件工程课程项目 · 首版</small>
    </section>
    <section class="auth-card">
      <span class="eyebrow">欢迎使用 MARINELENS</span>
      <h2>{{ registering ? "创建账户" : "登录工作台" }}</h2>
      <p class="muted">调查与识别记录保存在你的账户下。</p>
      <el-form @submit.prevent="authenticate" label-position="top"
        ><el-form-item label="用户名"
          ><el-input
            v-model="loginForm.username"
            autocomplete="username"
            placeholder="3–40 字：中文、字母、数字或下划线" /></el-form-item
        ><el-form-item label="密码"
          ><el-input
            v-model="loginForm.password"
            type="password"
            show-password
            :autocomplete="registering ? 'new-password' : 'current-password'"
            placeholder="至少 8 个字符" /></el-form-item
        ><el-button
          type="primary"
          class="full"
          native-type="submit"
          :loading="busy"
          >{{ registering ? "注册账户" : "登录" }}</el-button
        ></el-form
      ><el-button
        link
        class="auth-toggle"
        @click="registering = !registering"
        >{{
          registering ? "已有账户，返回登录" : "还没有账户？注册"
        }}</el-button
      >
    </section>
  </main>
  <div v-else class="app-layout">
    <aside class="sidebar">
      <div class="brand">
        <svg viewBox="0 0 40 40">
          <path d="M4 23C10 6 29 6 35 23M4 28c7-8 12 8 20 0s10 0 12 0" /></svg
        >MarineLens
      </div>
      <div class="sidebar-label">工作空间</div>
      <nav>
        <button
          v-for="(title, key) in pageNames"
          :key="key"
          type="button"
          :class="{ active: page === key }"
          :aria-current="page === key ? 'page' : undefined"
          @click="openWorkspacePage(String(key))"
        >
          <span class="nav-mark" aria-hidden="true">{{
            { surveys: "◫", models: "◈", rankings: "▥", records: "▤", community: "◎", notifications: "✉" }[
              key as string
            ]
          }}</span
          >{{ title }}
          <span
            v-if="key === 'notifications' && notificationUnread"
            class="nav-unread"
            :aria-label="`${notificationUnread} 条未读通知`"
          >{{ notificationUnread > 99 ? "99+" : notificationUnread }}</span>
        </button>
        <button v-if="isAdmin" type="button" :class="{ active: page === 'admin' }" @click="page = 'admin'">
          <span class="nav-mark" aria-hidden="true">⚙</span>管理后台
          <span v-if="supportUnread" class="nav-unread" :aria-label="`${supportUnread} 条未读`">
            {{ supportUnread > 99 ? "99+" : supportUnread }}
          </span>
        </button>
      </nav>
      <div class="sidebar-foot">
        <span class="version-label">首版 · 本地工作台</span>
        <p>RUOD · 十类目标<br />预测与人工复核分别留存</p>
        <div class="account">
          <button type="button" class="account-profile" aria-label="个人主页" @click="openProfile">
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
        <span>海洋生物识别与调查资料管理系统</span
        ><span class="muted">工作空间 / {{ page === 'profile' ? '个人主页' : page === 'admin' ? '管理后台' : pageNames[page] }}</span>
        <div class="mobile-account">
          <button type="button" class="account-profile" aria-label="个人主页" @click="openProfile">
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
          <div class="page-heading">
            <div>
              <span class="eyebrow">FIELDWORK / 调查资料</span>
              <h1>调查工作台</h1>
              <p class="muted">从一组水下图片开始，管理识别与复核全过程。</p>
            </div>
            <el-button type="primary" @click="newSurvey()">新建调查</el-button>
          </div>
          <div v-if="!surveys.length" class="panel empty-state">
            <div class="empty-symbol">≈</div>
            <h2>建立你的第一次调查</h2>
            <p>填写名称、时间与地点，再上传图片开始整理。</p>
            <el-button type="primary" @click="newSurvey()">创建调查</el-button>
          </div>
          <template v-else>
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
                >删除</el-button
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
                ><small v-if="!readyModels.length"
                  >完成 RUOD 训练并加载后启用</small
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
                  <label class="el-button el-button--primary upload-label"
                    >上传图片<input
                      type="file"
                      multiple
                      accept="image/jpeg,image/png"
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
                  <el-button link @click="uploads = []">收起上传记录</el-button>
                </div>
                <div v-if="!images.length" class="upload-empty">
                  <span>＋</span>
                  <h3>上传本次调查的图片</h3>
                  <p>原始文件、图片尺寸与所属调查会一并保存。</p>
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
                      /><button class="compare-button" @click="compare(im.id)">
                        对比结果
                      </button>
                    </div>
                    <strong :title="im.original_name">{{
                      im.original_name
                    }}</strong
                    ><small
                      >{{ im.width }} × {{ im.height }} px · 用户上传</small
                    >
                  </article>
                </div>
                <div class="inference-bar">
                  <span>已选 {{ selectedImages.length }} 张</span
                  ><el-select
                    v-model="selectedModels"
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
                  ><el-input-number
                    v-model="confidence"
                    :min="0"
                    :max="1"
                    :step="0.05"
                    :precision="2"
                    controls-position="right"
                    aria-label="置信度阈值"
                    style="width: 100px"
                  /><el-button
                    type="primary"
                    :disabled="!selectedImages.length || !selectedModels.length"
                    @click="createTasks"
                    >开始识别</el-button
                  >
                </div>
                <p class="muted small">
                  工作置信度
                  {{
                    confidence
                  }}。选两个模型可保存两份独立结果；实时任务耗时与离线基准耗时分别显示。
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
                <p class="muted small">{{ stats?.note }}</p>
                <p class="muted small">
                  {{
                    statScope === "reviewed"
                      ? "复核版本包含已保存草稿；确认数量单独统计。"
                      : "统计来源：检测服务原始预测。"
                  }}
                </p>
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
        <section v-else-if="page === 'models'">
          <div class="page-heading">
            <div>
              <span class="eyebrow">MODEL LIBRARY / 模型库</span>
              <h1>认识模型，再作选择</h1>
              <p class="muted">
                统一 Ultralytics 接口，独立记录模型规模、权重版本与实测来源。
              </p>
            </div>
            <el-button @click="run(loadModels)">刷新状态</el-button>
          </div>
          <div class="info-banner">
            正式识别需要登记并加载对应的 RUOD 权重。模型性能见已导入的统一评测记录。
          </div>
          <div class="panel">
            <el-table :data="models" row-key="id"
              ><el-table-column label="模型" min-width="190"
                ><template #default="{ row }"
                  ><strong>{{ row.name }}</strong>
                  <div class="muted small">
                    {{ row.family }} / {{ row.scale }}
                  </div></template
                ></el-table-column
              ><el-table-column label="状态" width="155"
                ><template #default="{ row }"
                  ><el-tag :type="row.can_infer ? 'success' : 'info'">{{
                    row.state
                  }}</el-tag></template
                ></el-table-column
              ><el-table-column label="权重版本" min-width="150"
                ><template #default="{ row }">{{
                  row.active_weight?.version || "尚未加载 RUOD 权重"
                }}</template></el-table-column
              ><el-table-column label="类别" width="140"
                ><template #default>RUOD 十类</template></el-table-column
              ><el-table-column label="操作" width="180"
                ><template #default="{ row }"
                  ><el-button link @click="modelDetail(row.id)">详情</el-button
                  ><el-button
                    link
                    type="primary"
                    :disabled="!row.can_infer"
                    @click="useModel(row.id)"
                    >用于识别</el-button
                  ></template
                ></el-table-column
              ></el-table
            >
          </div>
          <div class="panel class-reference">
            <h2>类别与统计范围</h2>
            <div class="class-chips">
              <el-tag
                v-for="c in classes"
                :key="c.id"
                :type="c.id === 6 ? 'info' : 'success'"
                >{{ c.chinese }} · {{ c.english }}</el-tag
              >
            </div>
            <p class="muted">
              类别编号以实际标注为准（0–9）。潜水员归入其他目标，默认不计入生物分布。
            </p>
          </div>
        </section>
        <section v-else-if="page === 'rankings'">
          <div class="page-heading">
            <div>
              <span class="eyebrow">BENCHMARK / 统一评测</span>
              <h1>按指标，选择适合的模型</h1>
              <p class="muted">
                排名只比较相同数据版本、协议与计时条件下的权重。
              </p>
            </div>
          </div>
          <div v-if="!boardList.length" class="panel empty-state">
            <div class="empty-symbol">▥</div>
            <h2>真实榜单待 GPU 评测</h2>
            <p>
              完成三个模型的 RUOD
              训练、统一评测和指标导入后，展示正式指标与排名。
            </p>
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
                  :label="b.id"
              /></el-select>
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
                ><el-table-column label="类别 AP"
                  ><template #default="{ row }">{{
                    fmt(row.metrics.per_class_ap?.[classAP])
                  }}</template></el-table-column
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
              <p class="muted">{{ ranking?.explanation }}</p>
              <div class="bounds">
                <div v-for="(b, key) in ranking?.bounds" :key="key">
                  <strong>{{ key }}</strong
                  ><span>{{
                    b.direction === "lower" ? "越低越好" : "越高越好"
                  }}</span
                  ><span>参照 {{ b.min }} – {{ b.max }}</span
                  ><span
                    >权重 {{ (ranking!.weights[key] * 100).toFixed(1) }}%</span
                  >
                </div>
              </div>
            </div></template
          >
        </section>
        <AdminPanel
          v-else-if="page === 'admin' && isAdmin"
          :support-unread="supportUnread"
          @support-unread-change="supportUnread = $event"
          @models-changed="run(loadModels)"
        />
        <CommunityPanel v-else-if="page === 'community'" :focus-post="communityFocusPost" />
        <NotificationCenter
          v-else-if="page === 'notifications'"
          @open-post="openCommunityPost"
          @changed="refreshNotificationBadge"
        />
        <template v-else-if="page === 'profile'">
          <ProfilePanel
            v-if="profile"
            :profile="profile"
            :avatar-url="avatarUrl"
            :user-id="accountId"
            @saved="updateProfile"
            @avatar-changed="updateAvatar"
            @open-post="openCommunityPost"
          />
          <div v-else class="panel">
            <span v-if="profileLoading">正在加载个人资料…</span>
            <el-button v-else @click="run(loadProfile)">重新加载资料</el-button>
          </div>
        </template>
        <section v-else>
          <div class="page-heading">
            <div>
              <span class="eyebrow">OBSERVATIONS / 识别记录</span>
              <h1>每一次判断，都有记录</h1>
              <p class="muted">
                持续保存任务状态、模型版本、原始结果与复核历史。
              </p>
            </div>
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
        <footer class="workspace-footer">
          MarineLens · 结果来源可查，人工复核可追溯。
        </footer>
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
      ><div class="compare-grid">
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
      </div></el-dialog
    >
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
          待完成统一评测；暂无精度、速度或场景优势结论。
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
</template>
