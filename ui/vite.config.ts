import { fileURLToPath, URL } from "node:url";
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { defineConfig } from "vitest/config";
import { radarPreview } from "./radar-preview";

// The Spring Boot backend (dev profile). Override with AURATRADE_API, e.g. http://127.0.0.1:8081.
// 127.0.0.1, not localhost: dev binds the backend to IPv4 loopback only, and Node may try ::1 first.
const backend = process.env.AURATRADE_API ?? "http://127.0.0.1:8080";

export default defineConfig({
  plugins: [react(), tailwindcss(), radarPreview(backend)],
  resolve: { alias: { "@": fileURLToPath(new URL("./src", import.meta.url)) } },
  server: {
    port: backend === "http://127.0.0.1:8081" ? 5174 : 5173,
    strictPort: true,
    // Same origin in the browser: Vite forwards API calls, so the backend needs no CORS.
    proxy: {
      "/dev": backend,
      "/api": backend,
      "/actuator": backend,
    },
  },
  build: { sourcemap: true, chunkSizeWarningLimit: 900 },
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test/setup.ts"],
    css: false,
    restoreMocks: true,
    // Several sessions build on this machine at once; a busy CPU must not turn slow renders into failures.
    testTimeout: 15_000,
  },
});
