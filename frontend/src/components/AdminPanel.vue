<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify } from "../api";
import AdminContactSettings from "./AdminContactSettings.vue";
import ModelManagement from "./ModelManagement.vue";

type Account = {
  id: string;
  username: string;
  account_role: "USER" | "ADMIN";
  enabled: boolean;
  created_at: string;
};

const emit = defineEmits<{ "models-changed": [] }>();
const props = defineProps<{ contactRequest: number }>();
const tab = ref("users");
watch(
  () => props.contactRequest,
  (request) => {
    tab.value = request > 0 ? "contact" : "users";
  },
  { immediate: true },
);
const users = ref<Account[]>([]);
const busy = ref(false);
const passwordUser = ref<Account | null>(null);
const password = ref("");

async function handle(action: () => Promise<void>) {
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
}

onMounted(() => handle(loadUsers));

async function toggleUser(user: Account) {
  if (user.enabled) {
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
      body: JSON.stringify({ enabled: !user.enabled }),
    });
    await loadUsers();
    ElMessage.success(user.enabled ? "账号已停用" : "账号已启用");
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
  <section>
    <div class="page-heading">
      <h1>管理后台</h1>
    </div>
    <div class="panel">
      <el-tabs v-model="tab">
        <el-tab-pane label="用户管理" name="users">
          <div class="admin-toolbar">
            <span>共 {{ users.length }} 个账号</span>
            <el-button :loading="busy" @click="handle(loadUsers)"
              >刷新</el-button
            >
          </div>
          <el-table :data="users" row-key="id" empty-text="暂无账号">
            <el-table-column prop="username" label="用户名" min-width="145" />
            <el-table-column label="角色" width="115">
              <template #default="{ row }">{{
                row.account_role === "ADMIN" ? "管理员" : "普通用户"
              }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.enabled ? 'success' : 'info'">{{
                  row.enabled ? "已启用" : "已停用"
                }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="注册时间" min-width="165">
              <template #default="{ row }">{{
                new Date(row.created_at).toLocaleString("zh-CN")
              }}</template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <template v-if="row.account_role === 'USER'">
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
        </el-tab-pane>

        <el-tab-pane label="模型管理" name="models" lazy>
          <ModelManagement @models-changed="emit('models-changed')" />
        </el-tab-pane>
        <el-tab-pane label="联系设置" name="contact" lazy>
          <AdminContactSettings />
        </el-tab-pane>
      </el-tabs>
    </div>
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
.admin-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}
.model-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(210px, 100%), 1fr));
  column-gap: 16px;
}
</style>
