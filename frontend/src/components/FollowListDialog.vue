<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { api, notify, setCommunityFollowing } from "../api";
import ProtectedImage from "./ProtectedImage.vue";

const props = defineProps<{
  modelValue: boolean;
  userId?: string;
  mode: "followers" | "following";
  ownProfile: boolean;
}>();
const emit = defineEmits<{
  "update:modelValue": [value: boolean];
  "open-profile": [userId: string];
  changed: [];
}>();

type Person = {
  id: string;
  username: string;
  name: string;
  has_avatar: boolean;
  mine: boolean;
  viewer_follows: boolean;
};

const items = ref<Person[]>([]);
const loading = ref(false);
const failed = ref(false);
const pending = ref(new Set<string>());
let request: AbortController | undefined;

const title = computed(() => (props.mode === "followers" ? "粉丝" : "关注"));
const emptyText = computed(() =>
  props.mode === "followers" ? "还没有人关注这个账号。" : "这个账号还没有关注任何人。",
);

async function load() {
  request?.abort();
  if (!props.modelValue || !props.userId) return;
  const current = new AbortController();
  request = current;
  loading.value = true;
  failed.value = false;
  try {
    const result: Person[] = await api(
      `/community/users/${encodeURIComponent(props.userId)}/${props.mode}`,
      { signal: current.signal },
    );
    if (!current.signal.aborted) items.value = result;
  } catch {
    if (!current.signal.aborted) {
      failed.value = true;
      items.value = [];
    }
  } finally {
    if (request === current) loading.value = false;
  }
}

watch(
  () => [props.modelValue, props.userId, props.mode] as const,
  () => { void load(); },
  { immediate: true },
);
onBeforeUnmount(() => request?.abort());

async function toggle(person: Person) {
  if (pending.value.has(person.id) || person.mine) return;
  pending.value.add(person.id);
  try {
    const result = await setCommunityFollowing(person.id, !person.viewer_follows);
    person.viewer_follows = result.following;
    if (!result.following && props.ownProfile && props.mode === "following")
      items.value = items.value.filter((row) => row !== person);
    emit("changed");
  } catch (error) {
    notify(error);
  } finally {
    pending.value.delete(person.id);
  }
}

function initial(name: string) {
  return Array.from(name || "?")[0]?.toUpperCase() || "?";
}

function openProfile(person: Person) {
  emit("update:modelValue", false);
  emit("open-profile", person.id);
}
</script>

<template>
  <el-dialog :model-value="modelValue" :title="title" width="min(460px, 92vw)" append-to-body
    @update:model-value="emit('update:modelValue', $event)">
    <p v-if="loading" class="muted" role="status">正在加载…</p>
    <p v-else-if="failed" class="muted">
      列表加载失败。
      <el-button link type="primary" @click="load">重试</el-button>
    </p>
    <p v-else-if="!items.length" class="muted">{{ emptyText }}</p>
    <ul v-else class="follow-list">
      <li v-for="person in items" :key="person.id" class="follow-item">
        <span class="avatar follow-avatar" aria-hidden="true">
          <ProtectedImage v-if="person.has_avatar" :path="`/community/users/${encodeURIComponent(person.id)}/avatar`" alt="">
            <template #placeholder>{{ initial(person.name) }}</template>
          </ProtectedImage>
          <template v-else>{{ initial(person.name) }}</template>
        </span>
        <div class="follow-text">
          <button type="button" class="follow-name" @click="openProfile(person)">{{ person.name }}</button>
          <span v-if="person.name !== person.username" class="muted small">@{{ person.username }}</span>
        </div>
        <el-button v-if="!person.mine" size="small" round
          :type="person.viewer_follows ? 'default' : 'primary'"
          :loading="pending.has(person.id)" :aria-pressed="person.viewer_follows"
          @click="toggle(person)">{{ person.viewer_follows ? "已关注" : "关注" }}</el-button>
        <span v-else class="muted small">你自己</span>
      </li>
    </ul>
  </el-dialog>
</template>

<style scoped>
.follow-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 4px; max-height: 60vh; overflow: auto; }
.follow-item { display: flex; align-items: center; gap: 10px; padding: 8px 4px; }
.follow-avatar { width: 36px; height: 36px; font-size: 14px; flex: none; }
.follow-text { flex: 1; min-width: 0; display: grid; overflow-wrap: anywhere; }
.follow-name {
  border: 0; background: none; padding: 0; font: inherit; font-weight: 600;
  text-align: left; cursor: pointer; color: inherit;
}
.follow-name:hover { color: var(--el-color-primary); text-decoration: underline; }
.small { font-size: 12px; }
</style>
