import assert from "node:assert/strict";
import { test } from "node:test";
import { ClassDefinition, SchemaDefinition, SlotDefinition } from "linkml-bridge/metamodel";

const people = () =>
  new SchemaDefinition({
    id: "https://example.org/people",
    name: "people",
    description: "People",
    prefixes: { linkml: "https://w3id.org/linkml/", schema: "http://schema.org/" },
    imports: ["linkml:types"],
    defaultRange: "string",
    classes: {
      Person: {
        classUri: "schema:Person",
        attributes: {
          id: { identifier: true },
          age: { range: "integer", minimumValue: 0 },
          nick: { deprecated: "Use id" },
        },
      },
    },
    enums: { Size: { permissibleValues: { small: { meaning: "schema:Small" }, big: null } } },
  });

test("a schema can be made from plain objects", () => {
  const person = people().classes.get("Person");
  assert.ok(person instanceof ClassDefinition);
  assert.equal(person.name, "Person");
  assert.equal(person.classUri, "schema:Person");
  assert.deepEqual([...person.attributes.keys()], ["id", "age", "nick"]);
  const age = person.attributes.get("age");
  assert.ok(age instanceof SlotDefinition);
  assert.equal(age.range, "integer");
  assert.equal(age.minimumValue, 0);
  assert.equal(age.required, false);
  assert.equal(age.deprecated, undefined);
});

test("the JSON of a schema has the form of a LinkML schema", () => {
  const json = JSON.parse(JSON.stringify(people()));
  assert.deepEqual(json, {
    id: "https://example.org/people",
    name: "people",
    description: "People",
    prefixes: { linkml: "https://w3id.org/linkml/", schema: "http://schema.org/" },
    imports: ["linkml:types"],
    default_range: "string",
    classes: {
      Person: {
        class_uri: "schema:Person",
        attributes: {
          id: { identifier: true },
          age: { range: "integer", minimum_value: 0 },
          nick: { deprecated: "Use id" },
        },
      },
    },
    enums: { Size: { permissible_values: { small: { meaning: "schema:Small" }, big: {} } } },
  });
  assert.ok(SchemaDefinition.fromJSON(json).equals(people()));
});

test("copy changes a schema and shares what stays the same", () => {
  const schema = people();
  const person = schema.classes.get("Person");
  const attributes = [...person.attributes.values()].filter((s) => s.deprecated === undefined);
  const changed = schema.copy({ classes: [person.copy({ attributes })] });
  assert.deepEqual([...changed.classes.get("Person").attributes.keys()], ["id", "age"]);
  assert.equal(changed.classes.get("Person").attributes.get("age"), person.attributes.get("age"));
  assert.equal(changed.enums, schema.enums);
  assert.equal(person.attributes.size, 3);
});

test("an annotation can be a value, also `null`", () => {
  const annotations = { colour: "red", flag: null, list: [1, { a: null }] };
  const cls = new ClassDefinition({ name: "A", annotations });
  assert.deepEqual(cls.toJSON().annotations, annotations);
  assert.ok(ClassDefinition.fromJSON(cls.toJSON()).equals(cls));
  // It is not frozen or shared with the object
  annotations.list.push(2);
  assert.equal(cls.toJSON().annotations.list.length, 2);
});

test("a message lists only some of the many slots", () => {
  assert.throws(
    () => new SlotDefinition({ name: "a", requird: true }),
    (error) => / and \d+ more$/.test(error.message) && error.message.length < 300,
  );
});

test("a wrong slot of the metamodel is refused", () => {
  assert.throws(() => new SlotDefinition({ name: "a", requird: true }), /has no field 'requird'/);
  assert.throws(() => new SlotDefinition({ name: "a", required: "yes" }), /SlotDefinition.required/);
});
