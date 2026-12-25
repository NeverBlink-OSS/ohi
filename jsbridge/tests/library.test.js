import assert from "node:assert/strict";
import { test } from "node:test";
import { inspect } from "node:util";
import { runInNewContext } from "node:vm";
import * as lb from "example-bridge/library";

const dune = () =>
  new lb.Book({ isbn: "1", title: "Dune", pages: 412, genre: "fiction", tags: ["a", "b"] });

const library = () =>
  new lb.Library({
    name: "City library",
    books: [dune(), { isbn: "2", title: "A Brief History of Time", genre: lb.Genre.science }],
    loans: [new lb.RoomLoan({ borrower: "Ann", room: "12", hours: 1.5 })],
  });

test("fields have the values of the Scala object", () => {
  const book = dune();
  assert.equal(book.title, "Dune");
  assert.equal(book.pages, 412);
  assert.equal(book.genre, "fiction");
  assert.deepEqual(book.tags, ["a", "b"]);
  assert.deepEqual(book.authors, []);
  assert.equal(new lb.Book({ isbn: "2", title: "x" }).pages, undefined);
});

test("objects given to Scala are not copied", () => {
  const book = dune();
  const shelf = new lb.Library({ name: "x", books: [book] });
  assert.equal(shelf.books[0], book);
  assert.equal(shelf.books, shelf.books);
  // A list that came from Scala goes back as the same list
  assert.equal(new lb.Library({ name: "y", books: shelf.books }).books, shelf.books);
});

test("objects cannot be changed", () => {
  const book = dune();
  assert.throws(() => (book.title = "x"), TypeError);
  assert.throws(() => book.tags.push("c"), TypeError);
});

test("copy changes some fields", () => {
  const book = dune();
  const other = book.copy({ title: "Dune Messiah", pages: null, genre: undefined });
  assert.equal(other.title, "Dune Messiah");
  assert.equal(other.pages, undefined);
  assert.equal(other.genre, "fiction");
  assert.equal(other.tags, book.tags);
  assert.equal(book.title, "Dune");
  assert.throws(() => book.copy({ title: null }), /Book.title: expected a string, got null/);
});

test("equals compares the fields", () => {
  assert.ok(dune().equals(dune()));
  assert.notEqual(dune(), dune());
  assert.ok(!dune().equals(dune().copy({ pages: 1 })));
  assert.ok(!dune().equals({ isbn: "1" }));
});

test("instanceof follows the hierarchy of the schema", () => {
  const [loan] = library().loans;
  assert.ok(loan instanceof lb.Loan);
  assert.ok(loan instanceof lb.RoomLoan);
  assert.ok(!(loan instanceof lb.BookLoan));
  assert.ok(!({} instanceof lb.Loan));
  assert.equal(loan.constructor, lb.RoomLoan);
  assert.throws(() => new lb.Loan({ borrower: "x" }), /Loan is abstract/);
});

test("wrong fields are refused with the reason", () => {
  assert.throws(() => new lb.Book({ isbn: "1" }), /^TypeError: Book.title is required$/);
  assert.throws(() => new lb.Book({ isbn: "1", titel: "x" }), /Book has no field 'titel'/);
  assert.throws(() => new lb.Book({ isbn: "1", title: 3 }), /Book.title: expected a string, got 3/);
  assert.throws(() => dune().copy({ pages: 1.5 }), /Book.pages: expected a 32-bit integer/);
  assert.throws(() => dune().copy({ pages: 2 ** 31 }), /Book.pages: expected a 32-bit integer/);
  assert.throws(() => dune().copy({ genre: "horror" }), /fiction, science, history/);
  assert.throws(() => dune().copy({ tags: "abc" }), /Book.tags: expected an array, got "abc"/);
  assert.throws(
    () => new lb.Library({ name: "x", books: [library()] }),
    /Library.books: expected a Book .* got a value of the class Library/,
  );
});

test("JSON uses the names of the schema, and can be read back", () => {
  const json = JSON.parse(JSON.stringify(library()));
  assert.deepEqual(json.loans, [{ borrower: "Ann", hours: 1.5, kind: "RoomLoan", room: "12" }]);
  assert.deepEqual(json.books[1], {
    genre: "science",
    isbn: "2",
    title: "A Brief History of Time",
  });
  const read = lb.Library.fromJSON(json);
  assert.ok(read.equals(library()));
  assert.ok(read.loans[0] instanceof lb.RoomLoan);
  assert.throws(
    () => lb.Loan.fromJSON({ kind: "CarLoan", borrower: "x" }),
    /'CarLoan' is not a kind of Loan. Use one of: BookLoan, RoomLoan/,
  );
});

test("functions are implemented in Scala", () => {
  const books = library();
  const result = lb.search({ library: books, query: "HISTOR" });
  assert.equal(result.total, 1);
  assert.equal(result.matches[0], books.books[1]);
  // The default of `limit` comes from the schema
  assert.equal(new lb.SearchRequest({ library: books, query: "" }).limit, 10);
  assert.equal(lb.search({ library: books, query: "", limit: 1 }).matches.length, 1);
  assert.equal(lb.countPages({ library: books }), 412);
  assert.throws(() => lb.search({ library: books }), /SearchRequest.query is required/);
});

test("a value that is left out differs from no value, if there is a default", () => {
  const request = new lb.SearchRequest({ library: library(), query: "", limit: null });
  assert.equal(request.limit, undefined);
  assert.equal(request.toJSON().limit, null);
  assert.ok(!Object.hasOwn(request.toObject(), "limit"));
  assert.equal(lb.SearchRequest.fromJSON(request.toJSON()).limit, undefined);
});

test("the type designator has to fit the class", () => {
  const init = { borrower: "Ann", room: "12" };
  const loan = new lb.RoomLoan({ ...init, kind: "RoomLoan" });
  assert.ok(loan.equals(new lb.RoomLoan(init)));
  assert.equal(loan.copy({ kind: null }).kind, "RoomLoan");
  const message = /RoomLoan.kind: 'BookLoan' is another class. Leave it out, or use RoomLoan/;
  assert.throws(() => new lb.RoomLoan({ ...init, kind: "BookLoan" }), message);
  assert.throws(() => loan.copy({ kind: "BookLoan" }), message);
});

test("only plain objects are taken as an object with fields", () => {
  for (const value of [Promise.resolve({}), new Date(), new Set(), new (class {})(), []]) {
    assert.throws(() => new lb.CountPagesRequest(value), /or an object with its fields/);
  }
  const bare = Object.assign(Object.create(null), { name: "x" });
  assert.equal(new lb.Author(bare).name, "x");
  // An object from another JS context has another `Object.prototype`
  assert.equal(new lb.Author(runInNewContext('({ name: "x" })')).name, "x");
});

test("errors of the schema are exceptions", () => {
  assert.throws(
    () => lb.findBook({ library: library(), isbn: "nope" }),
    (error) => {
      assert.ok(error instanceof lb.NotFoundException);
      assert.ok(error instanceof Error);
      assert.ok(error.error instanceof lb.NotFound);
      assert.equal(error.error.isbn, "nope");
      assert.equal(error.message, '{"isbn":"nope"}');
      return true;
    },
  );
});

test("Node prints the class and the fields", () => {
  assert.equal(
    inspect(new lb.Author({ name: "Frank Herbert", born: 1920 })),
    "Author { born: 1920, name: 'Frank Herbert' }",
  );
  assert.deepEqual(new lb.Author({ name: "x" }).toObject(), { name: "x" });
});
