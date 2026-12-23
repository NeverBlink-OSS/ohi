// Runs the UI unit tests. Run them with `./mill ui.npm test`, or `./mill ui.check`, which also
// type-checks and bundles the UI. They need nothing from Mill, so `npm test` in ui/ works too.
// Each test file is bundled with esbuild into dist/test/ first, so the tests run with any Node.js
// version that has `node --test`.
import * as esbuild from "esbuild";
import { spawnSync } from "node:child_process";

const TESTS = [
  "test/analytics.test.ts",
  "test/doc-links.test.ts",
  "test/markdown-mode.test.ts",
  "test/ohi-versions.test.ts",
  "test/paths.test.ts",
  "test/robots.test.ts",
  "test/targets.test.ts",
];
const OUT = "dist/test";

await esbuild.build({
  entryPoints: TESTS,
  bundle: true,
  format: "esm",
  platform: "node",
  target: "node16",
  outdir: OUT,
  outExtension: { ".js": ".mjs" },
  // node:test and node:assert come with Node.js.
  external: ["node:*"],
  logLevel: "warning",
});

const outputs = TESTS.map((t) => `${OUT}/${t.slice("test/".length).replace(/\.ts$/, ".mjs")}`);
const run = spawnSync(process.execPath, ["--test", ...outputs], { stdio: "inherit" });
process.exit(run.status ?? 1);
