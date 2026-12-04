// Browser tests for the playground. They run against public/, served by test/serve.mjs, so build
// it with the Scala.js bundle first. From the repository root:
//   ./mill ui.bundle                 # or `./mill ui.check`
//   ./mill ui.npm test:browser
// Run `npx playwright install chromium` in ui/ once before the first run.
import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: "test/browser",
  reporter: "list",
  use: { baseURL: "http://localhost:4174" },
  webServer: {
    command: "node test/serve.mjs 4174",
    port: 4174,
    reuseExistingServer: !process.env.CI,
  },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
});
