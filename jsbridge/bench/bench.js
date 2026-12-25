// Compares the objects of the bridge with plain JS objects:
//
//   ./mill jsbridge.testProject
//   node jsbridge/bench/bench.js out/jsbridge/testProject.dest

import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { gzipSync } from "node:zlib";

const modules = resolve(process.argv[2], "node_modules");
const load = (path) => import(pathToFileURL(join(modules, path)).href);

const start = performance.now();
const { SlotDefinition } = await load("linkml-bridge/metamodel.js");
console.log(`import the metamodel: ${(performance.now() - start).toFixed(0)} ms`);
const { Book, Library } = await load("example-bridge/library.js");

/** Prints the best time per item of `count` items. */
function bench(name, count, run) {
  for (let i = 0; i < 200; i++) run();
  let best = Infinity;
  for (let round = 0; round < 20; round++) {
    const from = performance.now();
    for (let i = 0; i < 20; i++) run();
    best = Math.min(best, (performance.now() - from) / 20);
  }
  console.log(`${name.padEnd(52)} ${((best * 1e6) / count).toFixed(1).padStart(9)} ns`);
}

// A copy of the function for each kind of object, so that each is optimized for that kind only
const reader = () =>
  new Function(
    "slots",
    `let n = 0;
     for (const s of slots) n += s.name.length + (s.required ? 1 : 0) + (s.range ?? "").length;
     return n;`,
  );
const lister = () =>
  new Function("slots", "let n = 0; for (const s of slots) n += s.mixins.length; return n;");

const slots = Array.from(
  { length: 1300 },
  (_, i) =>
    new SlotDefinition({
      name: `slot ${i}`,
      required: i % 3 === 0 ? true : undefined,
      range: i % 2 === 0 ? "string" : undefined,
      mixins: i % 4 === 0 ? ["a", "b"] : [],
    }),
);
const plain = slots.map((s) => ({
  name: s.name,
  required: s.required,
  range: s.range,
  mixins: s.mixins,
}));
console.log(`\nper slot, over ${slots.length} slot definitions`);
const read = reader();
bench("read 3 fields, plain JS objects", slots.length, () => read(plain));
const readBridge = reader();
bench("read 3 fields, bridge", slots.length, () => readBridge(slots));
const list = lister();
bench("read a list, plain JS objects", slots.length, () => list(plain));
const listBridge = lister();
bench("read a list, bridge", slots.length, () => listBridge(slots));

console.log("\nper object");
const fields = (i) => ({ isbn: `${i}`, title: "Dune", pages: 412, genre: "fiction", tags: ["a", "b"] });
const range = Array.from({ length: 1000 }, (_, i) => i);
bench("make a Book of 5 fields", 1000, () => range.map((i) => new Book(fields(i))));
const book = new Book(fields(1));
bench("copy a Book with 1 change", 1000, () => range.map((i) => book.copy({ pages: i })));
const [slot] = slots;
bench("copy a SlotDefinition with 1 change", 1000, () => range.map((i) => slot.copy({ rank: i })));
const library = new Library({ name: "x", books: range.map(fields) });
bench("write a Book to JSON", 1000, () => JSON.stringify(library));
const json = JSON.parse(JSON.stringify(library));
bench("read a Book from parsed JSON", 1000, () => Library.fromJSON(json));

console.log("\nsize of the packages");
for (const name of ["example-bridge", "linkml-bridge"]) {
  const files = readdirSync(join(modules, name)).filter((f) => f.endsWith(".js"));
  const bytes = files.reduce((n, f) => n + statSync(join(modules, name, f)).size, 0);
  const zipped = files.reduce(
    (n, f) => n + gzipSync(readFileSync(join(modules, name, f))).length,
    0,
  );
  console.log(`${name}: ${(bytes / 1e6).toFixed(1)} MB, ${(zipped / 1e6).toFixed(2)} MB gzipped`);
}
