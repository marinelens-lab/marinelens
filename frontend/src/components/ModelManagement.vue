<script setup lang="ts">
import { onMounted, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify, type Row } from "../api";

const emit = defineEmits<{ "models-changed": [] }>();
const models = ref<Row[]>([]),
  loading = ref(false),
  saving = ref(false);
const editor = ref(false),
  editing = ref(false),
  registration = ref<Row | null>(null);
const weightFile = ref<File | null>(null),
  proofFile = ref<File | null>(null);
const trusted = ref(false),
  uploading = ref(false),
  error = ref(""),
  success = ref<Row | null>(null);
const history = ref<Row[]>([]);
const blank = () => ({
  id: "",
  name: "",
  adapter: "YOLO",
  family: "",
  scale: "",
  source_url: "",
  init_weight: "",
  description: "",
});
const form = ref(blank());
async function refresh() {
  loading.value = true;
  try {
    models.value = await api("/admin/models/readiness");
  } catch (e) {
    notify(e);
  } finally {
    loading.value = false;
  }
}
onMounted(refresh);
function edit(model?: Row) {
  editing.value = !!model;
  form.value = model
    ? (Object.fromEntries(
        Object.keys(blank()).map((k) => [k, model[k] || ""]),
      ) as ReturnType<typeof blank>)
    : blank();
  editor.value = true;
}
async function save() {
  saving.value = true;
  try {
    await api("/admin/models" + (editing.value ? "/" + form.value.id : ""), {
      method: editing.value ? "PUT" : "POST",
      body: JSON.stringify(form.value),
    });
    const model = { ...form.value };
    editor.value = false;
    await refresh();
    emit("models-changed");
    if (!editing.value) await register(model);
    else ElMessage.success("模型资料已保存");
  } catch (e) {
    notify(e);
  } finally {
    saving.value = false;
  }
}
async function register(model: Row) {
  registration.value = model;
  weightFile.value = null;
  proofFile.value = null;
  trusted.value = false;
  error.value = "";
  success.value = null;
  try {
    history.value = await api(`/admin/models/${model.id}/registrations`);
  } catch (e) {
    notify(e);
  }
}
function choose(event: Event, kind: "weight" | "proof") {
  const file = (event.target as HTMLInputElement).files?.[0] || null;
  if (kind === "weight") weightFile.value = file;
  else proofFile.value = file;
  error.value = "";
}
async function upload() {
  const model = registration.value;
  if (!model || !weightFile.value || !proofFile.value || !trusted.value) return;
  if (
    weightFile.value.size > 128 * 1024 * 1024 ||
    proofFile.value.size > 2 * 1024 * 1024
  ) {
    error.value = "权重最大128MB，来源JSON最大2MB。";
    return;
  }
  uploading.value = true;
  error.value = "";
  try {
    const data = new FormData();
    data.append("file", weightFile.value);
    data.append("proof", proofFile.value);
    data.append("trusted", "true");
    success.value = await api(`/admin/models/${model.id}/weights`, {
      method: "POST",
      body: data,
    });
    ElMessage.success("权重校验和登记完成");
    emit("models-changed");
  } catch (e) {
    error.value = e instanceof Error ? e.message : "登记失败，请重试";
  } finally {
    uploading.value = false;
    await refresh();
    try {
      history.value = await api(`/admin/models/${model.id}/registrations`);
    } catch {
      /* Initial error remains visible. */
    }
  }
}
async function toggle(model: Row) {
  try {
    if (model.active)
      await ElMessageBox.confirm(
        "下架后不能创建新识别任务，已有结果和评测记录继续保留。",
        `下架 ${model.name}`,
        {
          type: "warning",
          confirmButtonText: "确认下架",
          cancelButtonText: "取消",
        },
      );
    await api(`/admin/models/${model.id}/status`, {
      method: "PATCH",
      body: JSON.stringify({ active: !model.active }),
    });
    await refresh();
    emit("models-changed");
  } catch (e) {
    if (e !== "cancel" && e !== "close") notify(e);
  }
}
</script>

