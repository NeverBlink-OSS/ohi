import assert from "node:assert/strict";
import { test } from "node:test";
import * as edge from "example-bridge/edge";

test("a property can have a short name", () => {
  const names = Object.getOwnPropertyNames(edge.ShortNames.prototype).filter((n) => /^[a-z]{1,3}$/.test(n));
  for (const letter of "abcdefghijklmnopqrstuvwxyz") assert.ok(names.includes(letter), letter);
  const init = Object.fromEntries(["a", "r", "z", "ab", "id", "to", "key"].map((n) => [n, `${n}!`]));
  const object = new edge.ShortNames(init);
  assert.deepEqual(object.toObject(), init);
  assert.deepEqual(object.toJSON(), init);
  assert.ok(edge.ShortNames.fromJSON(init).equals(object));
  assert.equal(object.copy({ r: "x" }).r, "x");
});

test("a field that `slot_usage` makes required needs a value", () => {
  const person = new edge.Person({ name: "Ann", tags: ["a"] });
  assert.ok(new edge.Named({ name: null }).equals(new edge.Named()));
  assert.throws(() => new edge.Person({ tags: ["a"] }), /Person.name is required/);
  assert.throws(() => new edge.Person({ name: null, tags: ["a"] }), /Person.name is required/);
  assert.throws(() => person.copy({ name: null }), /Person.name is required/);
  assert.throws(() => person.copy({ tags: [] }), /Person.tags is required/);
  assert.throws(() => edge.Person.fromJSON({ name: "Ann", tags: null }), /Person.tags is required/);
});

test("JSON has an empty list if the slot is required", () => {
  const bag = new edge.Bag({ items: [] });
  assert.deepEqual(bag.toJSON(), { items: [] });
  assert.ok(edge.Bag.fromJSON(bag.toJSON()).equals(bag));
  assert.deepEqual(new edge.Named({ tags: [] }).toJSON(), {});
});

test("a float in a union is a short number", () => {
  const bag = new edge.Bag({ items: [], union: 1.2 });
  assert.equal(bag.union, 1.2);
  assert.equal(bag.toJSON().union, 1.2);
  assert.equal(new edge.Bag({ items: [], union: "1.2" }).union, "1.2");
});

test("a field takes the subclasses that its Scala type allows", () => {
  const circle = new edge.Circle({ radius: 1 });
  assert.equal(new edge.Holder({ shape: circle }).shape, circle);
  assert.throws(() => new edge.Holder({ shape: { label: "x" } }), /Shape is abstract/);

  const { animal } = new edge.Holder({ animal: { kind: "Dog", tricks: ["sit"] } });
  assert.ok(animal instanceof edge.Dog);
  assert.equal(new edge.Holder({ animal: { name: "x" } }).animal.constructor, edge.Animal);

  assert.equal(new edge.Holder({ part: { size: 1 } }).part.size, 1);
  assert.throws(
    () => new edge.Holder({ part: new edge.RoundPart() }),
    /Holder.part: expected a Part, and not one of its subclasses/,
  );
});

test("an identifier can be an integer", () => {
  const holder = new edge.Holder({ numbered: { 2: { next: 1 }, 1: {} } });
  assert.deepEqual([...holder.numbered.keys()], ["1", "2"]);
  assert.equal(holder.numbered.get("2").number, 2);
  assert.equal(holder.numbered.get("2").next, 1);
  assert.ok(edge.Holder.fromJSON(holder.toJSON()).equals(holder));
  assert.throws(() => new edge.Holder({ numbered: { a: {} } }), /expected a 32-bit integer, got "a"/);
});

test("an open class ignores other keys in JSON only", () => {
  assert.deepEqual(edge.Open.fromJSON({ known: "a", other: 1 }).toJSON(), { known: "a" });
  assert.throws(() => new edge.Open({ other: 1 }), /Open has no field 'other'/);
});

test("functions can do without parameters or a result", () => {
  const before = edge.lastPing();
  assert.equal(edge.ping(), undefined);
  assert.equal(edge.lastPing(), before + 1);
  assert.equal(edge.reset({ items: [] }), undefined);
  assert.equal(edge.lastPing(), 0);
});

test("the class of the parameters can have subclasses", () => {
  assert.equal(edge.partSize({ part: { size: 3 } }), 3);
  assert.equal(edge.partSize(new edge.Holder({ part: { size: 3 } })), 3);
  assert.equal(edge.partSize(), 0);
  assert.throws(() => edge.partSize(new edge.SmallHolder()), /partSize: expected a Holder, and not/);
});
