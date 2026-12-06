<script setup lang="ts">
withDefaults(defineProps<{ name?: string; size?: number }>(), {
  name: "waves",
  size: 20,
});
const paths: Record<string, string> = {
  waves:
    "M2 8c3-4 5 4 8 0s5 4 8 0 4 0 4 0M2 13c3-4 5 4 8 0s5 4 8 0 4 0 4 0M2 18c3-4 5 4 8 0s5 4 8 0 4 0 4 0",
  surveys: "M3 5h6l2 2h10v13H3zM7 12h10M7 16h6",
  models: "M12 2l9 5-9 5-9-5zM3 12l9 5 9-5M3 17l9 5 9-5",
  rankings: "M5 21V12h4v9M10 21V4h4v17M15 21V8h4v13",
  records: "M6 3h12v18H6zM9 8h6M9 12h6M9 16h4",
  community: "M21 11a8 8 0 0 1-8 8H7l-5 3 2-6a8 8 0 1 1 17-5zM8 10h8M8 14h5",
  notifications: "M3 5h18v14H3zM3 6l9 7 9-7",
  profile: "M16 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0M4 21v-2a8 8 0 0 1 16 0v2",
  admin: "M12 3l8 4v5c0 5-8 9-8 9s-8-4-8-9V7zM8 12l3 3 5-6",
  upload: "M12 16V3M7 8l5-5 5 5M4 15v6h16v-6",
  fish: "M3 12s4-7 10-7c4 0 8 7 8 7s-4 7-8 7C7 19 3 12 3 12M4 12l-3-4v8zM16 10h.01",
  compass: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M16 8l-3 6-5 2 2-5z",
  check: "M5 12l4 4L19 6",
  chevron: "M9 5l7 7-7 7",
  close: "M6 6l12 12M18 6 6 18",
  search: "M15 15l6 6M17 9a7 7 0 1 1-14 0 7 7 0 0 1 14 0",
  menu: "M4 6h16M4 12h16M4 18h16",
  clock: "M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 6v6l4 2",
};
</script>
<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.65"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    class="app-icon"
  >
    <path :d="paths[name] || paths.waves" />
  </svg>
</template>
