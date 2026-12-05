<script setup lang="ts">
defineProps<{
  name: "chat" | "search" | "add" | "admin" | "ai" | "back" | "send";
}>();
</script>

<template>
  <svg
    aria-hidden="true"
    class="chat-icon"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.7"
    stroke-linecap="round"
    stroke-linejoin="round"
  >
    <template v-if="name === 'chat'">
      <path
        d="M7 18 3 21v-6a5 5 0 0 1-1-3V9a5 5 0 0 1 5-5h10a5 5 0 0 1 5 5v4a5 5 0 0 1-5 5Z"
      />
      <path d="M7 9h10M7 13h6" />
    </template>
    <template v-else-if="name === 'search'">
      <circle cx="10.5" cy="10.5" r="5.5" />
      <path d="m15 15 4.5 4.5" />
    </template>
    <path v-else-if="name === 'add'" d="M12 5v14M5 12h14" />
    <template v-else-if="name === 'admin'">
      <path d="M4 14v-3a8 8 0 0 1 16 0v4a5 5 0 0 1-5 5h-3" />
      <path d="M6 12h1v6H6a3 3 0 0 1 0-6ZM18 12h-1v6h1a3 3 0 0 0 0-6Z" />
    </template>
    <template v-else-if="name === 'ai'">
      <path
        d="m10 3 2.3 6.7L19 12l-6.7 2.3L10 21l-2.3-6.7L1 12l6.7-2.3L10 3Z"
      />
      <path d="M19 3v5m-2.5-2.5h5m-1 12v3m-1.5-1.5h3" />
    </template>
    <path v-else-if="name === 'back'" d="m14 6-6 6 6 6M8 12h12" />
    <template v-else>
      <path d="m3 4 18 8-18 8 4-8-4-8Z" />
      <path d="M7 12h14" />
    </template>
  </svg>
</template>

<style scoped>
.chat-icon {
  width: 20px;
  height: 20px;
  flex: none;
}
</style>
