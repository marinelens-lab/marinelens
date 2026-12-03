<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify } from "../api";
import AdminContactSettings from "./AdminContactSettings.vue";

type Account = {
  id: string;
  username: string;
  account_role: "USER" | "ADMIN";
  enabled: boolean;
  created_at: string;
};

type ModelFields = {
  id: string;
  name: string;
  adapter: "YOLO" | "RTDETR";
  family: string;
  scale: string;
  source_url: string;
  init_weight: string;
  description: string;
};
type CatalogModel = ModelFields & { active: boolean };

const emit = defineEmits<{ "models-changed": [] }>();
const props = defineProps<{ contactRequest: number }>();
const tab = ref("users");
watch(() => props.contactRequest, (request) => { tab.value = request > 0 ? "contact" : "users"; }, { immediate: true });
const users = ref<Account[]>([]);
const models = ref<CatalogModel[]>([]);
const busy = ref(false);
const passwordUser = ref<Account | null>(null);
const password = ref("");
const modelDialog = ref(false);
const editingModel = ref(false);

function emptyModel(): ModelFields {
  return {
    id: "", name: "", adapter: "YOLO", family: "", scale: "",
    source_url: "", init_weight: "", description: "",
  };
}

const modelForm = ref<ModelFields>(emptyModel());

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

async function loadModels() {
  models.value = await api("/admin/models");
}

onMounted(() => handle(async () => {
  await Promise.all([loadUsers(), loadModels()]);
}));

async function toggleUser(user: Account) {
  if (user.enabled) {
    try {
      await ElMessageBox.confirm(`停用「${user.username}」后，该账号会退出并无法登录。`, "停用账号", {
        confirmButtonText: "停用", cancelButtonText: "取消", type: "warning",
      });
    } catch {
      return;
    }
  }
  await handle(async () => {
    await api(`/admin/users/${user.id}/status`, {
      method: "PATCH", body: JSON.stringify({ enabled: !user.enabled }),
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
      method: "PUT", body: JSON.stringify({ password: password.value }),
    });
    passwordUser.value = null;
    password.value = "";
    ElMessage.success("密码已重置，该账号需重新登录");
  });
}

function openModel(model?: CatalogModel) {
  editingModel.value = !!model;
  if (model) {
    const { active, ...fields } = model;
    modelForm.value = { ...fields, description: fields.description ?? "" };
  } else {
    modelForm.value = emptyModel();
  }
  modelDialog.value = true;
}

async function modelsChanged() {
  await loadModels();
  emit("models-changed");
}

async function saveModel() {
  await handle(async () => {
    const path = editingModel.value ? `/admin/models/${modelForm.value.id}` : "/admin/models";
    await api(path, {
      method: editingModel.value ? "PUT" : "POST", body: JSON.stringify(modelForm.value),
    });
    modelDialog.value = false;
    await modelsChanged();
    ElMessage.success(editingModel.value ? "模型资料已更新" : "模型已添加");
  });
}

