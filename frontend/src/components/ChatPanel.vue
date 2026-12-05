<script setup lang="ts">
import {
  computed,
  nextTick,
  onMounted,
  onUnmounted,
  reactive,
  ref,
  watch,
} from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { notify } from "../api";
import {
  chatApi,
  unreadCount,
  type ChatContact,
  type ChatMessage,
  type ChatMode,
  type ChatOverview,
  type ChatUser,
  type FriendRequest,
  type PublicAdminContact,
} from "../chatApi";
import ChatAvatar from "./ChatAvatar.vue";
import ChatIcon from "./ChatIcon.vue";

const props = withDefaults(
  defineProps<{
    mode?: ChatMode;
    initialContact?: string;
    visible?: boolean;
    page?: string;
  }>(),
  { mode: "chat", visible: true },
);
const emit = defineEmits<{ "unread-change": [total: number] }>();
const support = computed(() => props.mode === "support");
const overview = ref<ChatOverview>();
const connectionError = ref("");
const contactFilter = ref("");
const sidebar = ref<"contacts" | "requests">("contacts");
const activeId = ref("");
const active = computed(() =>
  overview.value?.contacts.find(({ id }) => id === activeId.value),
);
const timeline = ref<HTMLDivElement>();
const messages = ref<ChatMessage[]>([]);
const ready = ref(false);
const historyLoading = ref(false);
const olderLoading = ref(false);
const historyError = ref("");
const hasMore = ref(false);
const drafts = reactive<Record<string, string>>({});
const sendErrors = reactive<Record<string, string>>({});
const sending = reactive(new Set<string>());
const pendingActions = reactive(new Set<string>());
const unavailableAI = computed(
  () => active.value?.kind === "AI" && !overview.value?.aiConfigured,
);

const finderOpen = ref(false);
const userQuery = ref("");
const userResults = ref<ChatUser[]>([]);
const searchState = ref<"idle" | "loading" | "done">("idle");
const searchError = ref("");
const detailsOpen = ref(false);
const detailsLoading = ref(false);
const detailsError = ref("");
const publicAdmins = ref<PublicAdminContact[]>([]);
const publicChannels = [
  { key: "phone", label: "手机号" },
  { key: "wechat", label: "微信号" },
  { key: "qq", label: "QQ 号" },
] as const;

const contactGroups = computed(() => {
  const query = contactFilter.value.trim().toLocaleLowerCase();
  const contacts = (overview.value?.contacts ?? []).filter(
    ({ name, username }) =>
      name.toLocaleLowerCase().includes(query) ||
      username?.toLocaleLowerCase().includes(query),
  );
  if (support.value) return [{ label: "用户", contacts }];
  return [
    { label: "固定联系人", contacts: contacts.filter(({ fixed }) => fixed) },
    { label: "好友", contacts: contacts.filter(({ fixed }) => !fixed) },
  ].filter((group) => group.contacts.length);
});
const hasContacts = computed(() =>
  contactGroups.value.some((group) => group.contacts.length > 0),
);
const incoming = computed(() => overview.value?.incomingRequests ?? []);
const outgoing = computed(() => overview.value?.outgoingRequests ?? []);
const draft = computed({
  get: () => drafts[activeId.value] || "",
  set: (value: string) => {
    drafts[activeId.value] = value;
  },
});

const timeOnly = new Intl.DateTimeFormat("zh-CN", {
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});
const shortDate = new Intl.DateTimeFormat("zh-CN", {
  month: "numeric",
  day: "numeric",
});
const fullTime = new Intl.DateTimeFormat("zh-CN", {
  month: "short",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});
const messageLimit = 2000;
let mounted = false;
let pollTimer: number | undefined;
let pollGeneration = 0;
let selection = 0;
let overviewRequest = 0;
let searchRequest = 0;
let requestedContact = "";
let lastCheckedMessage: number | null = null;
const readThrough = new Map<string, number>();
const reading = new Set<string>();

function errorText(error: unknown) {
  return error instanceof Error ? error.message : "请求失败，请重试。";
}

