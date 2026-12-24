// For ProtobufInteropSpec: reads messages with the classes that protobuf-es generates and writes
// them back. Each case has the path of a generated module, the name of a message schema in it,
// and the message in base64. For each case, the script writes the message read and written
// again, its JSON, and the message read back from that JSON.
//
// Usage: node roundtrip.mjs cases.json results.json
import { readFileSync, writeFileSync } from "node:fs";
import { pathToFileURL } from "node:url";
import { fromBinary, fromJson, toBinary, toJson } from "@bufbuild/protobuf";

const [casesPath, resultsPath] = process.argv.slice(2);
const cases = JSON.parse(readFileSync(casesPath, "utf8"));
const results = [];
for (const c of cases) {
  try {
    const mod = await import(pathToFileURL(c.module).href);
    const schema = mod[c.schema];
    if (!schema) throw new Error(`${c.module} has no ${c.schema}`);
    const message = fromBinary(schema, Buffer.from(c.binary, "base64"));
    const json = toJson(schema, message);
    const fromItsJson = fromJson(schema, json);
    results.push({
      id: c.id,
      binary: Buffer.from(toBinary(schema, message)).toString("base64"),
      json,
      jsonBinary: Buffer.from(toBinary(schema, fromItsJson)).toString("base64"),
    });
  } catch (e) {
    results.push({ id: c.id, error: String((e && e.stack) || e) });
  }
}
writeFileSync(resultsPath, JSON.stringify(results));
