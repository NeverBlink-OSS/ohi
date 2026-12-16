// Tests for paths.ts. Run with `npm test` (see run.mjs).
import { test } from "node:test";
import assert from "node:assert/strict";
import { byPath } from "../src/lib/paths.js";

test("files come before the files of folders, then by path", () => {
  const paths = ["enums/status.md", "classes/b.md", "index.md", "classes/a.md", "README.md"];
  assert.deepEqual(paths.sort(byPath), [
    "README.md",
    "index.md",
    "classes/a.md",
    "classes/b.md",
    "enums/status.md",
  ]);
  assert.deepEqual(["src/a/b.rs", "src/lib.rs", "Cargo.toml"].sort(byPath), [
    "Cargo.toml",
    "src/lib.rs",
    "src/a/b.rs",
  ]);
});
