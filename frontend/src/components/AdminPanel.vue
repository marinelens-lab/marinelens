<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify } from "../api";
import AdminContactSettings from "./AdminContactSettings.vue";
import ModelManagement from "./ModelManagement.vue";
import ChatPanel from "./ChatPanel.vue";

type Account = {
  id: string;
  username: string;
  account_role: "USER" | "ADMIN";
  enabled: boolean;
  created_at: string;
  closed_at: string | null;
};

defineProps<{ supportUnread?: number }>();
const emit = defineEmits<{
  "models-changed": [];
  "support-unread-change": [count: number];
}>();

const sections = [
  { id: "users", label: "用户管理" },
  { id: "support", label: "用户会话" },
  { id: "contact", label: "联系设置" },
  { id: "models", label: "模型管理" },
] as const;
const section = ref<(typeof sections)[number]["id"]>("users");

const users = ref<Account[]>([]);
const search = ref("");
const visibleUsers = computed(() => {
  const query = search.value.trim().toLowerCase();
  return users.value.filter((user) =>
    user.username.toLowerCase().includes(query),
  );
});
const busy = ref(false);
const usersReady = ref(false);
const passwordUser = ref<Account | null>(null);
const password = ref("");

async function handle(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  try {
    await action();
  } catch (error) {
    notify(error);
  } finally {
    busy.value = false;
  }
}

async function loadUsers() {
  users.value = await api("/admin/users");
  usersReady.value = true;
}

onMounted(() => handle(loadUsers));

async function toggleUser(user: Account) {
  const enabled = !user.enabled;
  if (!enabled) {
    try {
      await ElMessageBox.confirm(
        `停用「${user.username}」后，该账号会退出并无法登录。`,
        "停用账号",
        {
          confirmButtonText: "停用",
          cancelButtonText: "取消",
          type: "warning",
        },
      );
    } catch {
      return;
    }
  }
  await handle(async () => {
    await api(`/admin/users/${user.id}/status`, {
      method: "PATCH",
      body: JSON.stringify({ enabled }),
    });
    user.enabled = enabled;
    ElMessage.success(enabled ? "账号已启用" : "账号已停用");
  });
}

function openPassword(user: Account) {
  password.value = "";
  passwordUser.value = user;
}

async function savePassword() {
  const user = passwordUser.value;
  if (!user || password.value.length < 8) return;
  await handle(async () => {
    await api(`/admin/users/${user.id}/password`, {
      method: "PUT",
      body: JSON.stringify({ password: password.value }),
    });
    passwordUser.value = null;
    password.value = "";
    ElMessage.success("密码已重置，该账号需重新登录");
  });
}
</script>