function timeLabel(value: string, short = false) {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  if (date.toDateString() === new Date().toDateString())
    return timeOnly.format(date);
  return short ? shortDate.format(date) : fullTime.format(date);
}

function preview(contact: ChatContact) {
  if (contact.lastMessage) return contact.lastMessage;
  if (contact.kind === "ADMIN") return "咨询与问题反馈";
  if (contact.kind === "AI") return "提问或了解 MarineLens";
  return "暂无消息";
}

function chooseContact(id: string) {
  sidebar.value = "contacts";
  if (activeId.value === id) return;
  selection++;
  activeId.value = id;
  messages.value = [];
  ready.value = false;
  hasMore.value = false;
  historyLoading.value = false;
  olderLoading.value = false;
  historyError.value = "";
  lastCheckedMessage = null;
  if (id) void loadLatest();
}

function openRequestedContact() {
  if (
    requestedContact &&
    overview.value?.contacts.some(({ id }) => id === requestedContact)
  ) {
    chooseContact(requestedContact);
    requestedContact = "";
  }
}

function applyOverview(result: ChatOverview) {
  overview.value = result;
  emit("unread-change", unreadCount(result));
  if (
    activeId.value &&
    !result.contacts.some(({ id }) => id === activeId.value)
  )
    chooseContact("");
  openRequestedContact();
}

async function refreshOverview() {
  if (!props.visible) return;
  const request = ++overviewRequest;
  try {
    const result = await chatApi.overview(props.mode);
    if (!mounted || !props.visible || request !== overviewRequest) return;
    connectionError.value = "";
    applyOverview(result);
  } catch (error) {
    if (mounted && props.visible && request === overviewRequest)
      connectionError.value = errorText(error);
  }
}

function isCurrent(generation: number) {
  return mounted && generation === selection;
}

function mergeMessages(items: ChatMessage[]) {
  const merged = new Map(
    messages.value.map((message) => [message.id, message]),
  );
  for (const item of items) merged.set(item.id, item);
  messages.value = Array.from(merged.values()).sort(
    (first, second) => first.id - second.id,
  );
}

function isNearEnd() {
  const area = timeline.value;
  return !area || area.scrollHeight - area.scrollTop - area.clientHeight < 100;
}

async function showNewest(generation: number) {
  await nextTick();
  if (props.visible && isCurrent(generation) && timeline.value)
    timeline.value.scrollTop = timeline.value.scrollHeight;
}

async function markRead() {
  const contact = active.value;
  const largest = messages.value.at(-1)?.id;
  if (
    !contact?.unreadCount ||
    largest === undefined ||
    !props.visible ||
    document.hidden ||
    sidebar.value !== "contacts" ||
    reading.has(contact.id)
  )
    return;
  if (largest <= (readThrough.get(contact.id) ?? 0)) return;
  reading.add(contact.id);
  try {
    await chatApi.read(contact.id, largest);
    readThrough.set(contact.id, largest);
    if (!mounted || !overview.value) return;
    const current = overview.value.contacts.find(({ id }) => id === contact.id);
    if (current?.lastMessageId && current.lastMessageId <= largest) {
      applyOverview({
        ...overview.value,
        contacts: overview.value.contacts.map((item) =>
          item.id === contact.id ? { ...item, unreadCount: 0 } : item,
        ),
      });
    }
  } catch {
    // A later visible refresh can retry the read receipt.
  } finally {
    reading.delete(contact.id);
  }
}

async function loadLatest() {
  const contact = active.value;
  if (!contact || historyLoading.value) return;
  const generation = selection;
  historyLoading.value = true;
  historyError.value = "";
  try {
    const page = await chatApi.messages(contact.id);
    if (!isCurrent(generation)) return;
    const scrollToEnd = !ready.value || isNearEnd();
    const lastDisplayed = messages.value.at(-1);
    if (
      !ready.value ||
      (lastDisplayed && page.messages[0]?.id > lastDisplayed.id)
    ) {
      // A newer page can be disjoint if many messages arrived while the app was hidden.
      messages.value = page.messages;
      hasMore.value = page.hasMore;
    } else {
      mergeMessages(page.messages);
    }
    lastCheckedMessage = page.messages.at(-1)?.id ?? null;
    ready.value = true;
    if (scrollToEnd) await showNewest(generation);
    if (isCurrent(generation)) void markRead();
  } catch (error) {
    if (isCurrent(generation)) historyError.value = errorText(error);
  } finally {
    if (isCurrent(generation)) historyLoading.value = false;
  }
}

