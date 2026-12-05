<script setup lang="ts">
defineProps<{ unread: number }>();
const emit = defineEmits<{ open: [] }>();
</script>

<template>
  <button
    class="contact-launcher"
    type="button"
    :aria-label="unread ? `打开 ML Chat，${unread} 条待查看` : '打开 ML Chat'"
    aria-haspopup="dialog"
    title="打开 ML Chat"
    @click="emit('open')"
  >
    <span class="contact-glyph" aria-hidden="true"><i></i><i></i><i></i></span>
    <span v-if="unread" class="launcher-count" aria-hidden="true">{{ unread > 99 ? "99+" : unread }}</span>
  </button>
</template>

<style scoped>
.contact-launcher {
  position: fixed;
  right: clamp(14px, 2.5vw, 32px);
  bottom: clamp(14px, 2.5vw, 32px);
  z-index: 40;
  display: grid;
  place-items: center;
  width: 54px;
  height: 54px;
  color: #fff;
  background: #224b67;
  border: 0;
  border-radius: 50%;
  box-shadow: 0 5px 16px #15394b36;
  cursor: pointer;
}
.contact-launcher:hover { background: #16354c; }
.contact-launcher:focus-visible { outline: 2px solid #224b67; outline-offset: 3px; }
.contact-glyph {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  width: 25px;
  height: 18px;
  border-radius: 9px;
  background: #fff;
}
.contact-glyph::after {
  position: absolute;
  content: "";
  left: 4px;
  bottom: -4px;
  border: 4px solid transparent;
  border-left-color: #fff;
}
.contact-glyph i { width: 3px; height: 3px; border-radius: 50%; background: #224b67; }
.launcher-count {
  position: absolute;
  top: -4px;
  right: -3px;
  min-width: 21px;
  padding: 2px 5px;
  border: 2px solid #f3f7f8;
  border-radius: 999px;
  background: #087f7b;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.25;
}
</style>
