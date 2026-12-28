import { defineConfig } from "vite";
export default defineConfig({
  server: {
    proxy: {
      "/v1": { target: "http://127.0.0.1:8080", ws: true, changeOrigin: false },
    },
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.endsWith("/longIsland.json")) return "long-island";
        },
      },
    },
  },
});
