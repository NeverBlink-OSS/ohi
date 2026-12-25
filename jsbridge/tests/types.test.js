import assert from "node:assert/strict";
import { test } from "node:test";
import * as types from "example-bridge/types";

/** A value of each type: what is given, what is read, and what JSON has. */
const values = {
  stringValue: ["a\0é😀", "a\0é😀", "a\0é😀"],
  integerValue: [-(2 ** 31), -(2 ** 31), -(2 ** 31)],
  booleanValue: [true, true, true],
  floatValue: [1.2, 1.2, 1.2],
  doubleValue: [0.1, 0.1, 0.1],
  decimalValue: ["0.30", "0.30", 0.3],
  timeValue: ["12:30:00", "12:30:00", "12:30:00"],
  dateValue: ["2024-02-29", "2024-02-29", "2024-02-29"],
  datetimeValue: ["2024-02-29T12:30:00Z", "2024-02-29T12:30:00Z", "2024-02-29T12:30:00Z"],
  dateOrDatetimeValue: ["2024-02-29", "2024-02-29", "2024-02-29"],
  uriorcurieValue: ["ex:a", "ex:a", "ex:a"],
  curieValue: ["ex:a", "ex:a", "ex:a"],
  uriValue: ["https://example.org/a", "https://example.org/a", "https://example.org/a"],
  ncnameValue: ["a", "a", "a"],
  jsonpointerValue: ["/a", "/a", "/a"],
  jsonpathValue: ["$.a", "$.a", "$.a"],
  sparqlpathValue: ["ex:a/ex:b", "ex:a/ex:b", "ex:a/ex:b"],
  langstringValue: [{ en: "a", pl: "b" }, { en: "a", pl: "b" }, { en: "a", pl: "b" }],
  shortCodeValue: ["ABC", "ABC", "ABC"],
  percentValue: [5, 5, 5],
  stringOrIntegerValue: [5, 5, 5],
};
const pick = (index) =>
  Object.fromEntries(Object.entries(values).map(([name, all]) => [name, all[index]]));
const lists = (fields) =>
  Object.fromEntries(Object.entries(fields).map(([name, value]) => [name, [value, value]]));

for (const [name, wrap] of [
  ["Required", (fields) => fields],
  ["Optional", (fields) => fields],
  ["Multivalued", lists],
]) {
  test(`every type, ${name.toLowerCase()}`, () => {
    const object = new types[name](wrap(pick(0)));
    for (const [field, value] of Object.entries(wrap(pick(1)))) {
      assert.deepEqual(object[field], value, field);
    }
    const json = object.toJSON();
    for (const [field, value] of Object.entries(wrap(pick(2)))) {
      assert.deepEqual(json[field.replace(/[A-Z]/g, (c) => `_${c.toLowerCase()}`)], value, field);
    }
    const again = types[name].fromJSON(JSON.parse(JSON.stringify(json)));
    // JSON has a decimal as a number, which leaves out trailing zeros
    const { decimalValue } = again;
    assert.deepEqual([decimalValue].flat().map(Number), [json.decimal_value].flat());
    assert.ok(again.equals(object.copy({ decimalValue })));
  });
}

test("floats are the shortest number with the same value", () => {
  for (const value of [0, -1.5, 0.1, 3.4028235e38, 1.5e-37, 16777216, 123456.79]) {
    assert.equal(new types.Optional({ floatValue: value }).floatValue, value);
  }
  assert.equal(new types.Optional({ floatValue: 1 / 3 }).floatValue, 0.33333334);
  assert.equal(new types.Optional({ floatValue: NaN }).floatValue, NaN);
});

test("a union holds a value of either type", () => {
  assert.equal(new types.Optional({ stringOrIntegerValue: "5" }).stringOrIntegerValue, "5");
  assert.equal(new types.Optional({ stringOrIntegerValue: 5 }).stringOrIntegerValue, 5);
  assert.throws(
    () => new types.Optional({ stringOrIntegerValue: true }),
    /expected a value of string \| number, got true/,
  );
});

test("-0 is an integer", () => {
  assert.equal(new types.Optional({ integerValue: -0 }).integerValue, 0);
});

test("values of the wrong type are refused", () => {
  for (const [field, value] of [
    ["booleanValue", 1],
    ["dateValue", 5],
    ["decimalValue", "1,5"],
    ["langstringValue", {}],
    ["langstringValue", { en: 1 }],
    ["doubleValue", "1"],
  ]) {
    assert.throws(
      () => new types.Optional({ [field]: value }),
      (error) => error instanceof TypeError && error.message.startsWith(`Optional.${field}`),
    );
  }
});

test("a dict takes a Map, an object or a list", () => {
  const leaf = new types.Tree({ id: "a" });
  const expected = new types.Tree({ id: "root", named: [leaf] });
  for (const named of [new Map([["a", leaf]]), { a: leaf }, { a: {} }, { a: null }, [{ id: "a" }]]) {
    assert.ok(new types.Tree({ id: "root", named }).equals(expected));
  }
  assert.equal(expected.named.get("a"), leaf);
  assert.deepEqual([...expected.named.keys()], ["a"]);
  assert.deepEqual(expected.toJSON(), { id: "root", named: { a: {} } });
  assert.ok(types.Tree.fromJSON(expected.toJSON()).equals(expected));
  assert.throws(() => new types.Tree({ id: "r", named: { b: leaf } }), /'a' is under the key 'b'/);
  const twice = [{ id: "a" }, { id: "a" }];
  assert.throws(() => new types.Tree({ id: "r", named: twice }), /two objects have the identifier 'a'/);
  assert.ok(new types.Tree({ id: "root", named: new Set([leaf]) }).equals(expected));
  assert.throws(() => expected.named.set("b", leaf), /read-only/);
  assert.throws(() => expected.named.clear(), /read-only/);
});

test("keys that look like numbers or JS internals stay in order", () => {
  const ids = ["b", "10", "2", "__proto__", "constructor"];
  const tree = new types.Tree({ id: "r", named: ids.map((id) => ({ id })) });
  assert.deepEqual([...tree.named.keys()], ids);
  assert.ok(Object.hasOwn(tree.toJSON().named, "__proto__"));
});
