// The importers the playground can run, which turn another format into a LinkML schema, shared by
// the UI and the worker in the same way as the generators (see targets.ts).
import type { LoadResult } from "../linkml";
import type { Importer, OptionValues } from "./types.js";
import { converterOptions } from "./options.js";
import { EXAMPLE_NEO4J, EXAMPLE_OSSIE, EXAMPLE_OWL, EXAMPLE_SHACL } from "./examples.js";

export const IMPORTERS: Importer[] = [
  {
    id: "ossie",
    label: "Apache Ossie",
    docs: "importers/ossie/",
    inputLabel: "Ossie ontology (YAML or JSON)",
    reverses: ["ossie"],
    lang: (o) => (o.format === "json" ? "json" : "yaml"),
    example: EXAMPLE_OSSIE,
    ohiFormats: [{ format: "ossie-yaml", label: "Ossie", name: "Ossie" }],
    options: [
      { key: "schema_id", type: "text", label: "Schema id", placeholder: "https://… (optional)" },
      { key: "full_uris", type: "checkbox", label: "Full URIs", title: "Write URIs in full, instead of as CURIEs" },
      { key: "format", type: "select", label: "Format", choices: ["yaml", "json"], default: "yaml" },
    ],
    load: (api, input, o) => api.loadFromOssie(input, converterOptions(o)),
  },
  {
    id: "neo4jOntology",
    label: "Neo4j ontology",
    docs: "importers/neo4j-ontology/",
    inputLabel: "Neo4j ontology model (YAML or JSON)",
    reverses: ["neo4jOntology"],
    lang: (o) => (o.format === "json" ? "json" : "yaml"),
    example: EXAMPLE_NEO4J,
    ohiFormats: [{ format: "neo4j-yaml", label: "Neo4j", name: "Neo4j ontology (YAML)" }],
    options: [
      { key: "schema_id", type: "text", label: "Schema id", placeholder: "https://… (optional)" },
      { key: "full_uris", type: "checkbox", label: "Full URIs", title: "Write URIs in full, instead of as CURIEs" },
      { key: "format", type: "select", label: "Format", choices: ["yaml", "json"], default: "yaml" },
    ],
    load: (api, input, o) => api.loadFromNeo4jOntology(input, converterOptions(o)),
  },
  {
    id: "owl",
    label: "OWL 2 / RDFS",
    docs: "importers/owl/",
    inputLabel: "OWL 2 or RDFS ontology (Turtle)",
    reverses: ["owl", "rdfs"],
    inputLang: "turtle",
    lang: (o) => (o.format === "json" ? "json" : "yaml"),
    example: EXAMPLE_OWL,
    // The importer reads Turtle only, so the RDF/XML files on ohi.dev are not on offer.
    ohiFormats: [
      { format: "owl-turtle", label: "OWL", name: "OWL (Turtle)" },
      { format: "rdfs-turtle", label: "RDFS", name: "RDFS (Turtle)" },
    ],
    options: [
      {
        key: "list_not_imported",
        type: "checkbox",
        label: "Not imported",
        title: "List what could not be imported, in comments at the top",
        showIf: (o) => o.format !== "json",
      },
      { key: "full_uris", type: "checkbox", label: "Full URIs", title: "Write URIs in full, instead of as CURIEs" },
      { key: "format", type: "select", label: "Format", choices: ["yaml", "json"], default: "yaml" },
    ],
    load: (api, input, o) => api.loadFromOwl(input, converterOptions(o)),
  },
  {
    id: "shacl",
    label: "SHACL",
    docs: "importers/shacl/",
    inputLabel: "SHACL shapes (Turtle)",
    reverses: ["shacl"],
    inputLang: "turtle",
    lang: (o) => (o.format === "json" ? "json" : "yaml"),
    example: EXAMPLE_SHACL,
    ohiFormats: [{ format: "shacl-turtle", label: "SHACL", name: "SHACL (Turtle)" }],
    options: [
      { key: "schema_id", type: "text", label: "Schema id", placeholder: "https://… (optional)" },
      { key: "full_uris", type: "checkbox", label: "Full URIs", title: "Write URIs in full, instead of as CURIEs" },
      { key: "format", type: "select", label: "Format", choices: ["yaml", "json"], default: "yaml" },
    ],
    load: (api, input, o) => api.loadFromShacl(input, converterOptions(o)),
  },
];

/** The options that `serialize` takes and loading does not. */
const SERIALIZE_OPTIONS = ["format", "full_uris"];

/** The options that only change the schema's text: the ones `serialize` takes, and whether to list
 * what was not imported. They are hidden when a generator runs after the importer. */
export const TEXT_OPTIONS = [...SERIALIZE_OPTIONS, "list_not_imported"];

/** The options that `load` takes. */
export function forLoading(o: OptionValues): OptionValues {
  return Object.fromEntries(Object.entries(o).filter(([key]) => !TEXT_OPTIONS.includes(key)));
}

/** The text of a schema a loader made, or the report of why it could not be loaded. */
export function schemaText(loaded: LoadResult, o: OptionValues): string {
  if (!loaded.view) throw new Error(JSON.stringify(loaded.report, null, 2));
  const text = Object.fromEntries(Object.entries(o).filter(([key]) => SERIALIZE_OPTIONS.includes(key)));
  const schema = loaded.view.serialize(converterOptions(text));
  if (!o.list_not_imported || o.format === "json") return schema;
  const warnings = loaded.notImported?.warnings ?? [];
  return warnings.map((w) => `# Not imported: ${w}\n`).join("") + schema;
}

/** The importer's options for the Intermediate LinkML tab: YAML, and a list of what was not
 * imported, if the importer has one. */
export function intermediateOptions(importer: Importer, o: OptionValues): OptionValues {
  const options = forLoading(o);
  if (importer.options.some((opt) => opt.key === "list_not_imported")) options.list_not_imported = true;
  return options;
}

export function importerById(id: string): Importer | undefined {
  return IMPORTERS.find((i) => i.id === id);
}
