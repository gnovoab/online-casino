import { defineConfig } from "vitest/config";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  server: {
    proxy: {
      // Football Sportsbook Player API (Slice 1) is a same-site service on its own
      // local port; these prefixes route before the casino `/v1` fallback.
      "/v1/matches": {
        target: "http://localhost:8082",
        changeOrigin: false,
      },
      "/v1/bets": {
        target: "http://localhost:8082",
        changeOrigin: false,
      },
      // slot-engine defaults to 8080 like casino: run it locally with SERVER_PORT=8083.
      "/v1/slots/": {
        target: "http://localhost:8083",
        changeOrigin: false,
      },
      "/v1": {
        target: "http://localhost:8080",
        changeOrigin: false,
      },
    },
  },
  preview: {
    // Local-only Core Platform preview (board #199); served from immutable artefacts by preview.sh.
    host: "127.0.0.1",
    port: 14173,
    strictPort: true,
    proxy: {
      // preview.sh does not start slot-engine, and its casino profile disables the wallet calls.
      "/v1/slots/": {
        target: "http://127.0.0.1:18083",
        changeOrigin: false,
      },
      "/v1": {
        target: "http://127.0.0.1:18080",
        changeOrigin: false,
      },
    },
  },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: "./src/test/setup.ts",
    // In CI, also write JUnit XML for the aggregate quality gate.
    reporters: process.env.CI ? ["default", "github-actions", "junit"] : ["default"],
    outputFile: { junit: "test-results/junit.xml" },
    coverage: {
      provider: "v8",
      reporters: ["text", "lcov", "json-summary"],
      include: ["src/**/*.{ts,tsx}"],
      exclude: [
        "src/main.tsx",
        "src/test/**",
        "src/api/schema.d.ts",
        "src/api/footballSchema.d.ts",
        "src/api/slotsSchema.d.ts",
        "src/**/*.test.{ts,tsx}",
      ],
      thresholds: {
        lines: 80,
        statements: 80,
        functions: 80,
        branches: 80,
      },
    },
  },
});
