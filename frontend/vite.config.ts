import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";
export default defineConfig({
  plugins: [vue()],
  define: {
    "import.meta.env.VITE_EMAIL_TEST_MODE": JSON.stringify(process.env.ML_EMAIL_TEST_MODE === "true"),
  },
  server: {
    port: 5173,
    proxy: { "/api": process.env.BACKEND_URL || "http://127.0.0.1:8080" },
  },
});
