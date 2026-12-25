// Checked with tsc: the declarations accept what works, and refuse what does not.

import * as lb from "example-bridge/library";
import * as edge from "example-bridge/edge";
import { Optional, Tree } from "example-bridge/types";
import { ClassDefinition, SchemaDefinition, SlotDefinition } from "linkml-bridge/metamodel";

const book = new lb.Book({ isbn: "1", title: "Dune", genre: "fiction", tags: new Set(["a"]) });
const title: string = book.title;
const pages: number | undefined = book.pages;
const genre: lb.Genre | undefined = book.genre;
const copy: lb.Book = book.copy({ pages: null });

// @ts-expect-error: `title` is required
new lb.Book({ isbn: "1" });
// @ts-expect-error: there is no such genre
book.copy({ genre: "horror" });
// @ts-expect-error: fields cannot be set
book.title = "x";
// @ts-expect-error: lists cannot be changed
book.tags.push("x");
// @ts-expect-error: `Loan` is abstract
new lb.Loan({ borrower: "x" });
// Every field of these is optional
new Optional();
new Optional({});

function describe(loan: lb.Loan): string {
  if (loan instanceof lb.RoomLoan) return `${loan.borrower}: ${loan.room}`;
  if (loan instanceof lb.BookLoan) return `${loan.borrower}: ${loan.book.title}`;
  return loan.borrower;
}

const library = new lb.Library({ name: "x", books: [book, { isbn: "2", title: "y" }] });
const total: number = lb.search({ library, query: "x" }).total;
try {
  lb.findBook({ library, isbn: "3" });
} catch (error) {
  if (error instanceof lb.NotFoundException) error.error.isbn.toUpperCase();
}

new Tree({ id: "a", named: { b: {}, c: new Tree({ id: "c" }), d: null } }).named.get("b")?.children;

const cls = new ClassDefinition({
  name: "Person",
  isA: "Thing",
  attributes: { id: { identifier: true }, name: new SlotDefinition({ name: "name" }) },
  annotations: { colour: "red" },
});
const slots: string[] = [...cls.attributes.values()].map((slot) => slot.name);

// A simple dict takes the values under their keys, but not without the keys
const schema = { id: "https://example.org/a", name: "a" };
new SchemaDefinition({ ...schema, prefixes: { ex: "https://example.org/" } });
new SchemaDefinition({ ...schema, prefixes: new Map([["ex", "https://example.org/"]]) });
new SchemaDefinition({ ...schema, classes: new Map([["A", cls]]).values() });
// @ts-expect-error: these have no key
new SchemaDefinition({ ...schema, prefixes: ["https://example.org/"] });

// The type designator selects the fields
new lb.Library({ name: "x", loans: [{ kind: "RoomLoan", borrower: "Ann", room: "12" }] });
new edge.Holder({ animal: { kind: "Dog", tricks: ["sit"] } });
new edge.Holder({ animal: { name: "x" } });
// @ts-expect-error: a BookLoan has no room
new lb.Library({ name: "x", loans: [{ kind: "BookLoan", borrower: "Ann", room: "12" }] });
// @ts-expect-error: an abstract class without a type designator needs an object of a subclass
new edge.Holder({ shape: { label: "x" } });

edge.ping() satisfies void;
edge.partSize({ part: { size: 3 } }) satisfies number;

export { copy, describe, genre, pages, slots, title, total };
