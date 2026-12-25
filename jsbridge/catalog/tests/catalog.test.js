import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const { models } = JSON.parse(readFileSync(process.env.CATALOG_MANIFEST, "utf8"));

/** Models with instances that cannot be read, and why. */
const anyOf = "The Scala class has a String for a slot with `any_of` ranges, whatever they are";
const unreadable = new Map(
  [
    "anyOf",
    "anyOfChain",
    "anyOfClassRanges",
    "anyOfEnums",
    "anyOfInlinedList",
    "anyOfMixins",
    "anyOfMultivalued",
    "anyOfNarrowing",
    "anyOfTypeOrClass",
    "anyOfWidening",
    "memberCardinality",
    "nestedExpressions",
  ].map((name) => [`booleanExpressions/${name}`, anyOf]),
);

/** Models with instances that are written in another form than they were read, and why. */
const otherForm = new Map([
  ["inlines/identifierAlias", "An entry with only the main value is written as that value"],
]);

/**
 * What a document leaves out when it is written: empty values, fields that are `null`, and optional
 * booleans that are `false`.
 */
function withoutEmpty(value) {
  if (Array.isArray(value)) return value.map(withoutEmpty);
  if (value === null || typeof value !== "object") return value;
  return Object.fromEntries(
    Object.entries(value)
      .filter(([, v]) => v !== null && v !== false && !(typeof v === "object" && Object.keys(v).length === 0))
      .map(([k, v]) => [k, withoutEmpty(v)]),
  );
}

/** Splits a document into the objects of the tree root. */
function rootObjects(model, document) {
  if (document === null) return [];
  if (model.form === "list") return document;
  if (model.form === "dict") {
    return Object.entries(document)
      .filter(([, value]) => value !== null && typeof value === "object" && !Array.isArray(value))
      .map(([id, value]) => ({ [model.key]: id, ...value }));
  }
  return [document];
}

/** Reads an instance and checks what comes out. */
function check(model, Root, json) {
  const object = Root.fromJSON(json);
  assert.ok(object instanceof Root);
  const written = JSON.parse(JSON.stringify(object));
  assert.ok(Root.fromJSON(written).equals(object), "reads back as an equal object");
  if (!otherForm.has(model.path)) assert.deepEqual(withoutEmpty(written), withoutEmpty(json));
}

for (const model of models) {
  test(model.path, async () => {
    assert.equal(model.error ?? null, null);
    const module = await import(`catalog-bridge/${model.module}`);
    if (!model.root) return;
    const objects = (model.instances ?? []).flatMap((text) => rootObjects(model, JSON.parse(text)));
    if (unreadable.has(model.path)) {
      // Fails when the model starts to work, so that the list above stays correct
      assert.throws(() => objects.forEach((json) => check(model, module[model.root], json)), TypeError);
    } else {
      objects.forEach((json) => check(model, module[model.root], json));
    }
  });
}
