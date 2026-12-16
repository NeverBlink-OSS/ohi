// Tests for markdown-mode.ts. Run with `npm test` (see run.mjs).
import { test } from "node:test";
import assert from "node:assert/strict";
import { StringStream } from "@codemirror/language";
import { markdown } from "../src/lib/markdown-mode.js";

/** The tokens of [[text]], as [style, text] pairs, without the unstyled ones. */
function tokens(text: string): [string, string][] {
  const state = markdown.startState!(2);
  const out: [string, string][] = [];
  for (const line of text.split("\n")) {
    const stream = new StringStream(line, 4, 2);
    while (!stream.eol()) {
      const style = markdown.token(stream, state);
      if (style) out.push([style, stream.current()]);
      stream.start = stream.pos;
    }
  }
  return out;
}

test("front matter is YAML, and only on the first line", () => {
  const found = tokens('---\ntype: "LinkML Class"\n---\n\n---\n');
  assert.deepEqual(found[0], ["meta", "---"]);
  assert.ok(found.some(([style, text]) => style === "string" && text === '"LinkML Class"'), JSON.stringify(found));
  // The closing `---` ends it, and a later `---` is a thematic break, not front matter
  assert.equal(found.filter(([style, text]) => style === "meta" && text === "---").length, 2);
  assert.deepEqual(found[found.length - 1], ["meta", "---"]);
  assert.ok(!tokens("# Title\n---\nkey: value\n").some(([style]) => style === "meta"));
});

test("headings, lists, links, code and comments", () => {
  const found = tokens(
    "<!-- Generated -->\n# Class: Person\n\n- **id** · `string` · [Status](../enums/status.md)\n",
  );
  assert.deepEqual(found, [
    ["comment", "<!-- Generated -->"],
    ["heading", "# Class: Person"],
    ["list", "- "],
    ["strong", "**id**"],
    ["monospace", "`string`"],
    ["link", "[Status]"],
    ["url", "(../enums/status.md)"],
  ]);
});

test("a fenced code block is code until its fence closes", () => {
  const found = tokens("```yaml\n# not a heading\n```\n# heading\n");
  assert.deepEqual(found, [
    ["meta", "```yaml"],
    ["monospace", "# not a heading"],
    ["meta", "```"],
    ["heading", "# heading"],
  ]);
});
