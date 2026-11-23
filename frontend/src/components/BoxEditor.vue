<script setup lang="ts">
import { ref, computed, watch, onUnmounted } from "vue";
import { imageURL, type Row } from "../api";
const props = withDefaults(
  defineProps<{
    result: Row;
    modelValue: Row[];
    editable?: boolean;
    showBoxes?: boolean;
    filterClass?: number | null;
  }>(),
  { showBoxes: true },
);
const emit = defineEmits<{
  "update:modelValue": [Row[]];
  selected: [number];
}>();
const src = ref(""),
  svg = ref<SVGSVGElement>(),
  selected = ref(-1),
  adding = ref(false);
const colors = [
  "#2dd4bf",
  "#60a5fa",
  "#fbbf24",
  "#fb7185",
  "#34d399",
  "#c084fc",
  "#94a3b8",
  "#f97316",
  "#a3e635",
  "#38bdf8",
];
const boxes = computed(() => props.modelValue);
const visible = (box: Row) =>
  props.showBoxes !== false &&
  (props.filterClass == null || box.class_id === props.filterClass);
let serial = 0;
watch(
  () => props.result.image_id,
  async (id) => {
    const version = ++serial;
    const next = await imageURL(id);
    if (version !== serial) {
      URL.revokeObjectURL(next);
      return;
    }
    URL.revokeObjectURL(src.value);
    src.value = next;
    selected.value = -1;
  },
  { immediate: true },
);
onUnmounted(() => {
  serial++;
  URL.revokeObjectURL(src.value);
});
let drag: {
  index: number;
  kind: string;
  x: number;
  y: number;
  original: number[];
} | null = null;
function point(event: PointerEvent) {
  // SVG matrix accounts for viewBox, CSS scale and letterboxing; store only original pixels.
  const matrix = svg.value!.getScreenCTM()!;
  const p = new DOMPoint(event.clientX, event.clientY).matrixTransform(
    matrix.inverse(),
  );
  return [
    Math.max(0, Math.min(props.result.width, p.x)),
    Math.max(0, Math.min(props.result.height, p.y)),
  ];
}
function start(event: PointerEvent, index: number, kind: string) {
  if (!props.editable) {
    if (index >= 0) emit("selected", index);
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  const [x, y] = point(event);
  if (adding.value) {
    const next = JSON.parse(JSON.stringify(props.modelValue));
    next.push({
      id: crypto.randomUUID(),
      class_id: 4,
      confidence: null,
      xyxy: [x, y, x + 1, y + 1],
      source: "manual",
    });
    emit("update:modelValue", next);
    index = next.length - 1;
    kind = "new";
    adding.value = false;
    drag = { index, kind, x, y, original: [x, y, x, y] };
  } else {
    if (index < 0) {
      selected.value = -1;
      return;
    }
    drag = { index, kind, x, y, original: [...props.modelValue[index].xyxy] };
  }
  selected.value = index;
  emit("selected", index);
  svg.value!.setPointerCapture(event.pointerId);
}
function move(event: PointerEvent) {
  if (!drag) return;
  const [x, y] = point(event),
    a = [...drag.original],
    w = props.result.width,
    h = props.result.height;
  if (drag.kind === "move") {
    const dx = Math.max(-a[0], Math.min(w - a[2], x - drag.x)),
      dy = Math.max(-a[1], Math.min(h - a[3], y - drag.y));
    a[0] += dx;
    a[2] += dx;
    a[1] += dy;
    a[3] += dy;
  } else if (drag.kind === "resize") {
    a[2] = Math.max(a[0] + 1, x);
    a[3] = Math.max(a[1] + 1, y);
  } else {
    a[0] = Math.min(drag.x, x);
    a[1] = Math.min(drag.y, y);
    a[2] = Math.max(drag.x, x);
    a[3] = Math.max(drag.y, y);
  }
  const next = JSON.parse(JSON.stringify(props.modelValue));
  next[drag.index].xyxy = a;
  emit("update:modelValue", next);
}
function stop() {
  if (drag?.kind === "new") {
    const next = props.modelValue.filter(
      (b) => b.xyxy[2] - b.xyxy[0] >= 1 && b.xyxy[3] - b.xyxy[1] >= 1,
    );
    emit("update:modelValue", next);
  }
  drag = null;
}
</script>
<template>
  <div class="editor">
    <div v-if="editable" class="editor-tools">
      <el-button
        size="small"
        :type="adding ? 'primary' : 'default'"
        @click="adding = !adding"
        >{{ adding ? "请在图片上拖动绘制" : "补充漏检框" }}</el-button
      ><span>拖动框移动 · 拖动右下角调整大小 · 坐标为原图像素</span>
    </div>
    <svg
      ref="svg"
      :viewBox="`0 0 ${result.width} ${result.height}`"
      class="box-canvas"
      :style="{
        aspectRatio: `${result.width}/${result.height}`,
        cursor: adding ? 'crosshair' : 'default',
      }"
      @pointerdown="start($event, -1, '')"
      @pointermove="move"
      @pointerup="stop"
      @pointercancel="stop"
    >
      <image
        :href="src"
        x="0"
        y="0"
        :width="result.width"
        :height="result.height"
      />
      <g v-for="(box, index) in boxes" :key="box.id" v-show="visible(box)">
        <rect
          :x="box.xyxy[0]"
          :y="box.xyxy[1]"
          :width="box.xyxy[2] - box.xyxy[0]"
          :height="box.xyxy[3] - box.xyxy[1]"
          :stroke="colors[box.class_id]"
          :stroke-width="selected === index ? 4 : 2"
          vector-effect="non-scaling-stroke"
          fill="transparent"
          :class="{ movable: editable }"
          @pointerdown="start($event, index, 'move')"
        />
        <text
          :x="box.xyxy[0] + 3"
          :y="Math.max(result.height * 0.025, box.xyxy[1] - 5)"
          :fill="colors[box.class_id]"
          :font-size="Math.max(13, result.width / 46)"
          stroke="#09212c"
          stroke-width=".8"
          paint-order="stroke"
          pointer-events="none"
        >
          {{
            [
              "海参",
              "海胆",
              "扇贝",
              "海星",
              "鱼类",
              "珊瑚",
              "潜水员",
              "乌贼",
              "海龟",
              "水母",
            ][box.class_id]
          }}
          {{
            box.confidence == null
              ? "人工新增"
              : (box.confidence * 100).toFixed(0) + "%"
          }}
        </text>
        <rect
          v-if="editable && selected === index"
          :x="box.xyxy[2] - result.width * 0.012"
          :y="box.xyxy[3] - result.width * 0.012"
          :width="result.width * 0.024"
          :height="result.width * 0.024"
          fill="white"
          :stroke="colors[box.class_id]"
          class="resize-handle"
          @pointerdown="start($event, index, 'resize')"
        />
      </g>
    </svg>
  </div>
</template>
