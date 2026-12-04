// Uses @neverblink/ohi as an npm project that installed it would: `./mill ohi.typescript.check`
// installs the package into a new project and runs a copy of this file there, with the path of a
// publication as its argument. Not part of `npm test`, which uses the sources in this folder.
import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import { decodePublication } from "@neverblink/ohi";
import { readLock } from "@neverblink/ohi/node";

const publication = decodePublication(await readFile(process.argv[2], "utf8"));
assert.equal(publication.namespace, "example");
assert.equal(publication.name, "sensors");
assert.equal(publication.version, "1.0.0");

const lock = '{"format_version":1,"selections":[],"files":[]}';
const expected = { format_version: 1, selections: [], files: [] };
await writeFile("ohi.lock.json", lock);
assert.deepEqual(await readLock("ohi.lock.json"), expected);
console.log("The installed package works.");
