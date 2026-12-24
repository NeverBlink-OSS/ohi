// Tests for doc-links.ts. Run with `npm test` (see run.mjs).
import { test } from "node:test";
import assert from "node:assert/strict";
import { isPageLink, markdownPage, resolvePageLink } from "../src/lib/doc-links.js";

test("a link to another page is a relative path", () => {
  assert.ok(isPageLink("classes/person.html"));
  assert.ok(isPageLink("../slots/name.html"));
  // A relative link in a description. The page view says there is no such page.
  assert.ok(isPageLink("spec.md"));
  assert.ok(!isPageLink("https://example.org/spec.html"));
  assert.ok(!isPageLink("mailto:someone@example.org"));
  assert.ok(!isPageLink("/spec.html"));
  assert.ok(!isPageLink("//example.org/spec.html"));
  assert.ok(!isPageLink("#class-person"));
});

test("a link to another page leads to its path from the folder of the index", () => {
  assert.equal(resolvePageLink("index.html", "classes/person.html"), "classes/person.html");
  assert.equal(resolvePageLink("classes/person.html", "agent.html"), "classes/agent.html");
  assert.equal(resolvePageLink("classes/person.html", "../slots/name.html"), "slots/name.html");
  assert.equal(resolvePageLink("classes/person.html", "../index.html"), "index.html");
  assert.equal(resolvePageLink("index.html", "classes/gr%C3%B6%C3%9Fe.html"), "classes/größe.html");
});

test("the Markdown of a page has the same path, ending in .md", () => {
  assert.equal(markdownPage("index.html"), "index.md");
  assert.equal(markdownPage("classes/person.html"), "classes/person.md");
});
