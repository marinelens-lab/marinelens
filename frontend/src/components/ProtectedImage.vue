<script setup lang="ts">
import { ref, watch, onUnmounted } from "vue";
import { imageURL } from "../api";
const props = defineProps<{ id: string }>();
const src = ref(""),
  failed = ref(false);
let generation = 0;
watch(
  () => props.id,
  async (id) => {
    const current = ++generation;
    try {
      const url = await imageURL(id);
      if (current !== generation) {
        URL.revokeObjectURL(url);
        return;
      }
      URL.revokeObjectURL(src.value);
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
  <img v-if="src" :src="src" alt="调查原始图片" loading="lazy" />
  <div v-else class="image-placeholder">
    {{ failed ? "图片加载失败" : "加载图片…" }}
  </div>
</template>
