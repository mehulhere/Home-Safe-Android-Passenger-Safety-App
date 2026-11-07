import { fileURLToPath, URL } from "node:url";
import { defineConfig } from "vitest/config";

export default defineConfig({
  resolve: {
    alias: {
      "@": fileURLToPath(new URL(".", import.meta.url)),
    },
  },
  test: {
    exclude: ["src/integration/**/*.integration.test.ts", "node_modules/**"],
    coverage: {
      provider: "v8",
      reporter: ["text", "json-summary", "html"],
      reportsDirectory: "coverage",
      include: [
        "src/lib/**/*.ts",
        "src/worker/alert-worker.ts",
        "app/api/v1/**/route.ts",
      ],
      exclude: ["**/*.test.ts", "src/lib/db.ts", "src/lib/env.ts", "src/lib/providers/sms.ts"],
      thresholds: {
        functions: 100,
      },
    },
  },
});
