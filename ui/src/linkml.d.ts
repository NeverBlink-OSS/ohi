// AUTO-GENERATED from generator/src-js/eu/neverblink/linkml/js/LinkMlJsApi.scala.
// Do not edit by hand – regenerate with ./mill ui.types (or generator.js.npmPackage).

// The validation report, generated from model/issue-types.yaml. Each issue's `issue_type`
// names its kind, so a `switch` on it narrows the issue to that kind.
import type { SchemaValidationReport } from "../../generator/npm/validation-report.js";
export * from "../../generator/npm/validation-report.js";

// The build info, generated from model/build-info.yaml.
import type { BuildInfo } from "../../generator/npm/build-info.js";
export * from "../../generator/npm/build-info.js";

// The schema statistics, generated from model/schema-stats.yaml.
import type { SchemaStats } from "../../generator/npm/schema-stats.js";
export * from "../../generator/npm/schema-stats.js";

// The report of what an importer could not import, generated from model/import-warnings.yaml.
// Each warning's `warning_type` names its kind, so a `switch` on it narrows the warning.
import type { ImportReport } from "../../generator/npm/import-warnings.js";
export * from "../../generator/npm/import-warnings.js";

// The generators and their options, generated from model/converter/all_generators.yaml.
import type { GeneratedDocument, GeneratorFunctions, StatsGeneratorOptions } from "../../generator/npm/generator-options.js";
export type { CSharpGeneratorOptions, DocsGeneratorOptions, ErDiagramGeneratorOptions, File, Files, FrictionlessGeneratorOptions, GeneratedDocument, GeneratorWarning, GraphQlGeneratorOptions, JavaGeneratorOptions, JsonLdContextGeneratorOptions, JsonSchemaGeneratorOptions, KotlinGeneratorOptions, LinkMlGeneratorOptions, MetadataLanguageOptions, Neo4jOntologyGeneratorOptions, OkfGeneratorOptions, OssieGeneratorOptions, OwlGeneratorOptions, PruningOptions, PydanticGeneratorOptions, RdfOptions, RdfsGeneratorOptions, RustGeneratorOptions, ScalaGeneratorOptions, SchemaOutputOptions, SerializeOptions, ShaclGeneratorOptions, StatsGeneratorOptions, TranslationGeneratorOptions, TypeScriptGeneratorOptions, CSharpDateType, DocsLinkStyle, DocsPageTitle, DocsSlotLayout, JavaStyle, JsonOutputFormat, KotlinDateType, Neo4jSpecVersion, OkfInheritedSlots, OssieVersion, OwlMetadataProfile, OwlPermissibleValueKind, RdfFormat, RustDateType, RustPython, ScalaErrorHandling, TypeScriptErrorHandling, GeneratorFunctions } from "../../generator/npm/generator-options.js";

// The importers and their options, generated from model/converter/all_importers.yaml.
import type { ImporterFunctions } from "../../generator/npm/importer-options.js";
export type { DatatypeMapping, ImportMapping, MetadataSources, NamespacePrefix, Naming, Neo4jOntologyImporterOptions, OssieImporterOptions, OwlImportConfig, OwlImporterOptions, ShaclImporterOptions, TermRename, NameStyle, SomeValuesFrom, ImporterFunctions } from "../../generator/npm/importer-options.js";

/**
 * A loaded, import-resolved LinkML schema, with the generators as its methods. Create one
 * with {@link LinkMLApi.loadFromString} or {@link LinkMLApi.loadFromPath}.
 * Parse a schema once and reuse it, instead of re-parsing the YAML on every call.
 */
export interface SchemaView extends GeneratorFunctions {
  /** @internal Nominal brand – do not access. */
  readonly __linkmlSchemaView: unique symbol;
  /** {@inheritDoc GeneratorFunctions.stats} */
  stats(params?: StatsGeneratorOptions): SchemaStats;
  /** The schema as it was loaded, without its imports merged in, as YAML or JSON. */
  serialize(params?: SerializeOptions): string;
  /** Like {@link GeneratorFunctions.jsonldContext}, and also returns what it could not express. */
  jsonldContextWithWarnings(...args: Parameters<GeneratorFunctions["jsonldContext"]>): GeneratedDocument;
  /** Like {@link GeneratorFunctions.neo4jOntology}, and also returns what it could not express. */
  neo4jOntologyWithWarnings(...args: Parameters<GeneratorFunctions["neo4jOntology"]>): GeneratedDocument;
  /** Like {@link GeneratorFunctions.shacl}, and also returns what it could not express. */
  shaclWithWarnings(...args: Parameters<GeneratorFunctions["shacl"]>): GeneratedDocument;
}

/**
 * What loading a schema produced. There is always a report - loading is validating - and a
 * `view` unless the schema had fatal problems.
 */
export interface LoadResult {
  readonly view?: SchemaView;
  readonly report: SchemaValidationReport;
  /** What could not be imported, for a schema that an importer's loader made. */
  readonly notImported?: NotImported;
}

import type {
  ImportResult as GeneratedImportResult,
  NotImported as GeneratedNotImported,
  SchemaOutputOptions,
  SerializeOptions,
} from "../../generator/npm/importer-options.js";

/** What an importer produced: the LinkML schema, and what could not be imported. */
export interface ImportResult extends Omit<GeneratedImportResult, "report"> {
  /**
   * What could not be imported, one entry for each thing. Each warning's `warning_type` says
   * what kind it is. `warnings` has the same, as one line for each kind.
   */
  report: ImportReport;
}

