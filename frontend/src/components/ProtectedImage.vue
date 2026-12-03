<script setup lang="ts">
import { ref, watch, onUnmounted } from "vue";
import { protectedImageURL } from "../api";
const props = withDefaults(defineProps<{ id?: string; path?: string; alt?: string }>(), {
  alt: "调查原始图片",
});
const src = ref(""),
  failed = ref(false);
let generation = 0;
watch(
  () => props.path ?? `/images/${props.id}/content`,
  async (path) => {
    const current = ++generation;
    URL.revokeObjectURL(src.value);
    src.value = "";
    failed.value = false;
    try {
      const url = await protectedImageURL(path);
      if (current !== generation) {
        URL.revokeObjectURL(url);
        return;
      }
      src.value = url;
      failed.value = false;
    } catch {
      if (current === generation) failed.value = true;
    }
  },
  { immediate: true },
);
onUnmounted(() => {
  generation++;
  URL.revokeObjectURL(src.value);
});
</script>
<template>
  <img v-if="src" :src="src" :alt="alt" loading="lazy" />
  <slot v-else name="placeholder" :failed="failed">
    <div class="image-placeholder">{{ failed ? "图片加载失败" : "加载图片…" }}</div>
  </slot>
</template>
