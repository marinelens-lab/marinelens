<script setup lang="ts">
import {
  computed,
  nextTick,
  onMounted,
  onUnmounted,
  ref,
  shallowRef,
  watch,
} from "vue";
import ChatIcon from "./ChatIcon.vue";
import ChatPanel from "./ChatPanel.vue";

const props = defineProps<{
  open: boolean;
  initialContact?: string;
  page?: string;
}>();
const emit = defineEmits<{ close: []; "unread-change": [total: number] }>();

type Frame = { left: number; top: number; width: number; height: number };
type Edge = "n" | "s" | "w" | "e" | "nw" | "ne" | "sw" | "se";
type Gesture = {
  direction: "move" | Edge;
  pointerId: number;
  element: HTMLElement;
  startX: number;
  startY: number;
  frame: Frame;
};

const edges: Edge[] = ["n", "s", "w", "e", "nw", "ne", "sw", "se"];
const inset = 6;
const viewport = shallowRef(measureViewport());
const savedFrame = shallowRef<Frame>();
const gesture = shallowRef<Gesture>();
const maximized = ref(false);
const titlebar = ref<HTMLElement>();
let previousFocus: HTMLElement | null = null;
let visualViewport: VisualViewport | null;

const limits = computed(() => {
  const { left, top, width, height } = viewport.value;
  const horizontalInset = width > inset * 2 ? inset : 0;
  const verticalInset = height > inset * 2 ? inset : 0;
  return {
    left: left + horizontalInset,
    top: top + verticalInset,
    right: left + width - horizontalInset,
    bottom: top + height - verticalInset,
    minWidth: Math.min(340, width - horizontalInset * 2),
    minHeight: Math.min(335, height - verticalInset * 2),
  };
});

const frame = computed(() => {
  const { left, top, right, bottom } = limits.value;
  const width = right - left;
  const height = bottom - top;
  if (maximized.value) return { left, top, width, height };
  if (savedFrame.value) return fit(savedFrame.value);

  const margin = width < 600 ? 4 : 18;
  const defaultWidth = Math.min(748, width - margin * 2);
  const defaultHeight = Math.min(520, height - margin * 2);
  return fit({
    left: right - margin - defaultWidth,
    top: bottom - margin - defaultHeight,
    width: defaultWidth,
    height: defaultHeight,
  });
});

const windowStyle = computed(() => ({
  left: `${frame.value.left}px`,
  top: `${frame.value.top}px`,
  width: `${frame.value.width}px`,
  height: `${frame.value.height}px`,
}));

function measureViewport(): Frame {
  const visible = window.visualViewport;
  return {
    left: visible?.offsetLeft ?? 0,
    top: visible?.offsetTop ?? 0,
    width: Math.min(
      document.documentElement.clientWidth,
      visible?.width ?? window.innerWidth,
    ),
    height: visible?.height ?? window.innerHeight,
  };
}

function syncViewport() {
  viewport.value = measureViewport();
}

function clamp(value: number, lower: number, upper: number) {
  return Math.max(lower, Math.min(value, upper));
}

function fit(box: Frame): Frame {
  const { left, top, right, bottom, minWidth, minHeight } = limits.value;
  const width = clamp(box.width, minWidth, right - left);
  const height = clamp(box.height, minHeight, bottom - top);
  return {
    left: clamp(box.left, left, right - width),
    top: clamp(box.top, top, bottom - height),
    width,
    height,
  };
}

function startGesture(event: PointerEvent, direction: Gesture["direction"]) {
  if (
    maximized.value ||
    gesture.value ||
    !event.isPrimary ||
    event.button !== 0
  )
    return;
  const element = event.currentTarget as HTMLElement;
  element.setPointerCapture(event.pointerId);
  event.preventDefault();
  gesture.value = {
    direction,
    pointerId: event.pointerId,
    element,
    startX: event.clientX,
    startY: event.clientY,
    frame: frame.value,
  };
}

function updateGesture(event: PointerEvent) {
  const active = gesture.value;
  if (!active || active.pointerId !== event.pointerId) return;
  const { direction, startX, startY, frame: start } = active;
  const dx = event.clientX - startX;
  const dy = event.clientY - startY;
  if (direction === "move") {
    savedFrame.value = fit({
      ...start,
      left: start.left + dx,
      top: start.top + dy,
    });
    return;
  }

  const bounds = limits.value;
  let { left, top } = start;
  let right = left + start.width;
  let bottom = top + start.height;
  if (direction.includes("w"))
    left = clamp(left + dx, bounds.left, right - bounds.minWidth);
  if (direction.includes("e"))
    right = clamp(right + dx, left + bounds.minWidth, bounds.right);
  if (direction.includes("n"))
    top = clamp(top + dy, bounds.top, bottom - bounds.minHeight);
  if (direction.includes("s"))
    bottom = clamp(bottom + dy, top + bounds.minHeight, bounds.bottom);
  savedFrame.value = fit({
    left,
    top,
    width: right - left,
    height: bottom - top,
  });
}