async function loadOlder() {
  const contact = active.value;
  const first = messages.value[0];
  if (!contact || !first || !hasMore.value || olderLoading.value) return;
  const generation = selection;
  olderLoading.value = true;
  try {
    const page = await chatApi.messages(contact.id, first.id);
    if (!isCurrent(generation)) return;
    const area = timeline.value;
    const previousHeight = area?.scrollHeight ?? 0;
    mergeMessages(page.messages);
    hasMore.value = page.hasMore;
    await nextTick();
    if (area && isCurrent(generation))
      area.scrollTop += area.scrollHeight - previousHeight;
  } catch (error) {
    if (isCurrent(generation)) notify(error);
  } finally {
    if (isCurrent(generation)) olderLoading.value = false;
  }
}

async function refresh() {
  if (!mounted || !props.visible || document.hidden) return;
  await refreshOverview();
  const contact = active.value;
  if (!mounted || !props.visible || document.hidden || !contact) return;
  if (
    !ready.value ||
    contact.lastMessageId !== lastCheckedMessage ||
    historyError.value
  ) {
    await loadLatest();
  } else {
    await markRead();
  }
}

async function poll(generation: number) {
  await refresh();
  if (generation === pollGeneration) {
    pollTimer = window.setTimeout(() => void poll(generation), 4500);
  }
}

function updatePolling() {
  window.clearTimeout(pollTimer);
  const generation = ++pollGeneration;
  if (mounted && props.visible && !document.hidden) void poll(generation);
}

watch(
  () => props.visible,
  (visible) => {
    if (!visible) {
      finderOpen.value = false;
      detailsOpen.value = false;
    }
    updatePolling();
  },
);

watch(
  () => props.initialContact,
  (id) => {
    requestedContact = id || "";
    openRequestedContact();
  },
  { immediate: true },
);

onMounted(() => {
  mounted = true;
  updatePolling();
  document.addEventListener("visibilitychange", updatePolling);
});
onUnmounted(() => {
  mounted = false;
  updatePolling();
  document.removeEventListener("visibilitychange", updatePolling);
});

async function sendMessage() {
  const contact = active.value;
  const text = draft.value.trim();
  if (
    !contact ||
    !text ||
    text.length > messageLimit ||
    sending.has(contact.id) ||
    unavailableAI.value
  )
    return;
  const id = contact.id;
  const submittedDraft = draft.value;
  sending.add(id);
  delete sendErrors[id];
  try {
    const response = await chatApi.send(id, text, props.page);
    if (!mounted) return;
    if (drafts[id] === submittedDraft) drafts[id] = "";
    if (response.replyError) sendErrors[id] = response.replyError;
    if (activeId.value === id) {
      mergeMessages(response.messages);
      await showNewest(selection);
    }
    void refresh();
  } catch (error) {
    if (mounted) sendErrors[id] = errorText(error);
  } finally {
    sending.delete(id);
  }
}

function submitOnEnter(event: KeyboardEvent) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return;
  event.preventDefault();
  void sendMessage();
}

function resetFinder() {
  searchRequest++;
  userQuery.value = "";
  userResults.value = [];
  searchState.value = "idle";
  searchError.value = "";
}

async function searchUsers() {
  const query = userQuery.value.trim();
  if (!query) return;
  const request = ++searchRequest;
  searchState.value = "loading";
  searchError.value = "";
  try {
    const result = await chatApi.users(query);
    if (mounted && request === searchRequest) userResults.value = result;
  } catch (error) {
    if (mounted && request === searchRequest)
      searchError.value = errorText(error);
  } finally {
    if (mounted && request === searchRequest) searchState.value = "done";
  }
}

