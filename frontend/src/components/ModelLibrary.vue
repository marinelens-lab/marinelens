<script setup lang="ts">
import { computed, ref } from "vue";
import type { Row } from "../api";
import AppIcon from "./AppIcon.vue";
const props = defineProps<{ models: Row[]; classes: Row[] }>();
const emit = defineEmits<{
  refresh: [];
  detail: [id: string];
  use: [id: string];
}>();
const search = ref("");
const visible = computed(() =>
  props.models.filter((m) =>
    `${m.name} ${m.family} ${m.id}`
      .toLowerCase()
      .includes(search.value.toLowerCase()),
  ),
);
</script>
<template>
  <section class="model-library">
    <div class="page-heading">
      <h1>模型库</h1>
      <el-button @click="emit('refresh')">刷新状态</el-button>
    </div>
    <div class="library-toolbar">
      <div class="library-summary">
        <strong>{{ models.length }}</strong> 个检测模型<span
          class="separator"
        ></span
        ><span>{{ models.filter((m) => m.can_infer).length }} 个当前可用</span>
      </div>
      <el-input
        v-model="search"
        placeholder="搜索模型名称或家族"
        clearable
        aria-label="搜索模型"
        ><template #prefix><AppIcon name="search" :size="17" /></template
      ></el-input>
    </div>
    <div v-if="visible.length" class="model-card-grid">
      <article
        v-for="(m, i) in visible"
        :key="m.id"
        class="model-card"
        :class="`model-tone-${i % 3}`"
      >
        <div class="model-art">
          <div class="model-art-grid"></div>
          <AppIcon
            :name="m.adapter === 'RTDETR' ? 'compass' : 'models'"
            :size="48"
          /><span class="model-family"
            >{{ m.family }} <b>{{ m.scale }}</b></span
          ><el-tag :type="m.can_infer ? 'success' : 'warning'">{{
            m.can_infer ? "可用于识别" : m.state
          }}</el-tag>
        </div>
        <div class="model-card-body">
          <div class="model-title">
            <h2>{{ m.name }}</h2>
            <span>{{ m.adapter === "RTDETR" ? "Transformer" : "YOLO" }}</span>
          </div>
          <p v-if="m.description" class="model-description">{{ m.description }}</p>
          <div class="model-facts">
            <div><span>检测范围</span><strong>RUOD · 十类目标</strong></div>
            <div>
              <span>评测记录</span
              ><strong>{{ m.evaluation_status || "待评测" }}</strong>
            </div>
          </div>
          <div class="weight-caption">
            <span>当前权重</span
            ><code>{{ m.active_weight?.version || "尚未就绪" }}</code>
          </div>
          <p
            v-if="!m.can_infer && m.readiness_reason"
            class="model-unavailable"
          >
            {{ m.readiness_reason }}
          </p>
          <div class="model-actions">
            <el-button @click="emit('detail', m.id)">模型与评测详情</el-button
            ><el-button
              type="primary"
              :disabled="!m.can_infer"
              @click="emit('use', m.id)"
              >用于识别</el-button
            >
          </div>
        </div>
      </article>
    </div>
    <div v-else class="panel empty-state">
      <AppIcon name="search" :size="38" />
      <h2>{{ models.length ? "没有找到相关模型" : "暂无模型" }}</h2>
      <el-button v-if="search" @click="search = ''">清空搜索</el-button>
    </div>
    <div class="class-reference panel">
      <div class="panel-heading">
        <h2>识别类别</h2>
        <AppIcon name="fish" :size="30" />
      </div>
      <div class="class-chips">
        <span v-for="c in classes" :key="c.id" :class="{ other: c.id === 6 }"
          >{{ c.chinese }}<small>{{ c.english }}</small></span
        >
      </div>
    </div>
  </section>
</template>
