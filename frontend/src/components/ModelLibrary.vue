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
      <div>
        <span class="eyebrow">MODEL LIBRARY</span>
        <h1>认识模型，再作选择</h1>
        <p class="muted">
          选择适合这次观察的检测模型。每个权重版本都有可追溯的来源。
        </p>
      </div>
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
          <p class="model-description">
            {{
              m.description ||
              "使用正式水下训练权重进行目标检测，具体性能以统一评测为准。"
            }}
          </p>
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
      <h2>没有找到相关模型</h2>
      <p class="muted">试试其他名称，或清空搜索查看全部模型。</p>
      <el-button @click="search = ''">清空搜索</el-button>
    </div>
    <div class="class-reference panel">
      <div class="panel-heading">
        <div>
          <span class="eyebrow">OBSERVATION SCOPE</span>
          <h2>我们识别的十类目标</h2>
        </div>
        <AppIcon name="fish" :size="30" />
      </div>
      <div class="class-chips">
        <span v-for="c in classes" :key="c.id" :class="{ other: c.id === 6 }"
          >{{ c.chinese }}<small>{{ c.english }}</small></span
        >
      </div>
      <p class="muted small">
        潜水员归入其他目标，默认不计入生物数量统计。模型表现请参考同一测试条件下的评测。
      </p>
    </div>
  </section>
</template>