async function toggleModel(model: CatalogModel) {
  if (model.active) {
    try {
      await ElMessageBox.confirm(`下架「${model.name}」后，新任务将无法选择这个模型。`, "下架模型", {
        confirmButtonText: "下架", cancelButtonText: "取消", type: "warning",
      });
    } catch {
      return;
    }
  }
  await handle(async () => {
    await api(`/admin/models/${model.id}/status`, {
      method: "PATCH", body: JSON.stringify({ active: !model.active }),
    });
    await modelsChanged();
    ElMessage.success(model.active ? "模型已下架" : "模型已恢复上架");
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
            <el-button :loading="busy" @click="handle(loadUsers)">刷新</el-button>
          </div>
          <el-table :data="users" row-key="id" empty-text="暂无账号">
            <el-table-column prop="username" label="用户名" min-width="145" />
            <el-table-column label="角色" width="115">
              <template #default="{ row }">{{ row.account_role === 'ADMIN' ? '管理员' : '普通用户' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '已启用' : '已停用' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="注册时间" min-width="165">
              <template #default="{ row }">{{ new Date(row.created_at).toLocaleString('zh-CN') }}</template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <template v-if="row.account_role === 'USER'">
                  <el-button link :type="row.enabled ? 'danger' : 'primary'" :disabled="busy" @click="toggleUser(row)">
                    {{ row.enabled ? '停用' : '启用' }}
                  </el-button>
                  <el-button link type="primary" :disabled="busy" @click="openPassword(row)">重置密码</el-button>
                </template>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <el-tab-pane label="模型管理" name="models">
          <div class="admin-toolbar">
            <span>共 {{ models.length }} 个模型</span>
            <el-button type="primary" :disabled="busy" @click="openModel()">新增模型</el-button>
          </div>
          <el-table :data="models" row-key="id" empty-text="暂无模型">
            <el-table-column prop="name" label="模型名称" min-width="160" />
            <el-table-column prop="id" label="模型编号" min-width="135" />
            <el-table-column label="适配器" width="115">
              <template #default="{ row }">{{ row.adapter === 'RTDETR' ? 'RT-DETR' : 'YOLO' }}</template>
            </el-table-column>
            <el-table-column label="状态" width="100">
              <template #default="{ row }">
                <el-tag :type="row.active ? 'success' : 'info'">{{ row.active ? '已上架' : '已下架' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="180">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="busy" @click="openModel(row)">编辑</el-button>
                <el-button link :type="row.active ? 'danger' : 'primary'" :disabled="busy" @click="toggleModel(row)">
                  {{ row.active ? '下架' : '恢复上架' }}
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
        <el-tab-pane label="联系设置" name="contact" lazy>
          <AdminContactSettings />
        </el-tab-pane>
      </el-tabs>
    </div>
  </section>

  <el-dialog :model-value="!!passwordUser" title="重置密码" width="min(440px, 94vw)"
    @closed="password = ''" @update:model-value="passwordUser = $event ? passwordUser : null">
    <el-form label-position="top" @submit.prevent="savePassword">
      <el-form-item :label="`${passwordUser?.username ?? ''} 的新密码`">
        <el-input v-model="password" type="password" show-password autocomplete="new-password"
          aria-label="新密码" placeholder="8–128 个字符" maxlength="128" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="passwordUser = null">取消</el-button>
      <el-button type="primary" :loading="busy" :disabled="password.length < 8" @click="savePassword">保存密码</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="modelDialog" :title="editingModel ? '编辑模型' : '新增模型'" width="min(640px, 94vw)">
    <el-form label-position="top" @submit.prevent="saveModel">
      <div class="model-fields">
        <el-form-item label="模型名称" required>
          <el-input v-model="modelForm.name" aria-label="模型名称" maxlength="80" />
        </el-form-item>
        <el-form-item label="模型编号" required>
          <el-input v-model="modelForm.id" aria-label="模型编号" :disabled="editingModel" placeholder="例如 yolov8m" maxlength="60" />
        </el-form-item>
        <el-form-item label="适配器" required>
          <el-select v-model="modelForm.adapter" aria-label="适配器" :disabled="editingModel">
            <el-option label="YOLO" value="YOLO" />
            <el-option label="RT-DETR" value="RTDETR" />
          </el-select>
        </el-form-item>
        <el-form-item label="家族">
          <el-input v-model="modelForm.family" aria-label="家族" placeholder="例如 YOLOv8" maxlength="40" />
        </el-form-item>
        <el-form-item label="规模">
          <el-input v-model="modelForm.scale" aria-label="规模" placeholder="例如 m" maxlength="20" />
        </el-form-item>
        <el-form-item label="初始化权重名称">
          <el-input v-model="modelForm.init_weight" aria-label="初始化权重名称" maxlength="80" />
        </el-form-item>
      </div>
      <el-form-item label="实现来源">
        <el-input v-model="modelForm.source_url" aria-label="实现来源" placeholder="https://…" maxlength="300" />
      </el-form-item>
      <el-form-item label="模型说明">
        <el-input v-model="modelForm.description" aria-label="模型说明" type="textarea" :rows="3" maxlength="2000" />
      </el-form-item>
      <p v-if="!editingModel" class="muted small">添加后，登记对应的 RUOD 训练权重即可启用识别。</p>
    </el-form>
    <template #footer>
      <el-button @click="modelDialog = false">取消</el-button>
      <el-button type="primary" :loading="busy" :disabled="!modelForm.name.trim() || !modelForm.id.trim()" @click="saveModel">保存模型</el-button>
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
