<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, notify } from "../api";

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
const models = ref<CatalogModel[]>([]);
const ready = ref(false);
const busy = ref(false);
const modelDialog = ref(false);
const editingModel = ref(false);

function emptyModel(): ModelFields {
  return {
    id: "",
    name: "",
    adapter: "YOLO",
    family: "",
    scale: "",
    source_url: "",
    init_weight: "",
    description: "",
  };
}

const modelForm = ref<ModelFields>(emptyModel());
const canSave = computed(
  () => !!modelForm.value.name.trim() && !!modelForm.value.id.trim(),
);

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

async function loadModels() {
  models.value = await api("/admin/models");
  ready.value = true;
}

onMounted(() => handle(loadModels));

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

async function saveModel() {
  if (!canSave.value) return;
  await handle(async () => {
    const path = editingModel.value
      ? `/admin/models/${modelForm.value.id}`
      : "/admin/models";
    await api(path, {
      method: editingModel.value ? "PUT" : "POST",
      body: JSON.stringify(modelForm.value),
    });
    modelDialog.value = false;
    emit("models-changed");
    ElMessage.success(editingModel.value ? "模型资料已更新" : "模型已添加");
    await loadModels();
  });
}

async function toggleModel(model: CatalogModel) {
  const active = !model.active;
  if (!active) {
    try {
      await ElMessageBox.confirm(
        `下架「${model.name}」后，新任务将无法选择这个模型。`,
        "下架模型",
        {
          confirmButtonText: "下架",
          cancelButtonText: "取消",
          type: "warning",
        },
      );
    } catch {
      return;
    }
  }
  await handle(async () => {
    await api(`/admin/models/${model.id}/status`, {
      method: "PATCH",
      body: JSON.stringify({ active }),
    });
    model.active = active;
    emit("models-changed");
    ElMessage.success(active ? "模型已恢复上架" : "模型已下架");
  });
}
</script>

<template>
  <section class="panel model-panel" aria-labelledby="admin-model-heading">
    <header class="panel-heading model-toolbar">
      <div>
        <h2 id="admin-model-heading">模型目录</h2>
        <span v-if="ready" class="muted">共 {{ models.length }} 个模型</span>
      </div>
      <div class="model-actions">
        <el-button :loading="busy" @click="handle(loadModels)">刷新</el-button>
        <el-button type="primary" :disabled="busy" @click="openModel()"
          >新增模型</el-button
        >
      </div>
    </header>

    <el-table
      v-loading="busy && !ready"
      :data="models"
      row-key="id"
      :empty-text="ready ? '暂无模型' : '暂时无法读取模型'"
    >
      <el-table-column
        prop="name"
        label="模型名称"
        min-width="160"
        show-overflow-tooltip
      />
      <el-table-column
        prop="id"
        label="模型编号"
        min-width="135"
        show-overflow-tooltip
      />
      <el-table-column label="适配器" width="115">
        <template #default="{ row }">{{
          row.adapter === "RTDETR" ? "RT-DETR" : "YOLO"
        }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag :type="row.active ? 'success' : 'info'">{{
            row.active ? "已上架" : "已下架"
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column fixed="right" label="操作" width="165">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="busy"
            @click="openModel(row)"
            >编辑</el-button
          >
          <el-button
            link
            :type="row.active ? 'danger' : 'primary'"
            :disabled="busy"
            @click="toggleModel(row)"
          >
            {{ row.active ? "下架" : "恢复上架" }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>

  <el-dialog
    v-model="modelDialog"
    :title="editingModel ? '编辑模型' : '新增模型'"
    width="min(640px, 94vw)"
  >
    <el-form label-position="top" @submit.prevent="saveModel">
      <div class="model-fields">
        <el-form-item label="模型名称" required>
          <el-input
            v-model="modelForm.name"
            aria-label="模型名称"
            maxlength="80"
          />
        </el-form-item>
        <el-form-item label="模型编号" required>
          <el-input
            v-model="modelForm.id"
            aria-label="模型编号"
            :disabled="editingModel"
            placeholder="例如 yolov8m"
            maxlength="60"
          />
        </el-form-item>
        <el-form-item label="适配器" required>
          <el-select
            v-model="modelForm.adapter"
            aria-label="适配器"
            :disabled="editingModel"
          >
            <el-option label="YOLO" value="YOLO" />
            <el-option label="RT-DETR" value="RTDETR" />
          </el-select>
        </el-form-item>
        <el-form-item label="家族">
          <el-input
            v-model="modelForm.family"
            aria-label="家族"
            placeholder="例如 YOLOv8"
            maxlength="40"
          />
        </el-form-item>
        <el-form-item label="规模">
          <el-input
            v-model="modelForm.scale"
            aria-label="规模"
            placeholder="例如 m"
            maxlength="20"
          />
        </el-form-item>
        <el-form-item label="初始化权重名称">
          <el-input
            v-model="modelForm.init_weight"
            aria-label="初始化权重名称"
            maxlength="80"
          />
        </el-form-item>
      </div>
      <el-form-item label="实现来源">
        <el-input
          v-model="modelForm.source_url"
          aria-label="实现来源"
          placeholder="https://…"
          maxlength="300"
        />
      </el-form-item>
      <el-form-item label="模型说明">
        <el-input
          v-model="modelForm.description"
          aria-label="模型说明"
          type="textarea"
          :rows="3"
          maxlength="2000"
        />
      </el-form-item>
      <p v-if="!editingModel" class="muted small">
        添加后，登记对应的 RUOD 训练权重即可启用识别。
      </p>
    </el-form>
    <template #footer>
      <el-button @click="modelDialog = false">取消</el-button>
      <el-button
        type="primary"
        :loading="busy"
        :disabled="!canSave"
        @click="saveModel"
        >保存模型</el-button
      >
    </template>
  </el-dialog>
</template>

<style scoped>
.model-toolbar {
  flex-wrap: wrap;
}
.model-fields {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(210px, 100%), 1fr));
  column-gap: 16px;
}
@media (max-width: 620px) {
  .model-panel {
    padding: 16px;
  }
}
</style>