<template>
  <section class="admin-console" aria-labelledby="admin-heading">
    <div class="page-heading">
      <h1 id="admin-heading">管理后台</h1>
    </div>

    <nav class="admin-navigation" aria-label="管理功能">
      <button
        v-for="item in sections"
        :key="item.id"
        type="button"
        :aria-pressed="section === item.id"
        @click="section = item.id"
      >
        {{ item.label }}
        <span
          v-if="item.id === 'support' && supportUnread"
          class="unread-badge"
          :aria-label="`${supportUnread} 条未读消息`"
          >{{ supportUnread > 99 ? "99+" : supportUnread }}</span
        >
      </button>
    </nav>

    <section
      v-if="section === 'users'"
      class="panel user-panel"
      aria-labelledby="admin-users-heading"
    >
      <header class="panel-heading user-toolbar">
        <div>
          <h2 id="admin-users-heading">账号列表</h2>
          <span v-if="usersReady" class="muted"
            >共 {{ users.length }} 个账号</span
          >
        </div>
        <div class="user-tools">
          <el-input
            v-model="search"
            clearable
            placeholder="搜索用户名"
            aria-label="搜索用户名"
          />
          <el-button :loading="busy" @click="handle(loadUsers)">刷新</el-button>
        </div>
      </header>

      <el-table
        v-loading="busy && !usersReady"
        :data="visibleUsers"
        row-key="id"
        :empty-text="
          !usersReady
            ? '暂时无法读取账号'
            : search.trim()
              ? '未找到匹配的账号'
              : '暂无账号'
        "
      >
        <el-table-column
          prop="username"
          label="用户名"
          min-width="145"
          show-overflow-tooltip
        />
        <el-table-column label="角色" width="115">
          <template #default="{ row }">{{
            row.account_role === "ADMIN" ? "管理员" : "普通用户"
          }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.enabled ? 'success' : 'info'">{{
              row.closed_at ? "已注销" : (row.enabled ? "已启用" : "已停用")
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="注册时间" min-width="165">
          <template #default="{ row }">{{
            new Date(row.created_at).toLocaleString("zh-CN")
          }}</template>
        </el-table-column>
        <el-table-column fixed="right" label="操作" width="174">
          <template #default="{ row }">
            <template v-if="row.account_role === 'USER' && !row.closed_at">
              <el-button
                link
                :type="row.enabled ? 'danger' : 'primary'"
                :disabled="busy"
                @click="toggleUser(row)"
              >
                {{ row.enabled ? "停用" : "启用" }}
              </el-button>
              <el-button
                link
                type="primary"
                :disabled="busy"
                @click="openPassword(row)"
                >重置密码</el-button
              >
            </template>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <ChatPanel
      v-else-if="section === 'support'"
      mode="support"
      @unread-change="emit('support-unread-change', $event)"
    />
    <AdminContactSettings v-else-if="section === 'contact'" />
    <ModelManagement v-else @models-changed="emit('models-changed')" />
  </section>

  <el-dialog
    :model-value="!!passwordUser"
    title="重置密码"
    width="min(440px, 94vw)"
    @closed="password = ''"
    @update:model-value="passwordUser = $event ? passwordUser : null"
  >
    <el-form label-position="top" @submit.prevent="savePassword">
      <el-form-item :label="`${passwordUser?.username ?? ''} 的新密码`">
        <el-input
          v-model="password"
          type="password"
          show-password
          autocomplete="new-password"
          aria-label="新密码"
          placeholder="8–128 个字符"
          maxlength="128"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="passwordUser = null">取消</el-button>
      <el-button
        type="primary"
        :loading="busy"
        :disabled="password.length < 8"
        @click="savePassword"
        >保存密码</el-button
      >
    </template>
  </el-dialog>
</template>

<style scoped>
.admin-console {
  min-width: 0;
}
.admin-console > .page-heading {
  margin-bottom: 18px;
}
.admin-navigation {
  display: flex;
  flex-wrap: wrap;
  width: fit-content;
  gap: 4px;
  padding: 5px;
  margin-bottom: 18px;
  border: 1px solid #dce8eb;
  border-radius: 11px;
  background: #eaf1f3;
}
.admin-navigation button {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 40px;
  padding: 7px 18px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: #425e6b;
  font-size: 14px;
  font-weight: 600;
}
.admin-navigation button:hover {
  background: #dfecee;
}
.admin-navigation button[aria-pressed="true"] {
  color: #086965;
  background: #fff;
  box-shadow: 0 2px 5px #12394b16;
}
.admin-navigation button:focus-visible {
  outline: 2px solid #087f7b;
  outline-offset: 2px;
}
.unread-badge {
  min-width: 19px;
  padding: 0 5px;
  border-radius: 12px;
  background: #086965;
  color: #fff;
  font-size: 11px;
  text-align: center;
  line-height: 19px;
}
.user-toolbar,
.user-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}
.user-tools {
  gap: 8px;
}
.user-tools .el-input {
  width: 185px;
}
@media (max-width: 620px) {
  .admin-navigation {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    width: 100%;
  }
  .admin-navigation button {
    padding-inline: 8px;
  }
  .user-panel {
    padding: 16px;
  }
}
</style>