function stopGesture(event?: PointerEvent) {
  const active = gesture.value;
  if (!active || (event && event.pointerId !== active.pointerId)) return;
  gesture.value = undefined;
  if (active.element.hasPointerCapture(active.pointerId)) {
    active.element.releasePointerCapture(active.pointerId);
  }
}

function toggleMaximized() {
  stopGesture();
  maximized.value = !maximized.value;
}

function moveWithKeyboard(event: KeyboardEvent) {
  if (maximized.value) return;
  const steps = {
    ArrowLeft: [-16, 0],
    ArrowRight: [16, 0],
    ArrowUp: [0, -16],
    ArrowDown: [0, 16],
  };
  if (!(event.key in steps)) return;
  const [dx, dy] = steps[event.key as keyof typeof steps];
  event.preventDefault();
  savedFrame.value = fit({
    ...frame.value,
    left: frame.value.left + dx,
    top: frame.value.top + dy,
  });
}

watch(
  () => props.open,
  async (open) => {
    if (open) {
      syncViewport();
      const active = document.activeElement;
      previousFocus = active instanceof HTMLElement ? active : null;
      await nextTick();
      if (props.open) titlebar.value?.focus({ preventScroll: true });
      return;
    }
    stopGesture();
    await nextTick();
    if (!props.open && previousFocus?.isConnected) {
      previousFocus.focus({ preventScroll: true });
      previousFocus = null;
    }
  },
  { immediate: true },
);

onMounted(() => {
  visualViewport = window.visualViewport;
  window.addEventListener("resize", syncViewport);
  visualViewport?.addEventListener("resize", syncViewport);
  visualViewport?.addEventListener("scroll", syncViewport);
});

onUnmounted(() => {
  stopGesture();
  window.removeEventListener("resize", syncViewport);
  visualViewport?.removeEventListener("resize", syncViewport);
  visualViewport?.removeEventListener("scroll", syncViewport);
});
</script>

<template>
  <Teleport to="body">
    <section
      v-show="open"
      id="ml-chat-window"
      class="chat-window"
      :class="{ 'is-maximized': maximized, 'is-moving': gesture }"
      :style="windowStyle"
      role="dialog"
      aria-labelledby="ml-chat-window-title"
      @pointermove="updateGesture"
      @pointerup="stopGesture"
      @pointercancel="stopGesture"
      @lostpointercapture="stopGesture"
      @keydown.esc.stop="emit('close')"
    >
      <header class="chat-window-header">
        <div
          ref="titlebar"
          class="chat-window-drag"
          data-chat-drag
          tabindex="0"
          aria-label="移动聊天窗口，使用方向键"
          @pointerdown="startGesture($event, 'move')"
          @dblclick="toggleMaximized"
          @keydown="moveWithKeyboard"
        >
          <ChatIcon name="chat" />
          <h2 id="ml-chat-window-title">ML Chat</h2>
        </div>
        <div class="chat-window-actions">
          <button
            type="button"
            :aria-label="maximized ? '还原聊天窗口' : '最大化聊天窗口'"
            :title="maximized ? '还原聊天窗口' : '最大化聊天窗口'"
            @click="toggleMaximized"
          >
            <span class="chat-window-size-icon" aria-hidden="true" />
          </button>
          <button
            type="button"
            class="chat-window-close"
            aria-label="关闭聊天窗口"
            title="关闭聊天窗口"
            @click="emit('close')"
          >
            <span class="chat-window-close-icon" aria-hidden="true" />
          </button>
        </div>
      </header>
      <div class="chat-window-body">
        <ChatPanel
          :visible="open"
          :initial-contact="initialContact"
          :page="page"
          @unread-change="emit('unread-change', $event)"
        />
      </div>
      <template v-if="!maximized">
        <span
          v-for="edge in edges"
          :key="edge"
          class="chat-window-resizer"
          :data-edge="edge"
          aria-hidden="true"
          @pointerdown="startGesture($event, edge)"
        />
      </template>
    </section>
  </Teleport>
</template>

<style scoped>
.chat-window {
  position: fixed;
  z-index: 100;
  display: grid;
  grid-template-rows: 46px minmax(0, 1fr);
  border: 1px solid #b7ced5;
  border-radius: 13px;
  background: #f6fafb;
  box-shadow:
    0 18px 54px #13384642,
    0 4px 16px #13384624;
}

.chat-window.is-moving {
  user-select: none;
}

.chat-window-header {
  display: flex;
  align-items: stretch;
  min-width: 0;
  gap: 7px;
  padding-right: 8px;
  border-radius: 12px 12px 0 0;
  background: #153b4b;
  color: #f2fbfc;
}

.chat-window-drag {
  display: flex;
  min-width: 0;
  flex: 1;
  align-items: center;
  gap: 10px;
  padding: 0 15px;
  cursor: grab;
  touch-action: none;
  user-select: none;
}

.chat-window.is-moving .chat-window-drag {
  cursor: grabbing;
}