async function requestFriend(user: ChatUser) {
  const key = user.userId;
  if (user.relationship !== "NONE" || pendingActions.has(key)) return;
  pendingActions.add(key);
  try {
    await chatApi.requestFriend(key);
    if (!mounted) return;
    user.relationship = "OUTGOING";
    await refreshOverview();
    ElMessage.success("好友申请已发送");
  } catch (error) {
    if (mounted) notify(error);
  } finally {
    pendingActions.delete(key);
  }
}

async function chooseSearchResult(user: ChatUser) {
  finderOpen.value = false;
  if (user.relationship === "FIXED") {
    chooseContact("admin");
    return;
  }
  if (user.relationship === "INCOMING") {
    sidebar.value = "requests";
    await refreshOverview();
    return;
  }
  let contact = overview.value?.contacts.find(
    (item) => item.userId === user.userId,
  );
  if (!contact) {
    await refreshOverview();
    contact = overview.value?.contacts.find(
      (item) => item.userId === user.userId,
    );
  }
  if (contact) chooseContact(contact.id);
}

async function decideRequest(
  request: FriendRequest,
  decision: "accept" | "reject",
) {
  const key = `request-${request.id}`;
  if (pendingActions.has(key)) return;
  pendingActions.add(key);
  try {
    await chatApi.decideRequest(request.id, decision);
    if (!mounted) return;
    await refreshOverview();
    ElMessage.success(decision === "accept" ? "已添加好友" : "已拒绝申请");
  } catch (error) {
    if (mounted) notify(error);
  } finally {
    pendingActions.delete(key);
  }
}

async function removeFriend(contact: ChatContact) {
  if (
    contact.fixed ||
    contact.kind !== "FRIEND" ||
    !contact.userId ||
    pendingActions.has(contact.id)
  )
    return;
  try {
    await ElMessageBox.confirm(
      `确定将「${contact.name}」从好友中移除？`,
      "删除好友",
      {
        confirmButtonText: "删除好友",
        cancelButtonText: "取消",
        type: "warning",
      },
    );
  } catch {
    return;
  }
  pendingActions.add(contact.id);
  try {
    await chatApi.removeFriend(contact.userId);
    if (!mounted) return;
    if (activeId.value === contact.id) chooseContact("");
    delete drafts[contact.id];
    await refreshOverview();
    ElMessage.success("已删除好友");
  } catch (error) {
    if (mounted) notify(error);
  } finally {
    pendingActions.delete(contact.id);
  }
}

async function showAdminDetails() {
  detailsOpen.value = true;
  if (detailsLoading.value) return;
  detailsLoading.value = true;
  detailsError.value = "";
  try {
    publicAdmins.value = await chatApi.adminContacts();
  } catch (error) {
    detailsError.value = errorText(error);
  } finally {
    detailsLoading.value = false;
  }
}

async function copyContact(value: string) {
  try {
    await navigator.clipboard.writeText(value);
    ElMessage.success("已复制");
  } catch {
    ElMessage.info("可选中号码手动复制");
  }
}
</script>

