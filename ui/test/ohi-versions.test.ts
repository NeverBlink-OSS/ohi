// Tests for ohi-versions.ts. Run with `npm test` (see run.mjs).
import { test } from "node:test";
import assert from "node:assert/strict";
import type { SearchHit } from "@neverblink/ohi";
import { groupHits, revisedVersion } from "../src/input/ohi-versions.js";

function hit(name: string, version: string, fields: Record<string, unknown> = {}): SearchHit {
  return { namespace: "ns", name, version, base_url: `https://hub.test/ns/${name}/${version}/`, ...fields } as SearchHit;
}

test("a revision is listed by the version it revises", () => {
  assert.equal(revisedVersion(hit("o", "1.0-revision-2026-12-01", { original_version: "1.0" })), "1.0");
  // Without original_version, from an older hub, the label says it.
  assert.equal(revisedVersion(hit("o", "1.0-revision-2026-12-01")), "1.0");
  assert.equal(revisedVersion(hit("o", "1.0")), "1.0");
});

test("each version is listed once, at its newest revision", () => {
  const groups = groupHits([
    hit("o", "1.0-revision-2026-11-19", { original_version: "1.0" }),
    hit("o", "2.0"),
    hit("o", "1.0"),
    hit("o", "1.0-revision-2026-11-20", { original_version: "1.0" }),
    hit("other", "3.0"),
  ]);
  assert.deepEqual(
    groups.map((g) => [g.key, g.versions.map((v) => v.version)]),
    [
      ["ns/o", ["2.0", "1.0-revision-2026-11-20"]],
      ["ns/other", ["3.0"]],
    ],
  );
});

test("the latest version may itself be a revision", () => {
  const [group] = groupHits([hit("o", "1.0"), hit("o", "1.0-revision-2026-12-01", { original_version: "1.0" })]);
  assert.deepEqual(group!.versions.map((v) => v.version), ["1.0-revision-2026-12-01"]);
});