.chat-window.is-maximized .chat-window-drag {
  cursor: default;
}

.chat-window-drag .chat-icon {
  color: #a1ddd6;
}

.chat-window-drag h2 {
  overflow: hidden;
  margin: 0;
  font-size: 15px;
  font-weight: 650;
  letter-spacing: 0.01em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-window-actions {
  display: flex;
  align-items: center;
  gap: 3px;
}

.chat-window-actions button {
  display: grid;
  width: 34px;
  height: 32px;
  place-items: center;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: inherit;
}

.chat-window-actions button:hover {
  background: #285669;
}

.chat-window-actions .chat-window-close:hover {
  background: #8e4552;
}

.chat-window-actions button:focus-visible,
.chat-window-drag:focus-visible {
  outline: 2px solid #8edcd4;
  outline-offset: -4px;
}

.chat-window-size-icon {
  width: 12px;
  height: 12px;
  border: 1.5px solid currentColor;
  border-radius: 2px;
}

.is-maximized .chat-window-size-icon {
  position: relative;
  width: 10px;
  height: 10px;
  transform: translate(-1px, 1px);
}

.is-maximized .chat-window-size-icon::after {
  position: absolute;
  inset: -4px -4px 2px 2px;
  border: 1.5px solid currentColor;
  border-bottom: 0;
  border-left: 0;
  border-radius: 0 2px 0 0;
  content: "";
}

.chat-window-close-icon {
  position: relative;
  width: 14px;
  height: 14px;
}

.chat-window-close-icon::before,
.chat-window-close-icon::after {
  position: absolute;
  top: 6px;
  left: 0;
  width: 100%;
  height: 1.5px;
  border-radius: 1px;
  background: currentColor;
  content: "";
}

.chat-window-close-icon::before {
  transform: rotate(45deg);
}

.chat-window-close-icon::after {
  transform: rotate(-45deg);
}

.chat-window-body {
  min-height: 0;
  overflow: hidden;
  border-radius: 0 0 12px 12px;
  container: ml-chat-body / inline-size;
}

.chat-window-body :deep(.ml-chat) {
  grid-template-columns: clamp(190px, 32%, 255px) minmax(0, 1fr);
  height: 100%;
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

.chat-window-body :deep(.chat-title) {
  display: none;
}

.chat-window-body :deep(.chat-tools) {
  padding-top: 12px;
}

.chat-window-body :deep(.ml-chat.has-conversation .chat-sidebar),
.chat-window-body :deep(.chat-empty) {
  display: flex;
}

.chat-window-body :deep(.chat-back) {
  display: none;
}

@container ml-chat-body (max-width: 590px) {
  .chat-window-body :deep(.ml-chat) {
    grid-template-columns: minmax(0, 1fr);
  }

  .chat-window-body :deep(.ml-chat.has-conversation .chat-sidebar),
  .chat-window-body :deep(.chat-empty),
  .chat-window-body :deep(.chat-keyboard) {
    display: none;
  }

  .chat-window-body :deep(.chat-back) {
    display: grid;
    width: 32px;
    height: 32px;
  }

  .chat-window-body :deep(.chat-conversation-head) {
    min-height: 55px;
    padding: 6px 10px;
    --chat-avatar-size: 32px;
  }

  .chat-window-body :deep(.chat-conversation-head .chat-label) {
    display: none;
  }
}

.chat-window-resizer {
  position: absolute;
  z-index: 1;
  touch-action: none;
}

.chat-window-resizer[data-edge="n"],
.chat-window-resizer[data-edge="s"] {
  right: 11px;
  left: 11px;
  height: 9px;
  cursor: ns-resize;
}

.chat-window-resizer[data-edge="w"],
.chat-window-resizer[data-edge="e"] {
  top: 11px;
  bottom: 11px;
  width: 9px;
  cursor: ew-resize;
}

.chat-window-resizer[data-edge^="n"] {
  top: -4px;
}
.chat-window-resizer[data-edge^="s"] {
  bottom: -4px;
}
.chat-window-resizer[data-edge$="w"] {
  left: -4px;
}
.chat-window-resizer[data-edge$="e"] {
  right: -4px;
}

.chat-window-resizer[data-edge="nw"],
.chat-window-resizer[data-edge="ne"],
.chat-window-resizer[data-edge="sw"],
.chat-window-resizer[data-edge="se"] {
  width: 16px;
  height: 16px;
}

.chat-window-resizer[data-edge="nw"],
.chat-window-resizer[data-edge="se"] {
  cursor: nwse-resize;
}

.chat-window-resizer[data-edge="ne"],
.chat-window-resizer[data-edge="sw"] {
  cursor: nesw-resize;
}

.chat-window-resizer[data-edge="se"]::after {
  position: absolute;
  right: 6px;
  bottom: 6px;
  width: 7px;
  height: 7px;
  border-right: 2px solid #80a9b5;
  border-bottom: 2px solid #80a9b5;
  border-radius: 0 0 3px 0;
  pointer-events: none;
  content: "";
}
</style>