/** What an importer could not import, for a schema that was imported and loaded in one go. */
export interface NotImported extends Omit<GeneratedNotImported, "report"> {
  /**
   * What could not be imported, one entry for each thing. Each warning's `warning_type` says
   * what kind it is. `warnings` has the same, as one line for each kind.
   */
  report: ImportReport;
}

/**
 * One loader for each importer, such as `loadFromOwl` for `fromOwl`. It imports the document
 * like the importer, but loads the schema instead of writing it. The options that only shape
 * the schema's text are those of {@link SchemaView.serialize} instead.
 */
type Loaders<F> = {
  [K in keyof F as K extends string ? `load${Capitalize<K>}` : never]: F[K] extends (
    params?: infer P,
  ) => unknown
    ? (document: string, params?: Omit<P, keyof SchemaOutputOptions>) => LoadResult
    : never;
};

export interface LinkMLApi extends Loaders<ImporterFunctions> {
  /**
   * Version and build metadata of this copy of ohi LinkML: which version it is, which LinkML metamodel it was built against, and what it is running on.  Useful in bug reports, and for checking that the version you loaded is the one you meant to.
   * @returns A `BuildInfo` object, as described by https://linkml.ohi.dev/model/build-info
   */
  buildInfo(): BuildInfo;

  /**
   * Load and resolve a LinkML schema into a reusable [[SchemaView]] handle, starting from the schema's YAML text.  The main schema is parsed directly from `mainSchema`, so it has no path of its own. If one of its imports (transitively) imports the main schema back by filename, that import cannot be matched against the root and the main schema will be loaded a second time. Use [[loadFromPath]] instead when the root schema takes part in an import cycle.  See [[loadFromPath]] for the correct key format.
   * @param mainSchema Main LinkML model in YAML format. It may import other models using LinkML `imports`, but all imports must be made available in the [[imports]].
   * @param imports JS dictionary (object) containing a mapping from filename to LinkML models (in YAML format)
   * @param inferMessages Whether to fill in each issue's human-readable `message` and `details`.
   * @param importMap Optional JS dictionary from an import to the location to load it from, which is a key of the [[imports]], such as `{"https://example.org/units/": "deps/units/"}`. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded with the prefixes of the schema that contains the import before they are matched. A key that ends with `/`, `#` or, for a CURIE, `:` matches every import that starts with it.
   * @returns The validation report, and a handle with the generators unless the schema had fatal problems.
   */
  loadFromString(mainSchema: string, imports: Record<string, string>, inferMessages?: boolean, importMap?: Record<string, string>): LoadResult;

  /**
   * Load and resolve a LinkML schema into a reusable [[SchemaView]] handle, starting from a path into the [[imports]].  Unlike [[loadFromString]], the main schema is read through the imports by its own path, so it is tracked from the start of import resolution. This makes it immune to cyclic imports involving the root schema: an import that (transitively) references the root back by path resolves to the already-loaded root instead of loading it again.  Keys in the [[imports]] are import paths as seen from the root schema. The `.yaml` and `.yml` extensions are optional and interchangeable, and each imported schema is loaded only once, even when it is reached through different relative paths.
   * @param path Path of the main LinkML model within the [[imports]] (e.g. `"model.yaml"`).
   * @param imports JS dictionary (object) containing a mapping from path to LinkML models (in YAML format), including the main schema itself under [[path]].
   * @param inferMessages Whether to fill in each issue's human-readable `message` and `details`.
   * @param importMap Optional JS dictionary from an import to the location to load it from, which is a key of the [[imports]], such as `{"https://example.org/units/": "deps/units/"}`. Keys are full URIs, paths or CURIEs. CURIE imports and CURIE keys are expanded with the prefixes of the schema that contains the import before they are matched. A key that ends with `/`, `#` or, for a CURIE, `:` matches every import that starts with it.
   * @returns The validation report, and a handle with the generators unless the schema had fatal problems.
   */
  loadFromPath(path: string, imports: Record<string, string>, inferMessages?: boolean, importMap?: Record<string, string>): LoadResult;

  /**
   * Lint a loaded LinkML schema, finding problems that may cause issues when using the model. This method returns a structured JSON that follows the validation-report.yaml model.
   * @param schema A [[SchemaView]] handle created with [[loadFromString]] or [[loadFromPath]].
   * @param inferMessages Whether to fill in each issue's human-readable `message` and `details` from the model's `equals_expression`s. Turn it off to get only the structured fields.
   * @returns A `SchemaValidationReport` as a plain JS object. `issues` is empty if the schema is clean.
   */
  lint(schema: SchemaView, inferMessages?: boolean): SchemaValidationReport;

  /**
   * {@inheritDoc ImporterFunctions.fromOssie}
   * @deprecated Use {@link LinkMLApi.loadFromOssie} and {@link SchemaView.serialize} instead.
   */
  fromOssie(document: string, ...args: Parameters<ImporterFunctions["fromOssie"]>): ImportResult;

  /**
   * {@inheritDoc ImporterFunctions.fromOwl}
   * @deprecated Use {@link LinkMLApi.loadFromOwl} and {@link SchemaView.serialize} instead.
   */
  fromOwl(document: string, ...args: Parameters<ImporterFunctions["fromOwl"]>): ImportResult;
}

export declare const LinkML: LinkMLApi;