<template>
  <section
    class="ml-chat"
    :class="{
      'has-conversation': active && sidebar === 'contacts',
      'is-support': support,
    }"
    :aria-label="support ? '管理员聊天收件箱' : 'ML Chat'"
  >
    <aside class="chat-sidebar" aria-label="联系人列表">
      <div class="chat-title">
        <span class="chat-title-mark"
          ><ChatIcon :name="support ? 'admin' : 'chat'"
        /></span>
        <h2>{{ support ? "管理员会话" : "ML Chat" }}</h2>
      </div>
      <div class="chat-tools">
        <label class="chat-search">
          <ChatIcon name="search" />
          <input
            v-model="contactFilter"
            type="search"
            :placeholder="support ? '搜索用户' : '搜索联系人'"
            aria-label="筛选联系人"
          />
        </label>
        <button
          v-if="!support"
          class="chat-add"
          type="button"
          title="添加好友"
          aria-label="添加好友"
          @click="finderOpen = true"
        >
          <ChatIcon name="add" />
        </button>
      </div>
      <div v-if="!support" class="chat-nav" aria-label="联系人和好友申请">
        <button
          type="button"
          :aria-pressed="sidebar === 'contacts'"
          @click="sidebar = 'contacts'"
        >
          联系人
        </button>
        <button
          type="button"
          :aria-pressed="sidebar === 'requests'"
          @click="sidebar = 'requests'"
        >
          好友申请
          <span v-if="incoming.length" class="chat-count">{{
            incoming.length
          }}</span>
        </button>
      </div>

      <div v-if="connectionError" class="chat-status" role="status">
        <span>{{ connectionError }}</span>
        <button type="button" @click="refresh">重试</button>
      </div>
      <div v-if="!overview && !connectionError" class="chat-hint" role="status">
        正在加载联系人…
      </div>

      <div v-if="overview && sidebar === 'contacts'" class="chat-list">
        <p v-if="!hasContacts" class="chat-hint">
          {{ contactFilter.trim() ? "暂无匹配联系人。" : "暂无用户咨询。" }}
        </p>
        <section
          v-for="group in contactGroups"
          :key="group.label"
          class="chat-group"
        >
          <h3 v-if="group.contacts.length && !support">{{ group.label }}</h3>
          <button
            v-for="contact in group.contacts"
            :key="contact.id"
            type="button"
            class="chat-contact"
            :aria-current="contact.id === activeId ? 'true' : undefined"
            :aria-label="
              contact.unreadCount
                ? `${contact.name}，${contact.unreadCount} 条未读消息`
                : contact.name
            "
            @click="chooseContact(contact.id)"
          >
            <ChatAvatar
              :name="contact.name"
              :kind="contact.kind"
              :user-id="contact.userId"
              :has-avatar="contact.hasAvatar"
            />
            <span class="chat-contact-content">
              <span class="chat-contact-row">
                <strong>{{ contact.name }}</strong>
                <time
                  v-if="contact.lastMessageAt"
                  :datetime="contact.lastMessageAt"
                  >{{ timeLabel(contact.lastMessageAt, true) }}</time
                >
              </span>
              <span class="chat-contact-row">
                <span class="chat-preview">{{ preview(contact) }}</span>
                <span v-if="contact.unreadCount" class="chat-count">{{
                  contact.unreadCount > 99 ? "99+" : contact.unreadCount
                }}</span>
              </span>
            </span>
          </button>
        </section>
      </div>

      <div v-if="overview && sidebar === 'requests'" class="chat-list">
        <p v-if="!incoming.length && !outgoing.length" class="chat-hint">
          暂无好友申请。
        </p>
        <section v-if="incoming.length" class="chat-group">
          <h3>收到的申请</h3>
          <article
            v-for="request in incoming"
            :key="request.id"
            class="chat-request"
          >
            <div class="chat-person">
              <ChatAvatar
                :name="request.name"
                :user-id="request.userId"
                :has-avatar="request.hasAvatar"
              />
              <div class="chat-identity">
                <strong>{{ request.name }}</strong
                ><small>@{{ request.username }}</small>
              </div>
            </div>
            <div class="chat-request-actions">
              <el-button
                size="small"
                :disabled="pendingActions.has(`request-${request.id}`)"
                @click="decideRequest(request, 'reject')"
                >拒绝</el-button
              >
              <el-button
                size="small"
                type="primary"
                :disabled="pendingActions.has(`request-${request.id}`)"
                @click="decideRequest(request, 'accept')"
                >接受</el-button
              >
            </div>
          </article>
        </section>
        <section v-if="outgoing.length" class="chat-group">
          <h3>发出的申请</h3>
          <article
            v-for="request in outgoing"
            :key="request.id"
            class="chat-request"
          >
            <div class="chat-person">
              <ChatAvatar
                :name="request.name"
                :user-id="request.userId"
                :has-avatar="request.hasAvatar"
              />
              <div class="chat-identity">
                <strong>{{ request.name }}</strong
                ><small>@{{ request.username }}</small>
              </div>
              <span class="chat-label">待确认</span>
            </div>
          </article>
        </section>
      </div>
    </aside>

    <div v-if="active && sidebar === 'contacts'" class="chat-conversation">
      <header class="chat-conversation-head">
        <button
          class="chat-back"
          type="button"
          aria-label="返回联系人"
          @click="chooseContact('')"
        >
          <ChatIcon name="back" />
        </button>
        <ChatAvatar
          :name="active.name"
          :kind="active.kind"
          :user-id="active.userId"
          :has-avatar="active.hasAvatar"
        />
        <div class="chat-identity">
          <strong>{{ active.name }}</strong>
          <small v-if="active.username">@{{ active.username }}</small>
        </div>
        <span v-if="active.fixed" class="chat-label">固定联系人</span>
        <button
          v-if="active.kind === 'ADMIN'"
          class="chat-head-action"
          type="button"
          @click="showAdminDetails"
        >
          公开联系方式
        </button>
        <button
          v-if="active.kind === 'FRIEND'"
          class="chat-head-action"
          type="button"
          :disabled="pendingActions.has(active.id)"
          @click="removeFriend(active)"
        >
          删除好友
        </button>
      </header>

      <div
        ref="timeline"
        class="chat-history"
        tabindex="0"
        aria-label="聊天记录"
      >
        <div
          v-if="!ready && historyLoading"
          class="chat-history-note"
          role="status"
        >
          正在加载聊天记录…
        </div>
        <div
          v-if="historyError"
          class="chat-history-note chat-history-error"
          role="status"
        >
          {{ historyError }}
          <button type="button" @click="loadLatest">重试</button>
        </div>
        <div v-if="hasMore" class="chat-history-note">
          <button type="button" :disabled="olderLoading" @click="loadOlder">
            {{ olderLoading ? "正在加载…" : "查看更早的消息" }}
          </button>
        </div>
        <p v-if="ready && !messages.length" class="chat-history-note">
          {{ support ? "该用户尚无消息。" : "发送第一条消息，开始聊天。" }}
        </p>
        <div class="chat-messages" role="log" aria-label="消息">
          <article
            v-for="message in messages"
            :key="message.id"
            class="chat-message"
            :class="{ 'is-mine': message.mine }"
          >
            <div class="chat-message-meta">
              <span>{{ message.mine ? "我" : active.name }}</span>
              <time :datetime="message.createdAt">{{
                timeLabel(message.createdAt)
              }}</time>
            </div>
            <p>{{ message.text }}</p>
          </article>
        </div>
      </div>

      <form class="chat-composer" @submit.prevent="sendMessage">
        <p v-if="sendErrors[activeId]" class="chat-send-error" role="alert">
          {{ sendErrors[activeId] }}
        </p>
        <p v-else-if="unavailableAI" class="chat-ai-status" role="status">
          AI 助手尚未启用，请联系管理员。
        </p>
        <p
          v-else-if="active.kind === 'AI' && sending.has(activeId)"
          class="chat-ai-status"
          role="status"
        >
          AI 助手正在回复…
        </p>
        <textarea
          v-model="draft"
          rows="2"
          :maxlength="messageLimit"
          :disabled="unavailableAI"
          aria-label="消息内容"
          placeholder="输入文字消息"
          @keydown.enter="submitOnEnter"
        />
        <div class="chat-composer-tools">
          <small class="chat-keyboard">Enter 发送 · Shift + Enter 换行</small>
          <small v-if="draft.length" class="chat-length"
            >{{ draft.length }}/{{ messageLimit }}</small
          >
          <el-button
            type="primary"
            native-type="submit"
            :loading="sending.has(activeId)"
            :disabled="!draft.trim() || unavailableAI"
          >
            <ChatIcon name="send" /> 发送
          </el-button>
        </div>
      </form>
    </div>

    <div v-else class="chat-empty">
      <span class="chat-empty-mark"
        ><ChatIcon :name="support ? 'admin' : 'chat'"
      /></span>
      <h3>{{ support ? "选择一条用户会话" : "选择一位联系人" }}</h3>
      <p>
        {{
          support
            ? "查看咨询记录并回复用户。"
            : "点击左侧的联系人，查看消息或开始聊天。"
        }}
      </p>
    </div>
  </section>

  <el-dialog
    v-if="!support"
    v-model="finderOpen"
    title="添加好友"
    width="min(460px, 92vw)"
    append-to-body
    @closed="resetFinder"
  >
    <form class="chat-find-form" @submit.prevent="searchUsers">
      <label class="chat-search">
        <ChatIcon name="search" />
        <input
          v-model="userQuery"
          type="search"
          aria-label="按用户名或昵称搜索"
          placeholder="输入用户名或昵称"
          maxlength="100"
        />
      </label>
      <el-button
        type="primary"
        native-type="submit"
        :loading="searchState === 'loading'"
        :disabled="!userQuery.trim()"
        >搜索</el-button
      >
    </form>
    <p v-if="searchError" class="chat-send-error" role="alert">
      {{ searchError }}
    </p>
    <p
      v-else-if="searchState === 'done' && !userResults.length"
      class="chat-hint"
    >
      未找到匹配的用户。
    </p>
    <div v-else-if="searchState === 'done'" class="chat-find-results">
      <article
        v-for="user in userResults"
        :key="user.userId"
        class="chat-person"
      >
        <ChatAvatar
          :name="user.name"
          :user-id="user.userId"
          :has-avatar="user.hasAvatar"
          :kind="user.relationship === 'FIXED' ? 'ADMIN' : undefined"
        />
        <div class="chat-identity">
          <strong>{{ user.name }}</strong>
          <small>@{{ user.username }}</small>
        </div>
        <el-button
          v-if="user.relationship === 'NONE'"
          size="small"
          type="primary"
          :loading="pendingActions.has(user.userId)"
          @click="requestFriend(user)"
          >发送申请</el-button
        >
        <template v-else-if="user.relationship === 'FRIEND' || user.relationship === 'FIXED'">
          <span class="chat-label">
            {{ user.relationship === "FIXED" ? "固定联系人" : "已是好友" }}
          </span>
          <el-button size="small" @click="chooseSearchResult(user)">发消息</el-button>
        </template>
        <el-button
          v-else-if="user.relationship === 'INCOMING'"
          size="small"
          @click="chooseSearchResult(user)"
          >查看申请</el-button
        >
        <span v-else class="chat-label">已申请</span>
      </article>
    </div>
  </el-dialog>

  <el-dialog
    v-if="!support"
    v-model="detailsOpen"
    title="管理员公开联系方式"
    width="min(460px, 92vw)"
    append-to-body
  >
    <p v-if="detailsLoading" class="chat-hint" role="status">
      正在加载联系方式…
    </p>
    <div v-else-if="detailsError" class="chat-status" role="status">
      {{ detailsError }}
      <button type="button" @click="showAdminDetails">重试</button>
    </div>
    <p v-else-if="!publicAdmins.length" class="chat-hint">
      管理员尚未填写公开联系方式。
    </p>
    <div v-else class="chat-admin-details">
      <article v-for="contact in publicAdmins" :key="contact.id">
        <div class="chat-person">
          <ChatAvatar :name="contact.name" kind="ADMIN" /><strong>{{
            contact.name
          }}</strong>
        </div>
        <p v-if="contact.note">{{ contact.note }}</p>
        <dl>
          <template v-for="channel in publicChannels" :key="channel.key">
            <div v-if="contact[channel.key]">
              <dt>{{ channel.label }}</dt>
              <dd>{{ contact[channel.key] }}</dd>
              <el-button
                link
                type="primary"
                :aria-label="`复制${channel.label}`"
                @click="copyContact(contact[channel.key])"
                >复制</el-button
              >
            </div>
          </template>
        </dl>
      </article>
    </div>
  </el-dialog>
</template>

<style scoped src="./ChatPanel.css"></style>
