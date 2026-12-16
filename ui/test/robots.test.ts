// Tests for which playground links search engines are told not to index. Run with `npm test`.
import { test } from "node:test";
import assert from "node:assert/strict";
import { noindex } from "../src/lib/robots.js";

test("a link that loads a schema or picks a step is not indexed", () => {
  assert.equal(noindex("https://linkml.ohi.dev/playground/?ohi=w3c/prov-o@2013"), true);
  assert.equal(noindex("https://linkml.ohi.dev/playground/?url=https://example.org/s.yaml"), true);
  assert.equal(noindex("https://linkml.ohi.dev/playground/?target=owl&utm_source=x"), true);
});

test("the playground itself is indexed, also with campaign parameters or a share fragment", () => {
  assert.equal(noindex("https://linkml.ohi.dev/playground/"), false);
  assert.equal(noindex("https://linkml.ohi.dev/playground/?utm_source=newsletter&ref=github"), false);
  assert.equal(noindex("https://linkml.ohi.dev/playground/#s=H4sIAAAAAAAAA"), false);
});
