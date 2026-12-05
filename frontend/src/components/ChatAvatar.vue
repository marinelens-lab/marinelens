<script setup lang="ts">
import { computed } from "vue";
import type { ContactKind } from "../chatApi";
import ChatIcon from "./ChatIcon.vue";
import ProtectedImage from "./ProtectedImage.vue";

const props = defineProps<{
  name: string;
  userId?: string | null;
  hasAvatar?: boolean;
  kind?: ContactKind;
}>();

const initial = computed(
  () => Array.from(props.name.trim())[0]?.toUpperCase() || "?",
);
</script>

<template>
  <span class="chat-avatar" :data-kind="kind" aria-hidden="true">
    <ChatIcon v-if="kind === 'ADMIN'" name="admin" />
    <ChatIcon v-else-if="kind === 'AI'" name="ai" />
    <ProtectedImage
      v-else-if="hasAvatar && userId"
      :path="`/community/authors/${encodeURIComponent(userId)}/avatar`"
      alt=""
    >
      <template #placeholder>{{ initial }}</template>
    </ProtectedImage>
    <span v-else>{{ initial }}</span>
  </span>
</template>

<style scoped>
.chat-avatar {
  display: grid;
  place-items: center;
  width: var(--chat-avatar-size, 42px);
  height: var(--chat-avatar-size, 42px);
  flex: none;
  border-radius: 13px;
  background: #e4edf3;
  color: #345a71;
  font-size: 16px;
  font-weight: 700;
  overflow: hidden;
}
.chat-avatar[data-kind="ADMIN"] {
  background: #deebf3;
  color: #285d80;
}
.chat-avatar[data-kind="AI"] {
  background: #deeeed;
  color: #19706d;
}
.chat-avatar :deep(img) {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
</style>