<template>
  <section class="model-management">
    <div class="admin-toolbar">
      <div>
        <span class="eyebrow">MODEL OPERATIONS</span>
        <h2>模型接入与运行状态</h2>
        <p class="muted">
          资料、正式权重与校验一处完成。上架状态和识别能力分别展示。
        </p>
      </div>
      <div class="button-row">
        <el-button :loading="loading" @click="refresh">刷新状态</el-button
        ><el-button type="primary" @click="edit()">新增模型</el-button>
      </div>
    </div>
    <el-table
      v-loading="loading"
      :data="models"
      row-key="id"
      empty-text="尚未添加模型"
    >
      <el-table-column label="模型" min-width="170"
        ><template #default="{ row }"
          ><strong>{{ row.name }}</strong>
          <div class="muted small">
            {{ row.id }} · {{ row.adapter }}
          </div></template
        ></el-table-column
      >
      <el-table-column label="发布" width="100"
        ><template #default="{ row }"
          ><el-tag :type="row.active ? 'success' : 'info'">{{
            row.active ? "已上架" : "已下架"
          }}</el-tag></template
        ></el-table-column
      >
      <el-table-column label="识别能力" min-width="210"
        ><template #default="{ row }"
          ><el-tag :type="row.can_infer ? 'success' : 'warning'">{{
            row.can_infer ? "可用于识别" : "尚不可识别"
          }}</el-tag>
          <p v-if="row.readiness_reason" class="small readiness-reason">
            {{ row.readiness_reason }}
          </p>
          <div v-if="row.active_weight" class="muted small">
            {{ row.active_weight.version }}
          </div></template
        ></el-table-column
      >
      <el-table-column label="离线评测" width="115"
        ><template #default="{ row }">{{
          row.evaluation_status
        }}</template></el-table-column
      >
      <el-table-column label="最近接入" min-width="180"
        ><template #default="{ row }"
          ><template v-if="row.last_registration"
            ><span>{{
              row.last_registration.status === "READY"
                ? "登记成功"
                : row.last_registration.status === "FAILED"
                  ? "登记失败"
                  : "校验中"
            }}</span>
            <p v-if="row.last_registration.error" class="small error-text">
              {{ row.last_registration.error }}
            </p></template
          ><span v-else class="muted">暂无页面登记记录</span></template
        ></el-table-column
      >
      <el-table-column label="操作" min-width="220"
        ><template #default="{ row }"
          ><el-button link type="primary" @click="register(row)"
            >登记权重</el-button
          ><el-button link @click="edit(row)">编辑</el-button
          ><el-button
            link
            :type="row.active ? 'danger' : 'primary'"
            @click="toggle(row)"
            >{{ row.active ? "下架" : "上架" }}</el-button
          ></template
        ></el-table-column
      >
    </el-table>
  </section>
  <el-dialog
    v-model="editor"
    :title="editing ? '编辑模型资料' : '添加模型 · 第一步：基本资料'"
    width="min(650px,94vw)"
  >
    <el-form label-position="top" @submit.prevent="save">
      <div class="model-fields">
        <el-form-item label="模型名称" required
          ><el-input v-model="form.name" maxlength="80" aria-label="模型名称"
        /></el-form-item>
        <el-form-item label="稳定编号" required
          ><el-input
            v-model="form.id"
            :disabled="editing"
            maxlength="60"
            placeholder="与训练元数据中的model_id一致"
            aria-label="模型编号"
        /></el-form-item>
        <el-form-item label="推理适配器" required
          ><el-select
            v-model="form.adapter"
            :disabled="editing"
            aria-label="适配器"
            ><el-option label="YOLO" value="YOLO" /><el-option
              label="RT-DETR"
              value="RTDETR" /></el-select
        ></el-form-item>
        <el-form-item label="模型家族"
          ><el-input v-model="form.family" maxlength="40"
        /></el-form-item>
        <el-form-item label="模型规模"
          ><el-input v-model="form.scale" maxlength="20"
        /></el-form-item>
        <el-form-item label="初始化权重名称"
          ><el-input v-model="form.init_weight" maxlength="80"
        /></el-form-item>
      </div>
      <el-form-item label="实现来源"
        ><el-input
          v-model="form.source_url"
          placeholder="作者仓库或官方说明链接"
          maxlength="300"
      /></el-form-item>
      <el-form-item label="模型说明"
        ><el-input
          v-model="form.description"
          type="textarea"
          :rows="3"
          maxlength="2000"
      /></el-form-item>
      <p class="muted small">
        保存资料后，继续登记对应的RUOD十类正式权重。填写初始化权重名称不会自动下载或启用模型。
      </p>
    </el-form>
    <template #footer
      ><el-button @click="editor = false">取消</el-button
      ><el-button
        type="primary"
        :loading="saving"
        :disabled="!form.id.trim() || !form.name.trim()"
        @click="save"
        >{{ editing ? "保存资料" : "保存并登记权重" }}</el-button
      ></template
    >
  </el-dialog>
  <el-dialog
    :model-value="!!registration"
    :show-close="!uploading"
    :close-on-click-modal="!uploading"
    :close-on-press-escape="!uploading"
    title="登记正式权重 · 校验与启用"
    width="min(720px,94vw)"
    @update:model-value="registration = $event ? registration : null"
  >
    <template v-if="registration">
      <div class="registration-target">
        <strong>{{ registration.name }}</strong
        ><span>{{ registration.id }} · {{ registration.adapter }}</span>
      </div>
      <p class="muted">
        选择同一次训练导出的.pt文件和来源JSON。系统将核对SHA256、适配器、RUOD十类及CPU试推理，再登记和启用。
      </p>
      <div class="weight-file-grid">
        <label class="file-drop"
          >正式权重（.pt，最大128MB）<input
            type="file"
            accept=".pt"
            :disabled="uploading"
            aria-label="正式权重文件"
            @change="choose($event, 'weight')"
          /><strong>{{ weightFile?.name || "选择训练后的权重" }}</strong></label
        >
        <label class="file-drop"
          >来源元数据（.json，最大2MB）<input
            type="file"
            accept=".json,application/json"
            :disabled="uploading"
            aria-label="权重来源JSON"
            @change="choose($event, 'proof')"
          /><strong>{{
            proofFile?.name || "选择evaluation.json或.weight.json"
          }}</strong></label
        >
      </div>
      <el-checkbox v-model="trusted" :disabled="uploading"
        >确认权重来自本人或团队可信的正式训练记录</el-checkbox
      >
      <div v-if="uploading" class="registration-working">
        <el-progress
          :percentage="100"
          :indeterminate="true"
          :show-text="false"
        />
        <p>正在上传、试加载和校验，请保持窗口打开。</p>
      </div>
      <el-alert
        v-if="error"
        :title="error"
        type="error"
        :closable="false"
        show-icon
      />
      <el-alert
        v-if="success"
        type="success"
        :closable="false"
        show-icon
        title="校验通过，权重已登记"
        ><template #default
          >版本 {{ success.weight_version }}。{{
            registration.active === false
              ? "此模型当前已下架，上架后可用于新任务。"
              : "运行状态已刷新，可前往工作台识别。"
          }}</template
        ></el-alert
      >
      <details v-if="history.length" class="registration-history">
        <summary>最近接入记录（{{ history.length }}）</summary>
        <article v-for="item in history" :key="item.id">
          <strong
            >{{ item.weight_version }} ·
            {{
              item.status === "READY"
                ? "成功"
                : item.status === "FAILED"
                  ? "失败"
                  : "校验中"
            }}</strong
          ><span>{{ new Date(item.created_at).toLocaleString("zh-CN") }}</span>
          <p v-if="item.error" class="error-text">{{ item.error }}</p>
        </article>
      </details>
    </template>
    <template #footer
      ><el-button :disabled="uploading" @click="registration = null"
        >关闭</el-button
      ><el-button
        type="primary"
        :loading="uploading"
        :disabled="!weightFile || !proofFile || !trusted || !!success"
        @click="upload"
        >{{ uploading ? "校验中" : "校验并启用权重" }}</el-button
      ></template
    >
  </el-dialog>
