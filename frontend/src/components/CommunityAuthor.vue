<script setup lang="ts">
import { computed } from "vue";
import ProtectedImage from "./ProtectedImage.vue";

const props = defineProps<{
  userId?: string | null;
  name: string;
  avatar?: boolean;
  hasAvatar?: boolean;
}>();
const emit = defineEmits<{ open: [userId: string] }>();
const initial = computed(() => Array.from(props.name)[0]?.toUpperCase() || "?");
</script>

<template>
  <component
    :is="userId ? 'button' : 'span'"
    :type="userId ? 'button' : undefined"
    :class="avatar ? 'avatar community-author-avatar' : 'community-author-name'"
    :aria-label="avatar && userId ? `查看 ${name} 的主页` : undefined"
    :aria-hidden="avatar && !userId ? true : undefined"
    @click="userId && emit('open', userId)"
  >
    <template v-if="avatar">
      <ProtectedImage v-if="hasAvatar && userId" :path="`/community/users/${encodeURIComponent(userId)}/avatar`" alt="">
        <template #placeholder>{{ initial }}</template>
      </ProtectedImage>
      <template v-else>{{ initial }}</template>
    </template>
    <template v-else>{{ name }}</template>
  </component>
</template>

<style scoped>
button.community-author-avatar,
button.community-author-name {
  border: 0;
  padding: 0;
  cursor: pointer;
}
.community-author-name {
  max-width: 100%;
  background: transparent;
  color: inherit;
  font: inherit;
  font-weight: 650;
  text-align: start;
  overflow-wrap: anywhere;
}
button.community-author-name:hover {
  color: var(--el-color-primary);
  text-decoration: underline;
}
button:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 3px;
}
</style>
