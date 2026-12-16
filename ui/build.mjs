// esbuild bundler for the playground UI. Bundles src/main.ts + CodeMirror into public/dist/app.js
// and the generation worker into public/dist/worker.js, and minifies the (large, separately built)
// Scala.js bundle into public/dist/linkml.js.
//
// Run it through Mill, which builds the Scala.js bundle and passes its path in LINKML_SCALA_BUNDLE:
//   ./mill ui.bundle     # once (`npm run build`)
//   ./mill ui.watch      # and again on every change to src/ (`npm run watch`)
// `ui.check`, `ui.site` and `ui.serve` run it too. Run with npm directly, it leaves out linkml.js.
import * as esbuild from "esbuild";
import { existsSync, rmSync } from "node:fs";

// The Scala.js bundle, emitted by Mill's `generator.js.fullLinkJS`. The Mill `ui.*` tasks pass its
// path in LINKML_SCALA_BUNDLE (see `ui.scalaBundle`). We run esbuild over it to strip whitespace
// and rename locals.
// Loaded at runtime by app.js as a sibling `public/dist/linkml.js`.
const SCALA_BUNDLE = process.env.LINKML_SCALA_BUNDLE;

// Everything the browser loads is in public/, served as /playground/ on the site.
const DIST = "public/dist";

// main.ts is the page; worker/worker.ts is the generation worker it spawns as a sibling
// dist/worker.js. The ohi.dev SDK goes into its own dist/ohi.js. analytics.ts is loaded on its own
// by the playground and the landing page, as dist/analytics.js, and robots.ts by the playground, as
// dist/robots.js. All are emitted into dist/ by outdir.
const appOptions = {
  entryPoints: {
    app: "src/main.ts",
    worker: "src/worker/worker.ts",
    ohi: "@neverblink/ohi",
    analytics: "src/analytics.ts",
    robots: "src/robots.ts",
  },
  bundle: true,
  format: "esm",
  target: "es2020",
  outdir: DIST,
  sourcemap: true,
  minify: true,
  logLevel: "info",
  // Loaded at runtime from dist/linkml.js (see minifyScalaBundle), dist/mermaid/mermaid.js (see
  // mermaidOptions) and dist/ohi.js (above); keep esbuild from inlining any of them.
  external: ["./linkml.js", "./mermaid/mermaid.js", "./ohi.js"],
};

// Mermaid, for rendering the ER diagram, bundled into dist/mermaid/.
//
// `splitting` is what makes this worth doing: mermaid dynamically imports one chunk per diagram
// type, and splitting keeps those as separate files.
//
// Mermaid's own prebuilt ESM has the same shape, but its files are `.mjs`, and the JDK file server
// behind `./mill ui` serves those as application/octet-stream - which browsers refuse to execute as
// a module. Re-bundling gets us `.js`, servable by anything.
const mermaidOptions = {
  entryPoints: ["mermaid"],
  bundle: true,
  splitting: true,
  format: "esm",
  target: "es2020",
  outdir: `${DIST}/mermaid`,
  minify: true,
  logLevel: "info",
};

/** Chunk names carry a content hash, so a version bump leaves the previous set behind. esbuild does
 * not clean its outdir, so do it here rather than deploy an ever-growing pile of dead chunks. */
function buildMermaid() {
  rmSync(`${DIST}/mermaid`, { recursive: true, force: true });
  return esbuild.build(mermaidOptions);
}

// Minify the Scala.js bundle into dist/linkml.js. Skipped (with a warning) when
// LINKML_SCALA_BUNDLE is not set, so `npm run build` still works on its own; the
// Mill tasks build fullLinkJS first and set it.
async function minifyScalaBundle() {
  if (!SCALA_BUNDLE) {
    console.warn(
      `LINKML_SCALA_BUNDLE is not set; skipping ${DIST}/linkml.js ` +
        "(run `./mill ui.bundle` to build it with the Scala.js bundle).",
    );
    return;
  }
  if (!existsSync(SCALA_BUNDLE)) {
    throw new Error(`LINKML_SCALA_BUNDLE is ${SCALA_BUNDLE}, which does not exist.`);
  }
  await esbuild.build({
    entryPoints: [SCALA_BUNDLE],
    format: "esm",
    outfile: `${DIST}/linkml.js`,
    // Bundling for the browser makes esbuild fail on any import a browser cannot load, such as a
    // Node built-in. Without it, such an import only breaks the deployed page.
    bundle: true,
    platform: "browser",
    minify: true,
    logLevel: "info",
    // The Scala.js source map points at .scala sources that aren't served.
    sourcemap: false,
  });
}

if (process.argv.includes("--watch")) {
  await Promise.all([minifyScalaBundle(), buildMermaid()]);
  const ctx = await esbuild.context(appOptions);
  await ctx.watch();
  console.log("esbuild watching…");
} else {
  await Promise.all([
    esbuild.build(appOptions),
    buildMermaid(),
    minifyScalaBundle(),
  ]);
}