</template>

<style scoped>
.admin-toolbar,
.button-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.model-fields,
.weight-file-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}
.readiness-reason {
  margin: 6px 0;
  line-height: 1.5;
}
.registration-target {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 16px;
  background: var(--el-color-primary-light-9);
  border-radius: 12px;
  margin-bottom: 16px;
}
.registration-target span {
  color: var(--el-text-color-secondary);
}
.file-drop {
  padding: 18px;
  border: 1px dashed #9bb6bd;
  border-radius: 12px;
  display: grid;
  gap: 14px;
  font-size: 14px;
  overflow-wrap: anywhere;
}
.file-drop input {
  width: 100%;
  font-size: 13px;
}
.file-drop strong {
  font-size: 14px;
}
.weight-file-grid {
  margin-bottom: 18px;
}
.registration-history {
  margin-top: 20px;
}
.registration-history article {
  padding: 12px 0;
  border-bottom: 1px solid #e6edf0;
}
.registration-history span {
  display: block;
  font-size: 13px;
  color: #697e89;
}
.registration-working {
  padding: 16px 0;
}
.registration-target strong {
  font-size: 18px;
}
@media (max-width: 640px) {
  .admin-toolbar {
    align-items: flex-start;
    flex-direction: column;
  }
  .model-fields,
  .weight-file-grid {
    grid-template-columns: 1fr;
  }
  .registration-target {
    flex-direction: column;
  }
}
</style>
